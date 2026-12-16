package com.tbest.cardpricer

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean,
    val sourceName: String
)

object EbayClient {

    // ScraperAPI cần timeout 35-45 giây vì máy chủ proxy cần xoay IP sạch và tải trang eBay
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/128.0.0.0 Safari/537.36"

    fun searchUrl(query: String, soldOnly: Boolean = true): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return if (soldOnly) {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&LH_Sold=1&LH_Complete=1&_ipg=60&_sop=13"
        } else {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&_ipg=60&_sop=15"
        }
    }

    /**
     * Tải ảnh thẻ lên máy chủ tạm để mở Google Lens Web nếu máy không có sẵn app Google Lens.
     */
    fun uploadImageForLens(bmp: Bitmap): String {
        val stream = ByteArrayOutputStream()
        val scaled = if (maxOf(bmp.width, bmp.height) > 1200) {
            val ratio = 1200.0 / maxOf(bmp.width, bmp.height)
            Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt(), (bmp.height * ratio).toInt(), true)
        } else {
            bmp
        }
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, stream)
        val bytes = stream.toByteArray()

        try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("files[]", "card.jpg", bytes.toRequestBody("image/jpeg".toMediaTypeOrNull()))
                .build()
            val req = Request.Builder()
                .url("https://uguu.se/upload")
                .post(body)
                .header("User-Agent", UA)
                .build()
            val respStr = http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() ?: "" else ""
            }
            val urlMatch = Regex("""https:\\/\\/[^"'\s]+|https://[^"'\s]+""").find(respStr)
            if (urlMatch != null) return urlMatch.value.replace("\\/", "/")
        } catch (_: Exception) {}

        val body2 = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("reqtype", "fileupload")
            .addFormDataPart("fileToUpload", "card.jpg", bytes.toRequestBody("image/jpeg".toMediaTypeOrNull()))
            .build()
        val req2 = Request.Builder()
            .url("https://catbox.moe/user/api.php")
            .post(body2)
            .header("User-Agent", UA)
            .build()
        val url2 = http.newCall(req2).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Không thể tải ảnh lên máy chủ nhận diện (HTTP ${resp.code})")
            resp.body?.string()?.trim() ?: ""
        }
        if (!url2.startsWith("http")) throw RuntimeException("Máy chủ ảnh không trả về liên kết hợp lệ.")
        return url2
    }

    /**
     * Thu thập 5-10 giao dịch Last Sold:
     * - Nếu có ScraperAPI Key: Gọi thẳng qua cổng ScraperAPI để cào 5-10 giao dịch đã bán trực tiếp từ eBay.com (không bị HTTP 403/Captcha).
     * - Nếu chưa nhập ScraperAPI Key (hoặc hết quota): Tự động dự phòng sang cơ sở dữ liệu mở SportsCardsPro / PriceCharting.
     */
    fun fetchLastSold(
        query: String,
        limit: Int = 10,
        scraperApiKey: String,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            val key = scraperApiKey.trim()
            if (key.isNotEmpty()) {
                try {
                    val ebaySold = fetchViaScraperApi(query, key, soldOnly = true, limit = limit)
                    if (ebaySold.isNotEmpty()) {
                        mainHandler.post {
                            onResult(Result.success(FetchResult(ebaySold, isSoldData = true, sourceName = "eBay.com Last Sold (via ScraperAPI)")))
                        }
                        return@Thread
                    }
                    // Nếu thẻ quá hiếm chưa có lịch sử đã bán trên eBay -> lấy giá đang rao bán trên eBay
                    val ebayActive = fetchViaScraperApi(query, key, soldOnly = false, limit = limit)
                    if (ebayActive.isNotEmpty()) {
                        mainHandler.post {
                            onResult(Result.success(FetchResult(ebayActive, isSoldData = false, sourceName = "eBay.com Đang rao bán (via ScraperAPI)")))
                        }
                        return@Thread
                    }
                    mainHandler.post {
                        onResult(Result.failure(RuntimeException(
                            "Không tìm thấy thẻ khớp trên eBay cho từ khóa \"$query\". Hãy thử rút gọn từ khóa (chỉ để Tên cầu thủ + Hãng)."
                        )))
                    }
                    return@Thread
                } catch (e: Exception) {
                    mainHandler.post {
                        onResult(Result.failure(RuntimeException("Lỗi ScraperAPI: ${e.message}")))
                    }
                    return@Thread
                }
            }

            // Chế độ không có API Key: Tự động dùng cơ sở dữ liệu thẻ mở SportsCardsPro & PriceCharting
            val cleanQuery = query
                .replace("-PSA", "", ignoreCase = true)
                .replace("-BGS", "", ignoreCase = true)
                .replace("-SGC", "", ignoreCase = true)
                .replace("-CGC", "", ignoreCase = true)
                .replace(Regex("\\s+"), " ")
                .trim()

            val scpSales = try { fetchDetailedSoldFromPriceCharting("www.sportscardspro.com", cleanQuery, limit) } catch (_: Exception) { emptyList() }
            if (scpSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(scpSales, isSoldData = true, sourceName = "eBay Last Sold (SportsCardsPro - Chưa nhập ScraperAPI Key)")))
                }
                return@Thread
            }

            val pcSales = try { fetchDetailedSoldFromPriceCharting("www.pricecharting.com", cleanQuery, limit) } catch (_: Exception) { emptyList() }
            if (pcSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(pcSales, isSoldData = true, sourceName = "eBay Last Sold (PriceCharting - Chưa nhập ScraperAPI Key)")))
                }
                return@Thread
            }

            mainHandler.post {
                onResult(Result.failure(RuntimeException(
                    "Chưa nhập ScraperAPI Key và không tìm thấy dữ liệu mở khớp với \"$cleanQuery\". Hãy dán ScraperAPI Key miễn phí vào ô cài đặt để cào trực tiếp từ eBay!"
                )))
            }
        }.start()
    }

    /**
     * Gọi ScraperAPI để tải trang kết quả tìm kiếm eBay.com và bóc tách 5-10 giao dịch gần nhất.
     */
    private fun fetchViaScraperApi(query: String, apiKey: String, soldOnly: Boolean, limit: Int): List<Sale> {
        val targetEbayUrl = searchUrl(query, soldOnly = soldOnly)
        val encodedTarget = URLEncoder.encode(targetEbayUrl, "UTF-8")
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        // country_code=us đảm bảo eBay trả về giá USD ($) và giao diện chuẩn Mỹ
        val scraperUrl = "https://api.scraperapi.com/?api_key=$encodedKey&url=$encodedTarget&country_code=us"

        val req = Request.Builder()
            .url(scraperUrl)
            .header("Accept", "text/html,application/xhtml+xml")
            .build()

        val html = http.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                when (resp.code) {
                    401, 403 -> throw RuntimeException("API Key không hợp lệ hoặc đã hết lượt miễn phí (HTTP ${resp.code}).")
                    429 -> throw RuntimeException("Gửi yêu cầu quá nhanh (HTTP 429). Vui lòng đợi vài giây rồi bấm lại.")
                    else -> throw RuntimeException("ScraperAPI trả về mã lỗi HTTP ${resp.code}")
                }
            }
            bodyStr
        }

        return parseEbayHtml(html).take(limit)
    }

    fun parseEbayHtml(html: String): List<Sale> {
        val doc = Jsoup.parse(html, "https://www.ebay.com/")
        val items = doc.select("li.s-item, li.s-card, div.s-item__wrapper")
        val soldRegex = Regex("""Sold\s+([A-Z][a-z]{2}\s+\d{1,2},?\s+\d{4})""")
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")
        val out = ArrayList<Sale>()
        val seenUrls = HashSet<String>()

        for (el in items) {
            var title = el.selectFirst(".s-item__title, .s-card__title, [role=heading]")?.text()?.trim() ?: continue
            title = title.removePrefix("New Listing").trim()
            if (title.isBlank() || title.contains("Shop on eBay", true) || title.contains("Results matching fewer words", true)) continue

            val priceText = el.selectFirst(".s-item__price, .s-card__price")?.text() ?: continue
            if (priceText.contains(" to ", true)) continue
            val priceStr = priceRegex.find(priceText)?.groupValues?.get(1)?.replace(",", "") ?: continue
            val price = priceStr.toDoubleOrNull() ?: continue
            if (price <= 0.0) continue

            val date = soldRegex.find(el.text())?.groupValues?.get(1) ?: ""
            val url = el.selectFirst("a[href*=/itm/]")?.absUrl("href")?.substringBefore("?") ?: ""
            if (url.isNotEmpty() && !seenUrls.add(url)) continue

            out.add(Sale(title, price, date, url))
        }
        return out
    }

    private fun fetchDetailedSoldFromPriceCharting(domain: String, query: String, limit: Int): List<Sale> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://$domain/search-products?q=$encoded&type=prices"
        val req = Request.Builder()
            .url(searchUrl)
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val finalUrl: String
        val html = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            finalUrl = resp.request.url.toString()
            resp.body?.string() ?: ""
        }

        val doc = Jsoup.parse(html, finalUrl)
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")

        if (finalUrl.contains("/game/")) {
            val detailSales = parsePriceChartingDetailSales(doc, limit)
            if (detailSales.isNotEmpty()) return detailSales
        }

        val rows = doc.select("table#games_table tbody tr, table.hoverable-rows tbody tr")
        val firstCardLink = rows.firstOrNull()?.selectFirst("td.title a")?.absUrl("href")
        if (!firstCardLink.isNullOrEmpty()) {
            try {
                val detailReq = Request.Builder()
                    .url(firstCardLink)
                    .header("User-Agent", UA)
                    .header("Accept", "text/html,application/xhtml+xml")
                    .build()
                val detailHtml = http.newCall(detailReq).execute().use { r ->
                    if (r.isSuccessful) r.body?.string() ?: "" else ""
                }
                if (detailHtml.isNotEmpty()) {
                    val detailDoc = Jsoup.parse(detailHtml, firstCardLink)
                    val detailSales = parsePriceChartingDetailSales(detailDoc, limit)
                    if (detailSales.isNotEmpty()) return detailSales
                }
            } catch (_: Exception) {}
        }

        val out = ArrayList<Sale>()
        for (row in rows) {
            val titleEl = row.selectFirst("td.title a") ?: continue
            val title = titleEl.text().trim()
            val setEl = row.selectFirst("td.console a")?.text()?.trim() ?: ""
            val fullTitle = if (setEl.isNotEmpty()) "$title ($setEl)" else title
            val itemUrl = titleEl.absUrl("href")

            val ungradedText = row.selectFirst("td.used_price")?.text()?.trim() ?: ""
            val priceStr = priceRegex.find(ungradedText)?.groupValues?.get(1)?.replace(",", "") ?: continue
            val price = priceStr.toDoubleOrNull() ?: continue
            if (price <= 0.0) continue

            out.add(Sale(fullTitle, price, "Giá thị trường (Ungraded)", itemUrl))
            if (out.size >= limit) break
        }
        return out
    }

    private fun parsePriceChartingDetailSales(doc: org.jsoup.nodes.Document, limit: Int): List<Sale> {
        val out = ArrayList<Sale>()
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")
        val saleRows = doc.select("div#completed-auctions-used tbody tr, table.sales tbody tr, tr[id^=ebay-]")
        for (r in saleRows) {
            val dateText = r.selectFirst("td.date")?.text()?.trim() ?: ""
            val titleEl = r.selectFirst("td.title a, a[href*=ebay.com]")
            val title = titleEl?.text()?.trim() ?: r.selectFirst("td.title")?.text()?.trim() ?: continue
            if (title.length < 4) continue
            if (Regex("""\b(PSA|BGS|SGC|CGC)\s*\d""", RegexOption.IGNORE_CASE).containsMatchIn(title)) continue

            val priceText = r.selectFirst("td.numeric, td.price")?.text() ?: r.text()
            val priceStr = priceRegex.find(priceText)?.groupValues?.get(1)?.replace(",", "") ?: continue
            val price = priceStr.toDoubleOrNull() ?: continue
            if (price <= 0.0) continue

            val url = titleEl?.absUrl("href") ?: ""
            out.add(Sale(title, price, dateText, url))
            if (out.size >= limit) break
        }
        return out
    }
}
