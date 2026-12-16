package com.tbest.cardpricer

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class VisualMatch(
    val title: String,
    val priceHint: String,
    val source: String,
    val url: String
)

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean,
    val sourceName: String
)

object EbayClient {

    // Đường dẫn dữ liệu JSON tự động cập nhật hàng giờ từ Bot GitHub của bạn
    private const val BOT_JSON_URL =
        "https://raw.githubusercontent.com/duyanhnguyen-cloud/CARD-PRICE-V3/main/latest_prices.json"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/128.0.0.0 Safari/537.36"

    fun identifyCardByImageInApp(
        bmp: Bitmap,
        onResult: (Result<List<VisualMatch>>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            try {
                val imageUrl = uploadTempImage(bmp)
                val matches = queryVisualMatches(imageUrl)
                mainHandler.post { onResult(Result.success(matches)) }
            } catch (e: Exception) {
                mainHandler.post { onResult(Result.failure(e)) }
            }
        }.start()
    }

    private fun uploadTempImage(bmp: Bitmap): String {
        val stream = ByteArrayOutputStream()
        val scaled = if (maxOf(bmp.width, bmp.height) > 1000) {
            val ratio = 1000.0 / maxOf(bmp.width, bmp.height)
            Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt(), (bmp.height * ratio).toInt(), true)
        } else {
            bmp
        }
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, stream)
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
            if (!resp.isSuccessful) throw RuntimeException("Lỗi kết nối máy chủ nhận diện ảnh (HTTP ${resp.code})")
            resp.body?.string()?.trim() ?: ""
        }
        if (!url2.startsWith("http")) throw RuntimeException("Không nhận được phản hồi từ máy chủ ảnh.")
        return url2
    }

    private fun queryVisualMatches(imageUrl: String): List<VisualMatch> {
        val out = ArrayList<VisualMatch>()
        val seen = HashSet<String>()
        val encodedUrl = URLEncoder.encode(imageUrl, "UTF-8")
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")

        val endpoints = listOf(
            "https://yandex.com/images/search?rpt=imageview&url=$encodedUrl",
            "https://www.bing.com/images/search?view=detailv2&iss=sbi&form=SBIHMP&q=imgurl:$encodedUrl"
        )

        for (endpoint in endpoints) {
            try {
                val req = Request.Builder()
                    .url(endpoint)
                    .header("User-Agent", UA)
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .build()

                val html = http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() ?: "" else ""
                }
                if (html.isBlank()) continue

                val doc = Jsoup.parse(html, endpoint)
                val candidates = doc.select("a.Tags-Item, a.CbirSites-ItemTitle, div.CbirSites-Item, a.b_algo, li.b_ans, a[href*=ebay.com], a[href*=sportscardspro], a[href*=pricecharting], a[href*=tcdb.com]")
                for (el in candidates) {
                    val text = el.text().trim()
                    if (text.length < 6 || text.length > 140) continue
                    val lower = text.lowercase()
                    if (lower.contains("yandex") || lower.contains("bing") || lower.contains("sign in") || lower.contains("privacy")) continue

                    val cleanTitle = text
                        .replace(Regex("""\s*\|\s*eBay.*""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""\s*-\s*eBay.*""", RegexOption.IGNORE_CASE), "")
                        .trim()
                    if (cleanTitle.length < 5 || !seen.add(cleanTitle.lowercase())) continue

                    val priceHint = priceRegex.find(el.parent()?.text() ?: text)?.value ?: ""
                    val href = el.absUrl("href").ifEmpty { el.selectFirst("a")?.absUrl("href") ?: "" }
                    val source = when {
                        href.contains("ebay", true) -> "eBay"
                        href.contains("sportscardspro", true) || href.contains("pricecharting", true) -> "PriceCharting"
                        href.contains("tcdb", true) -> "TCDB"
                        else -> "Nhận diện hình ảnh"
                    }
                    out.add(VisualMatch(cleanTitle, priceHint, source, href))
                    if (out.size >= 8) break
                }
                if (out.isNotEmpty()) break
            } catch (_: Exception) {}
        }
        return out
    }

    /**
     * Thu thập 5-10 giao dịch Last Sold hoàn toàn tự động:
     * 1. Đọc thẳng kho dữ liệu Bot eBay cập nhật hàng giờ (`latest_prices.json` trên GitHub) -> Nhanh <1s, 100% eBay Sold thật.
     * 2. Nếu thẻ mới chưa có trong Bot -> Tự động quét SportsCardsPro / PriceCharting / Search Index.
     */
    fun fetchLastSoldAuto(
        query: String,
        limit: Int = 10,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val cleanQuery = query
            .replace("-PSA", "", ignoreCase = true)
            .replace("-BGS", "", ignoreCase = true)
            .replace("-SGC", "", ignoreCase = true)
            .replace("-CGC", "", ignoreCase = true)
            .replace(Regex("\\s+"), " ")
            .trim()

        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            // Bước 1: Kiểm tra kho dữ liệu từ Bot GitHub hàng giờ
            val botResult = try { fetchFromBotRepository(cleanQuery, limit) } catch (_: Exception) { null }
            if (botResult != null && botResult.sales.isNotEmpty()) {
                mainHandler.post { onResult(Result.success(botResult)) }
                return@Thread
            }

            // Bước 2: Nguồn mở SportsCardsPro (Dữ liệu eBay Sold thực tế cho thẻ bóng đá & thể thao)
            val scpSales = try { fetchDetailedSoldFromPriceCharting("www.sportscardspro.com", cleanQuery, limit) } catch (_: Exception) { emptyList() }
            if (scpSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(scpSales, isSoldData = true, sourceName = "eBay Last Sold (SportsCardsPro)")))
                }
                return@Thread
            }

            // Bước 3: Nguồn mở PriceCharting (Pokémon, Yu-Gi-Oh!, TCG & thể thao)
            val pcSales = try { fetchDetailedSoldFromPriceCharting("www.pricecharting.com", cleanQuery, limit) } catch (_: Exception) { emptyList() }
            if (pcSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(pcSales, isSoldData = true, sourceName = "eBay Last Sold (PriceCharting)")))
                }
                return@Thread
            }

            // Bước 4: Quét chỉ mục eBay Sold
            val searchSales = try { fetchEbaySoldViaSearchIndex(cleanQuery, limit) } catch (_: Exception) { emptyList() }
            if (searchSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(searchSales, isSoldData = true, sourceName = "eBay Last Sold (Tổng hợp)")))
                }
                return@Thread
            }

            mainHandler.post {
                onResult(Result.failure(RuntimeException(
                    "Chưa tìm thấy giao dịch khớp cho \"$cleanQuery\". Hãy bấm 'Nhận Diện Hình Ảnh Thẻ' hoặc chạy Bot GitHub để cập nhật giá thẻ này."
                )))
            }
        }.start()
    }

    /**
     * Đọc và khớp thông minh dữ liệu từ Bot GitHub (`latest_prices.json`)
     */
    private fun fetchFromBotRepository(query: String, limit: Int): FetchResult? {
        val nocacheUrl = "$BOT_JSON_URL?t=${System.currentTimeMillis() / 60000}"
        val req = Request.Builder()
            .url(nocacheUrl)
            .header("User-Agent", UA)
            .build()

        val jsonStr = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string() ?: ""
        }
        if (jsonStr.isBlank()) return null

        val root = JSONObject(jsonStr)
        val updatedAt = root.optString("updated_at", "")
        val dataObj = root.optJSONObject("data") ?: return null

        val qLower = query.lowercase(Locale.ROOT)
        val qTokens = qLower.split(" ").filter { it.length >= 2 }.toSet()
        if (qTokens.isEmpty()) return null

        var bestKey: String? = null
        var bestScore = 0.0

        val keys = dataObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val kLower = k.lowercase(Locale.ROOT)
            if (kLower == qLower) {
                bestKey = k
                bestScore = 1.0
                break
            }
            val kTokens = kLower.split(" ").filter { it.length >= 2 }.toSet()
            val common = qTokens.intersect(kTokens).size
            val score = common.toDouble() / maxOf(qTokens.size, kTokens.size)
            if (score >= 0.6 && score > bestScore) {
                bestScore = score
                bestKey = k
            }
        }

        val matchedKey = bestKey ?: return null
        val cardObj = dataObj.optJSONObject(matchedKey) ?: return null
        val soldArr = cardObj.optJSONArray("last_sold") ?: return null

        val sales = ArrayList<Sale>()
        for (i in 0 until minOf(soldArr.length(), limit)) {
            val item = soldArr.optJSONObject(i) ?: continue
            val title = item.optString("title", "")
            val price = item.optDouble("price_usd", 0.0)
            val date = item.optString("sold_date", "")
            val url = item.optString("url", "")
            if (title.isNotEmpty() && price > 0.0) {
                sales.add(Sale(title, price, date, url))
            }
        }

        if (sales.isEmpty()) return null
        val timeNote = if (updatedAt.isNotEmpty()) " • Cập nhật: $updatedAt" else ""
        return FetchResult(
            sales = sales,
            isSoldData = true,
            sourceName = "Bot eBay Hàng Giờ ($matchedKey$timeNote)"
        )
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

    private fun fetchEbaySoldViaSearchIndex(query: String, limit: Int): List<Sale> {
        val q = URLEncoder.encode("site:ebay.com/itm \"$query\" sold", "UTF-8")
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$q")
            .header("User-Agent", UA)
            .build()
        val html = http.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() ?: "" else ""
        }
        if (html.isBlank()) return emptyList()

        val doc = Jsoup.parse(html)
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.[0-9]{2})""")
        val out = ArrayList<Sale>()
        for (res in doc.select("div.result")) {
            val titleEl = res.selectFirst("a.result__a") ?: continue
            val title = titleEl.text().replace(" | eBay", "").trim()
            if (Regex("""\b(PSA|BGS|SGC|CGC)\s*\d""", RegexOption.IGNORE_CASE).containsMatchIn(title)) continue
            val snippet = res.selectFirst("a.result__snippet")?.text() ?: ""
            val priceStr = priceRegex.find("$title $snippet")?.groupValues?.get(1)?.replace(",", "") ?: continue
            val price = priceStr.toDoubleOrNull() ?: continue
            if (price <= 0.0) continue

            out.add(Sale(title, price, "eBay", titleEl.absUrl("href")))
            if (out.size >= limit) break
        }
        return out
    }
}
