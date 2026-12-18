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
        "https://raw.githubusercontent.com/duyanhnguyen-cloud/CARD-PRICE-V3/main/latest_prices.json"

    @Volatile private var cachedBotJson: String? = null
    @Volatile private var cachedBotTimeMs: Long = 0L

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
            val urlMatch = Regex("""https?:\\/\\/tmpfiles\.org\\/([0-9]+\/[^"'\s]+)|https?://tmpfiles\.org/([0-9]+/[^"'\s]+)""").find(respStr)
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
        val cleanRaw = QueryBuilder.cleanRaw(rawQuery)
        val normQuery = QueryBuilder.normalizeQuery(rawQuery)
        val primaryQuery = cleanRaw.ifEmpty { normQuery }
        val rawYears = Regex("""\b(20\d{2})\b""").findAll(cleanRaw).map { it.value }.toSet()
        val rawCardNums = Regex("""#\s*([a-z0-9]+)""").findAll(cleanRaw).map { it.groupValues[1] }.toSet()

        val botCandidates = LinkedHashSet<String>()
        if (cleanRaw.isNotEmpty()) botCandidates.add(cleanRaw)
        if (normQuery.isNotEmpty()) botCandidates.add(normQuery)

        val queryCandidates = LinkedHashSet<String>()
        if (normQuery.isNotEmpty()) queryCandidates.add(normQuery)
        if (cleanRaw.isNotEmpty()) queryCandidates.add(cleanRaw)
        val parts = normQuery.split(" ").filter { it.length >= 2 }
        if (parts.size >= 2) {
            queryCandidates.add("${parts[parts.size - 2]} ${parts.last()}")
        }

        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            // Bước 1: Kiểm tra kho dữ liệu từ Bot GitHub hàng giờ
            for (q in botCandidates) {
                val botResult = try { fetchFromBotRepository(q, limit, rawYears, rawCardNums) } catch (_: Exception) { null }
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

    private val repoNoiseWords = setOf(
        "prices", "price", "for", "of", "the", "and", "with", "from", "checklist",
        "soccer", "football", "card", "cards", "trading", "game",
        "uefa", "fifa", "club", "competitions", "edition", "series", "base"
    )

    private fun tokenizeForRepo(text: String): Set<String> {
        val cleaned = text.lowercase(Locale.ROOT)
            .replace(Regex("""\b(20\d{2})\s*[-/]\s*\d{2}\b"""), "$1")
        return Regex("""[a-z0-9]+""").findAll(cleaned)
            .map { it.value }
            .filter { (it.length >= 2 || it.all { c -> c.isDigit() }) && it !in repoNoiseWords }
            .toSet()
    }

    private fun fetchFromBotRepository(
        query: String,
        limit: Int,
        requiredYears: Set<String> = emptySet(),
        requiredNums: Set<String> = emptySet()
    ): FetchResult? {
        val now = System.currentTimeMillis()
        val cached = cachedBotJson
        val jsonStr = if (cached != null && now - cachedBotTimeMs < 60_000L) {
            cached
        } else {
            val nocacheUrl = "$BOT_JSON_URL?t=${now / 60000}"
            val req = Request.Builder()
                .url(nocacheUrl)
                .header("User-Agent", UA)
                .build()
            val body = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string() ?: ""
            }
            if (body.isNotBlank()) {
                cachedBotJson = body
                cachedBotTimeMs = now
            }
            body
        }
        if (jsonStr.isBlank()) return null

        val root = JSONObject(jsonStr)
        val updatedAt = root.optString("updated_at", "")
        val dataObj = root.optJSONObject("data") ?: return null

        val qClean = query.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ").trim()
        val nonHitRe = Regex("""\b(?:signature\s+style|(?:facsimile|printed|replica)\s+(?:autos?|autographs?|signatures?)|unsigned|no\s+(?:autos?|autographs?))\b""")
        val autoRe = Regex("""\b(?:autos?|autographs?|autographed|signed|signatures?|penmanship|international\s+ink|global\s+graphs?|rpa(?!\s*[-]?\s*\d))\b""")
        val patchRe = Regex("""\b(?:patch(?:es)?|relics?|jerseys?|memorabilia|swatch(?:es)?|materials?|game[- ]?used|match[- ]?worn|player[- ]?worn|rpa(?!\s*[-]?\s*\d))\b""")
        val hitQuery = qClean.replace(nonHitRe, " ")
        val wantAuto = autoRe.containsMatchIn(hitQuery)
        val wantPatch = patchRe.containsMatchIn(hitQuery)
        val wantBase = Regex("""\bbase\b""").containsMatchIn(qClean) && !wantAuto && !wantPatch
        val qTokens = tokenizeForRepo(qClean)
        val hitSynTokens = hashSetOf(
            "auto", "autos", "autograph", "autographs", "autographed", "signed",
            "signature", "signatures", "penmanship", "ink", "graph", "graphs",
            "patch", "patches", "relic", "relics", "jersey", "jerseys",
            "memorabilia", "swatch", "swatches", "material", "materials", "worn"
        )
        if (wantAuto || wantPatch) hitSynTokens.add("rpa")
        val rawCore = qTokens - hitSynTokens
        val coreQTokens = if (rawCore.isEmpty()) qTokens else rawCore
        val specificTokens = qTokens - coreQTokens
        if (qTokens.isEmpty()) return null

        var bestKey: String? = null
        var bestExact = false
        var bestMatchedInKey = false
        var bestRealEbay = false
        var bestTypeMatch = -1
        var bestSpecificHits = -1
        var bestBaseMatch = -1
        var bestTitleHits = -1
        var bestExtra = Int.MAX_VALUE
        var bestSoldCount = -1

        val keys = dataObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val kLower = k.lowercase(Locale.ROOT).trim()
            val kTokens = tokenizeForRepo(kLower)
            if (kTokens.isEmpty()) continue

            if (requiredYears.isNotEmpty() && !kTokens.containsAll(requiredYears)) continue
            if (requiredNums.isNotEmpty() && !kTokens.containsAll(requiredNums)) continue

            val cardObj = dataObj.optJSONObject(k) ?: continue
            val soldArr = cardObj.optJSONArray("last_sold") ?: continue
            if (soldArr.length() == 0) continue

            val matchedInKey = kTokens.containsAll(coreQTokens)
            val titleHits = if (matchedInKey) {
                0
            } else {
                if (kTokens.none { it in coreQTokens }) continue
                val missingTokens = coreQTokens - kTokens
                val hits = (0 until soldArr.length()).count { idx ->
                    val tLower = soldArr.optJSONObject(idx)?.optString("title", "")?.lowercase(Locale.ROOT) ?: ""
                    tLower.isNotEmpty() && tokenizeForRepo(tLower).containsAll(missingTokens)
                }
                if (hits == 0) continue
                hits
            }

            val isExact = kLower == qClean
            val hasRealEbay = (0 until soldArr.length()).any { idx ->
                val sd = soldArr.optJSONObject(idx)?.optString("sold_date", "")?.lowercase(Locale.ROOT) ?: ""
                !sd.contains("giá thị trường")
            }
            val cType = cardObj.optString("card_type", "").lowercase(Locale.ROOT)
            val baseMatch = if (wantBase) {
                if (cType == "base" || cardObj.optBoolean("is_base", false)) 1 else 0
            } else 0
            val sampleText = kLower + " " + (soldArr.optJSONObject(0)?.optString("title", "")?.lowercase(Locale.ROOT) ?: "")
            val hitText = sampleText.replace(nonHitRe, " ")
            val textAuto = autoRe.containsMatchIn(hitText)
            val textPatch = patchRe.containsMatchIn(hitText)
            val effAuto = when (cType) {
                "auto" -> true
                "patch" -> false
                "auto_relic" -> if (textAuto || textPatch) textAuto else true
                else -> textAuto
            }
            val effPatch = when (cType) {
                "patch" -> true
                "auto" -> false
                "auto_relic" -> if (textAuto || textPatch) textPatch else true
                else -> textPatch
            }
            val typeMatch = when {
                wantAuto && wantPatch -> if (effAuto && effPatch) 2 else -1
                wantAuto -> if (effAuto && !effPatch) 2 else if (effAuto) 1 else -1
                wantPatch -> if (effPatch && !effAuto) 2 else if (effPatch) 1 else -1
                else -> 0
            }
            if (typeMatch < 0) continue
            val specificHits = if (specificTokens.isEmpty()) 0 else {
                val inKey = specificTokens.count { it in kTokens }
                var inTitle = 0
                if (inKey < specificTokens.size) {
                    for (idx in 0 until soldArr.length()) {
                        val tLow = soldArr.optJSONObject(idx)?.optString("title", "")?.lowercase(Locale.ROOT) ?: ""
                        val tTokens = tokenizeForRepo(tLow)
                        val cnt = specificTokens.count { it in tTokens }
                        if (cnt > inTitle) inTitle = cnt
                    }
                }
                maxOf(inKey, inTitle)
            }
            val extra = (kTokens - qTokens).size
            val soldCount = soldArr.length()

            val isBetter = when {
                bestKey == null -> true
                isExact != bestExact -> isExact
                matchedInKey != bestMatchedInKey -> matchedInKey
                typeMatch != bestTypeMatch -> typeMatch > bestTypeMatch
                specificHits != bestSpecificHits -> specificHits > bestSpecificHits
                baseMatch != bestBaseMatch -> baseMatch > bestBaseMatch
                hasRealEbay != bestRealEbay -> hasRealEbay
                titleHits != bestTitleHits -> titleHits > bestTitleHits
                extra != bestExtra -> extra < bestExtra
                else -> soldCount > bestSoldCount
            }
            if (isBetter) {
                bestKey = k
                bestExact = isExact
                bestMatchedInKey = matchedInKey
                bestRealEbay = hasRealEbay
                bestTypeMatch = typeMatch
                bestSpecificHits = specificHits
                bestBaseMatch = baseMatch
                bestTitleHits = titleHits
                bestExtra = extra
                bestSoldCount = soldCount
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
        val timeNote = if (updatedAt.isNotEmpty()) " • $updatedAt" else ""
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
}
