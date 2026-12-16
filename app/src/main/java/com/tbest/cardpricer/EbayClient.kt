package com.tbest.cardpricer

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean
)

object EbayClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/128.0.0.0 Mobile Safari/537.36"

    /** _sop=13 sắp xếp theo giao dịch đã bán gần nhất (Ended recently) */
    fun searchUrl(query: String, soldOnly: Boolean = true): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return if (soldOnly) {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&LH_Sold=1&LH_Complete=1&_ipg=60&_sop=13"
        } else {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&_ipg=60&_sop=15"
        }
    }

    /** Lấy tối đa 10 giao dịch đã bán gần nhất (5-10 last sold) trên eBay. */
    fun fetchLastSold(query: String, limit: Int = 10): FetchResult {
        val soldHtml = fetchHtml(searchUrl(query, soldOnly = true))
        val soldList = parse(soldHtml).take(limit)
        if (soldList.isNotEmpty()) {
            return FetchResult(soldList, isSoldData = true)
        }
        val activeHtml = fetchHtml(searchUrl(query, soldOnly = false))
        val activeList = parse(activeHtml).take(limit)
        return FetchResult(activeList, isSoldData = false)
    }

    private fun fetchHtml(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Cache-Control", "no-cache")
            .build()
        val html = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("eBay trả về lỗi HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
        if (html.contains("Pardon Our Interruption", true) || html.contains("captcha", true)) {
            throw RuntimeException("eBay đang tạm chặn truy cập tự động (captcha). Hãy bấm 'Mở Web eBay' để xem trực tiếp.")
        }
        return html
    }

    fun parse(html: String): List<Sale> {
        val doc = Jsoup.parse(html, "https://www.ebay.com/")
        val items = doc.select("li.s-item, li.s-card, div.s-item__wrapper")
        val soldRegex = Regex("Sold\\s+([A-Z][a-z]{2}\\s+\\d{1,2},\\s+\\d{4})")
        val priceRegex = Regex("\\$\\s?([0-9][0-9,]*\\.?[0-9]*)")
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
}
