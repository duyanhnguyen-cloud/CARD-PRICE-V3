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
    val sourceName: String,
    val suggestions: List<SearchHit> = emptyList(),
    val didYouMean: Boolean = false,
    val targetPrintRun: Int? = null,
    val matchedCardPrintRun: Int? = null,
    val matchedIsSerial: Boolean = false,
    val rarityExponent: Double = 0.42,
    val raritySamples: Int = 0
)

object EbayClient {

    private const val BOT_JSON_URL =
        "https://raw.githubusercontent.com/duyanhnguyen-cloud/CARD-PRICE-V3/main/latest_prices.json"

    @Volatile private var cachedBotJson: String? = null
    @Volatile private var cachedBotTimeMs: Long = 0L
    @Volatile private var cachedIndex: RepoIndex? = null
    @Volatile private var cachedIndexTimeMs: Long = 0L
    private val indexLock = Any()
    fun currentIndex(): RepoIndex? = cachedIndex
    private val suggestSeq = java.util.concurrent.atomic.AtomicInteger(0)
    private val suggestExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "smart-search").apply { isDaemon = true }
    }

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
    private fun getOrLoadIndex(forceRefresh: Boolean = false): RepoIndex? {
        val now = System.currentTimeMillis()
        val cur = cachedIndex
        if (!forceRefresh && cur != null && now - cachedIndexTimeMs < 120_000L) {
            return cur
        }
        synchronized(indexLock) {
            val again = cachedIndex
            val t2 = System.currentTimeMillis()
            if (!forceRefresh && again != null && t2 - cachedIndexTimeMs < 120_000L) {
                return again
            }
            val nocacheUrl = "$BOT_JSON_URL?t=${t2 / 60000}"
            val req = Request.Builder()
                .url(nocacheUrl)
                .header("User-Agent", UA)
                .build()
            return try {
                val body = http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return again
                    resp.body?.string() ?: ""
                }
                if (body.isBlank()) return again
                val idx = SmartSearch.buildIndex(body)
                cachedBotJson = body
                cachedBotTimeMs = t2
                cachedIndex = idx
                cachedIndexTimeMs = t2
                idx
            } catch (_: Exception) {
                again
            }
        }
    }

    fun warmupRepoAsync() {
        suggestExec.execute {
            try { getOrLoadIndex(false) } catch (_: Exception) {}
        }
    }

    fun suggestCards(
        rawQuery: String,
        typeFilter: String = "",
        limit: Int = 8,
        onResult: (SearchResponse) -> Unit
    ) {
        val seq = suggestSeq.incrementAndGet()
        val mainHandler = Handler(Looper.getMainLooper())
        suggestExec.execute {
            val idx = getOrLoadIndex(false)
            if (seq != suggestSeq.get()) return@execute
            if (idx == null) {
                mainHandler.post {
                    if (seq == suggestSeq.get()) {
                        onResult(SearchResponse(rawQuery, emptyList(), 0, false, 0L))
                    }
                }
                return@execute
            }
            val resp = SmartSearch.search(idx, rawQuery, typeFilter, limit)
            if (seq == suggestSeq.get()) {
                mainHandler.post {
                    if (seq == suggestSeq.get()) onResult(resp)
                }
            }
        }
    }

    fun fetchLastSoldAuto(
        rawQuery: String,
        limit: Int = 10,
        typeFilter: String = "",
        exactKey: String? = null,
        allowDidYouMean: Boolean = true,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val requestedRun = SmartSearch.extractPrintRunFromText(rawQuery)
        val cleanRaw = QueryBuilder.cleanRaw(rawQuery)
        val normQuery = QueryBuilder.normalizeQuery(rawQuery)
        val primaryQuery = cleanRaw.ifEmpty { normQuery }

        val queryCandidates = LinkedHashSet<String>()
        if (normQuery.isNotEmpty()) queryCandidates.add(normQuery)
        if (cleanRaw.isNotEmpty()) queryCandidates.add(cleanRaw)
        val parts = normQuery.split(" ").filter { it.length >= 2 }
        if (parts.size >= 2) {
            queryCandidates.add("${parts[parts.size - 2]} ${parts.last()}")
        }

        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            val idx = try { getOrLoadIndex(false) } catch (_: Exception) { null }
            val timeNote = if (idx != null && idx.updatedAt.isNotEmpty()) " \u2022 ${idx.updatedAt}" else ""

            if (idx != null && !exactKey.isNullOrBlank()) {
                val exactCard = idx.byKey[exactKey]
                if (exactCard != null && exactCard.sales.isNotEmpty()) {
                    val related = SmartSearch.search(idx, exactCard.displayTitle, typeFilter, 6)
                        .hits.filter { it.card.key != exactCard.key }.take(5)
                    val res = FetchResult(
                        sales = exactCard.sales.take(limit),
                        isSoldData = true,
                        sourceName = "Kho th\u1ebb (${exactCard.key}$timeNote)",
                        suggestions = related,
                        didYouMean = false,
                        targetPrintRun = requestedRun,
                        matchedCardPrintRun = SmartSearch.extractCardPrintRun(exactCard),
                        matchedIsSerial = exactCard.cardType == "numbered" || SmartSearch.extractCardPrintRun(exactCard) != null,
                        rarityExponent = idx.rarityExponent,
                        raritySamples = idx.rarityPairSamples
                    )
                    mainHandler.post { onResult(Result.success(res)) }
                    return@Thread
                }
            }

            val smartResp = if (idx != null && primaryQuery.isNotEmpty()) {
                try { SmartSearch.search(idx, primaryQuery, typeFilter, maxOf(limit, 8)) } catch (_: Exception) { null }
            } else null

            if (smartResp != null && smartResp.hits.isNotEmpty() && !smartResp.didYouMean) {
                val top = smartResp.hits[0]
                if (top.card.sales.isNotEmpty() && (top.score >= 95f || top.matchedAllCore)) {
                    val res = FetchResult(
                        sales = top.card.sales.take(limit),
                        isSoldData = true,
                        sourceName = "Kho th\u1ebb (${top.card.key}$timeNote)",
                        suggestions = smartResp.hits.drop(1).take(5),
                        didYouMean = false,
                        targetPrintRun = requestedRun,
                        matchedCardPrintRun = SmartSearch.extractCardPrintRun(top.card),
                        matchedIsSerial = top.card.cardType == "numbered" || SmartSearch.extractCardPrintRun(top.card) != null,
                        rarityExponent = idx?.rarityExponent ?: 0.42,
                        raritySamples = idx?.rarityPairSamples ?: 0
                    )
                    mainHandler.post { onResult(Result.success(res)) }
                    return@Thread
                }
            }

            if (typeFilter.isEmpty()) {
                for (q in queryCandidates) {
                    val scpSales = try { fetchDetailedSoldFromPriceCharting("www.sportscardspro.com", q, limit) } catch (_: Exception) { emptyList() }
                    if (scpSales.isNotEmpty()) {
                        val rel = smartResp?.hits?.take(5) ?: emptyList()
                        mainHandler.post {
                            onResult(Result.success(FetchResult(scpSales, isSoldData = true, sourceName = "eBay Last Sold (SportsCardsPro: $q)", suggestions = rel, targetPrintRun = requestedRun, rarityExponent = idx?.rarityExponent ?: 0.42, raritySamples = idx?.rarityPairSamples ?: 0)))
                        }
                        return@Thread
                    }
                }

                for (q in queryCandidates) {
                    val pcSales = try { fetchDetailedSoldFromPriceCharting("www.pricecharting.com", q, limit) } catch (_: Exception) { emptyList() }
                    if (pcSales.isNotEmpty()) {
                        val rel = smartResp?.hits?.take(5) ?: emptyList()
                        mainHandler.post {
                            onResult(Result.success(FetchResult(pcSales, isSoldData = true, sourceName = "eBay Last Sold (PriceCharting: $q)", suggestions = rel, targetPrintRun = requestedRun, rarityExponent = idx?.rarityExponent ?: 0.42, raritySamples = idx?.rarityPairSamples ?: 0)))
                        }
                        return@Thread
                    }
                }
            }

            if (allowDidYouMean && smartResp != null && smartResp.hits.isNotEmpty()) {
                val top = smartResp.hits[0]
                val res = FetchResult(
                    sales = top.card.sales.take(limit),
                    isSoldData = true,
                    sourceName = "G\u1ee3i \u00fd g\u1ea7n nh\u1ea5t (${top.card.key}$timeNote)",
                    suggestions = smartResp.hits.drop(1).take(6),
                    didYouMean = true,
                    targetPrintRun = requestedRun,
                    matchedCardPrintRun = SmartSearch.extractCardPrintRun(top.card),
                    matchedIsSerial = top.card.cardType == "numbered" || SmartSearch.extractCardPrintRun(top.card) != null,
                    rarityExponent = idx?.rarityExponent ?: 0.42,
                    raritySamples = idx?.rarityPairSamples ?: 0
                )
                mainHandler.post { onResult(Result.success(res)) }
                return@Thread
            }

            val filterNote = if (typeFilter.isNotEmpty()) " (b\u1ed9 l\u1ecdc: ${typeFilter.uppercase(Locale.ROOT)})" else ""
            mainHandler.post {
                onResult(Result.failure(RuntimeException(
                    "Ch\u01b0a t\u00ecm th\u1ea5y th\u1ebb kh\u1edbp cho \"$primaryQuery\"$filterNote. H\u00e3y th\u1eed g\u00f5 ng\u1eafn g\u1ecdn h\u01a1n (VD: messi auto) ho\u1eb7c ch\u1ecdn T\u1ea5t c\u1ea3."
                )))
            }
        }.start()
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
