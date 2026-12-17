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
    val cleanQuery: String,
    val priceHint: String,
    val source: String
)

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean,
    val sourceName: String
)

object EbayClient {

    private const val BOT_JSON_URL =
        "https://raw.githubusercontent.com/duyanhnguyen-cloud/card-pricer/main/latest_prices.json"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/129.0.0.0 Safari/537.36"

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
            Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * ratio).toInt(),
                (bmp.height * ratio).toInt(),
                true
            )
        } else {
            bmp
        }
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, stream)
        val bytes = stream.toByteArray()

        // 1. Thử tmpfiles.org (trả link trực tiếp /dl/ ổn định, không bị HTTP 412)
        try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "card.jpg",
                    bytes.toRequestBody("image/jpeg".toMediaTypeOrNull())
                )
                .build()
            val req = Request.Builder()
                .url("https://tmpfiles.org/api/v1/upload")
                .post(body)
                .header("User-Agent", UA)
                .build()
            val respStr = http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() ?: "" else ""
            }
            val urlMatch = Regex("""https:\\/\\/tmpfiles\.org\\/([0-9]+\/[^"'\s]+)|https://tmpfiles\.org/([0-9]+/[^"'\s]+)""").find(respStr)
            if (urlMatch != null) {
                val rawUrl = urlMatch.value.replace("\\/", "/")
                return rawUrl.replace("tmpfiles.org/", "tmpfiles.org/dl/")
            }
        } catch (_: Exception) {}

        // 2. Dự phòng uguu.se
        try {
            val body2 = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "files[]",
                    "card.jpg",
                    bytes.toRequestBody("image/jpeg".toMediaTypeOrNull())
                )
                .build()
            val req2 = Request.Builder()
                .url("https://uguu.se/upload")
                .post(body2)
                .header("User-Agent", UA)
                .header("Origin", "https://uguu.se")
                .header("Referer", "https://uguu.se/")
                .build()
            val respStr2 = http.newCall(req2).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() ?: "" else ""
            }
            val urlMatch2 = Regex("""https:\\/\\/[^"'\s]+|https://[^"'\s]+""").find(respStr2)
            if (urlMatch2 != null) return urlMatch2.value.replace("\\/", "/")
        } catch (_: Exception) {}

        // 3. Dự phòng 0x0.st
        val body3 = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "card.jpg",
                bytes.toRequestBody("image/jpeg".toMediaTypeOrNull())
            )
            .build()
        val req3 = Request.Builder()
            .url("https://0x0.st")
            .post(body3)
            .header("User-Agent", "CardPricer/1.0")
            .build()
        val url3 = http.newCall(req3).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Lỗi máy chủ nhận diện ảnh (HTTP ${resp.code})")
            resp.body?.string()?.trim() ?: ""
        }
        if (!url3.startsWith("http")) throw RuntimeException("Không nhận được phản hồi từ máy chủ ảnh.")
        return url3
    }

    private fun queryVisualMatches(imageUrl: String): List<VisualMatch> {
        val out = ArrayList<VisualMatch>()
        val seenQueries = HashSet<String>()
        val encodedUrl = URLEncoder.encode(imageUrl, "UTF-8")
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")

        val endpoints = listOf(
            "https://www.bing.com/images/search?view=detailv2&iss=sbi&form=SBIHMP&q=imgurl:$encodedUrl",
            "https://yandex.com/images/search?rpt=imageview&url=$encodedUrl"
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
                val candidates = doc.select("a.Tags-Item, a.CbirSites-ItemTitle, a.b_algo, a[href*=ebay.com], a[href*=sportscardspro], a[href*=pricecharting], a[href*=tcdb.com]")
                for (el in candidates) {
                    val rawTitle = el.text().trim()
                    if (rawTitle.length < 6 || rawTitle.length > 140) continue
                    if (Regex("""[\u0400-\u04FF]""").containsMatchIn(rawTitle)) continue
                    val lower = rawTitle.lowercase(Locale.ROOT)
                    if (lower == "ebay.com" || lower.contains("yandex") || lower.contains("bing") || lower.contains("sign in")) continue

                    val displayTitle = rawTitle
                        .replace(Regex("""\s*\|\s*eBay.*""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""\s*-\s*eBay.*""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""\bfor sale\b""", RegexOption.IGNORE_CASE), "")
                        .trim()

                    val cleanQ = QueryBuilder.normalizeQuery(displayTitle)
                    if (cleanQ.length < 4 || !seenQueries.add(cleanQ)) continue

                    val priceHint = priceRegex.find(el.parent()?.text() ?: rawTitle)?.value ?: ""
                    val href = el.absUrl("href")
                    val source = when {
                        href.contains("ebay", true) -> "eBay"
                        href.contains("sportscardspro", true) || href.contains("pricecharting", true) -> "PriceCharting"
                        else -> "Nhận diện hình ảnh"
                    }
                    out.add(VisualMatch(displayTitle, cleanQ, priceHint, source))
                    if (out.size >= 6) break
                }
                if (out.isNotEmpty()) break
            } catch (_: Exception) {}
        }
        return out
    }

    /**
     * Thu thập 5-10 giao dịch Last Sold tự động, tự động thử nhiều biến thể từ khóa từ chi tiết đến tổng quát
     * để đảm bảo luôn ra kết quả giá thực tế ngay cả khi Bot GitHub chưa chạy.
     */
    fun fetchLastSoldAuto(
        rawQuery: String,
        limit: Int = 10,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val primaryQuery = QueryBuilder.normalizeQuery(rawQuery).ifEmpty {
            rawQuery.replace(Regex("""[^a-zA-Z0-9\s]"""), " ").replace(Regex("""\s+"""), " ").trim().lowercase(Locale.ROOT)
        }

        // Tạo danh sách từ khóa thử dần: [Từ khóa chuẩn] -> [2 từ cuối (tên cầu thủ)]
        val queryCandidates = LinkedHashSet<String>()
        queryCandidates.add(primaryQuery)
        val parts = primaryQuery.split(" ").filter { it.length >= 3 }
        if (parts.size >= 2) {
            queryCandidates.add("${parts[parts.size - 2]}${parts.last()}")
        }

        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            // Bước 1: Kiểm tra kho dữ liệu từ Bot GitHub hàng giờ
            for (q in queryCandidates) {
                val botResult = try { fetchFromBotRepository(q, limit) } catch (_: Exception) { null }
                if (botResult != null && botResult.sales.isNotEmpty()) {
                    mainHandler.post { onResult(Result.success(botResult)) }
                    return@Thread
                }
            }

            // Bước 2: Nguồn mở SportsCardsPro (Dữ liệu eBay Sold thực tế cho thẻ bóng đá & thể thao)
            for (q in queryCandidates) {
                val scpSales = try { fetchDetailedSoldFromPriceCharting("www.sportscardspro.com", q, limit) } catch (_: Exception) { emptyList() }
                if (scpSales.isNotEmpty()) {
                    mainHandler.post {
                        onResult(Result.success(FetchResult(scpSales, isSoldData = true, sourceName = "eBay Last Sold (SportsCardsPro: $q)")))
                    }
                    return@Thread
                }
            }

            // Bước 3: Nguồn mở PriceCharting (Pokémon, Yu-Gi-Oh!, TCG & thể thao)
            for (q in queryCandidates) {
                val pcSales = try { fetchDetailedSoldFromPriceCharting("www.pricecharting.com", q, limit) } catch (_: Exception) { emptyList() }
                if (pcSales.isNotEmpty()) {
                    mainHandler.post {
                        onResult(Result.success(FetchResult(pcSales, isSoldData = true, sourceName = "eBay Last Sold (PriceCharting: $q)")))
                    }
                    return@Thread
                }
            }

            mainHandler.post {
                onResult(Result.failure(RuntimeException(
                    "Chưa tìm thấy giao dịch khớp cho \"$primaryQuery\". Hãy kiểm tra kết nối mạng hoặc gõ tên cầu thủ ngắn gọn (VD: lionel messi)."
                )))
            }
        }.start()
    }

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

        val qLower = query.lowercase(Locale.ROOT).trim()
        val qTokens = qLower.split(" ").filter { it.length >= 2 }.toSet()
        if (qTokens.isEmpty()) return null

        var
