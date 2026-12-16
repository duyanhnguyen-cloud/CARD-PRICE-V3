package com.tbest.cardpricer

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean,
    val sourceName: String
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

    fun searchUrl(query: String, soldOnly: Boolean = true): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return if (soldOnly) {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&LH_Sold=1&LH_Complete=1&_ipg=60&_sop=13"
        } else {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&_ipg=60&_sop=15"
        }
    }

    /**
     * Tự động thu thập 5-10 giao dịch eBay Last Sold hoàn toàn ngầm qua máy chủ dữ liệu thẻ 130point
     * (không cần đăng nhập eBay, không bị Captcha hay HTTP 403).
     */
    fun fetchLastSoldAuto(query: String, limit: Int = 10): FetchResult {
        // Nguồn 1: 130point.com (Chuyên dữ liệu eBay Sold thực tế cho thẻ sưu tầm, bao gồm cả giá Best Offer accepted)
        try {
            val sales130 = fetchFrom130Point(query, limit)
            if (sales130.isNotEmpty()) {
                return FetchResult(sales130, isSoldData = true, sourceName = "eBay Last Sold (qua 130point)")
            }
        } catch (_: Exception) {
            // Chuyển sang nguồn dự phòng nếu 130point tạm bận
        }

        // Nguồn 2: Dự phòng qua trang tìm kiếm eBay quốc tế (ebay.co.uk / ebay.ca ít bị chặn hơn ebay.com)
        val fallbackDomains = listOf("www.ebay.co.uk", "www.ebay.ca", "www.ebay.com.au")
        for (domain in fallbackDomains) {
            try {
                val sales = fetchFromEbayMirror(domain, query, soldOnly = true, limit = limit)
                if (sales.isNotEmpty()) {
                    return FetchResult(sales, isSoldData = true, sourceName = "eBay Last Sold ($domain)")
                }
            } catch (_: Exception) {}
        }

        // Nguồn 3: Nếu thẻ quá hiếm chưa có giao dịch đã bán -> lấy giá đang rao bán tham khảo
        for (domain in fallbackDomains) {
            try {
                val activeSales = fetchFromEbayMirror(domain, query, soldOnly = false, limit = limit)
                if (activeSales.isNotEmpty()) {
                    return FetchResult(activeSales, isSoldData = false, sourceName = "Giá đang rao bán ($domain)")
                }
            } catch (_: Exception) {}
        }

        throw RuntimeException("Không tìm thấy giao dịch khớp hoặc kết nối mạng bị gián đoạn. Hãy thử rút gọn từ khóa (chỉ để Tên cầu thủ + Hãng).")
    }

    private fun fetchFrom130Point(query: String, limit: Int): List<Sale> {
        val formBody = FormBody.Builder()
            .add("query", query)
            .add("type", "2")
            .add("subcat", "-1")
            .add("tab_id", "1")
            .add("tz", "Asia/Ho_Chi_Minh")
            .add("sort", "EndTimeSoonest")
            .build()

        val req = Request.Builder()
            .url("https://back.130point.com/sales/")
            .post(formBody)
            .header("User-Agent", UA)
            .header("Origin", "https://130point.com")
            .header("Referer", "https://130point.com/sales/")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val html = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }

        return parse130PointHtml(html).take(limit)
    }

    fun parse130PointHtml(html: String): List<Sale> {
        val doc = Jsoup.parse(html, "https://130point.com/")
        val out = ArrayList<Sale>()
        val seenUrls = HashSet<String>()
        val priceRegex = Regex("""(?:Sale Price|Price|Sold for|USD|\$)[^0-9]{0,10}([0-9][0-9,]*\.?[0-9]*)""", RegexOption.IGNORE_CASE)
        val dollarRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")
        val dateRegex = Regex("""(?:Date|Sold|Ended)[:\s]+([A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}|\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}/\d{4})""", RegexOption.IGNORE_CASE)

        val rows = doc.select("tr#rows_data, table tr, div.card, li.list-group-item")
        for (row in rows) {
            val linkEl = row.selectFirst("a[href*=ebay.com/itm], a[href*=/itm/]") ?: continue
            val title = linkEl.text().trim()
            if (title.length < 5) continue

            val rowText = row.text()
            val priceStr = priceRegex.find(rowText)?.groupValues?.get(1)
                ?: dollarRegex.find(rowText)?.groupValues?.get(1)
                ?: continue
            val price = priceStr.replace(",", "").toDoubleOrNull() ?: continue
            if (price <= 0.0) continue

            val url = linkEl.absUrl("href").substringBefore("?")
            if (url.isNotEmpty() && !seenUrls.add(url)) continue

            val date = dateRegex.find(rowText)?.groupValues?.get(1) ?: ""
            out.add(Sale(title, price, date, url))
        }
        return out
    }

    private fun fetchFromEbayMirror(domain: String, query: String, soldOnly: Boolean, limit: Int): List<Sale> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = if (soldOnly) {
            "https://$domain/sch/i.html?_nkw=$encoded&LH_Sold=1&LH_Complete=1&_ipg=60&_sop=13"
        } else {
            "https://$domain/sch/i.html?_nkw=$encoded&_ipg=60&_sop=15"
        }

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()

        val html = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
        if (html.contains("Pardon Our Interruption", true) || html.contains("captcha", true)) {
            throw RuntimeException("Captcha")
        }

        val doc = Jsoup.parse(html, "https://$domain/")
        val items = doc.select("li.s-item, li.s-card, div.s-item__wrapper")
        val soldRegex = Regex("""Sold\s+([A-Z][a-z]{2}\s+\d{1,2},?\s+\d{4})""")
        val priceRegex = Regex("""(?:\$|US\s?\$)\s?([0-9][0-9,]*\.?[0-9]*)""")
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
            val itemUrl = el.selectFirst("a[href*=/itm/]")?.absUrl("href")?.substringBefore("?") ?: ""
            if (itemUrl.isNotEmpty() && !seenUrls.add(itemUrl)) continue

            out.add(Sale(title, price, date, itemUrl))
            if (out.size >= limit) break
        }
        return out
    }
}
