package com.tbest.cardpricer

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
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
        .readTimeout(20, TimeUnit.SECONDS)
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
     * Thu thập dữ liệu 5-10 Last Sold hoàn toàn ngầm, không cần tài khoản eBay, không popup Captcha:
     * Bước 1: Dùng WebView chạy ngầm tải trang thật https://130point.com/sales/, tự nhập từ khóa và bấm tìm kiếm.
     * Bước 2: Nếu 130point chậm/lỗi -> tự động lấy dữ liệu từ SportsCardsPro & PriceCharting (cơ sở dữ liệu giá thẻ mở).
     */
    fun fetchLastSoldFullyAuto(
        context: Context,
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

        fetchVia130PointWebView(context, cleanQuery, limit) { res130 ->
            res130.fold(
                onSuccess = { list ->
                    if (list.isNotEmpty()) {
                        onResult(Result.success(FetchResult(list, isSoldData = true, sourceName = "eBay Last Sold (130point)")))
                    } else {
                        fallbackToCardDatabases(cleanQuery, limit, "130point trả về 0 kết quả", onResult)
                    }
                },
                onFailure = { err ->
                    fallbackToCardDatabases(cleanQuery, limit, err.message ?: "Lỗi 130point", onResult)
                }
            )
        }
    }

    private fun fallbackToCardDatabases(
        query: String,
        limit: Int,
        reason130: String,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            // Nguồn 2: SportsCardsPro (Chuyên thẻ bóng đá, bóng rổ, bóng chày - dữ liệu eBay Sold tổng hợp)
            val scpSales = try { fetchFromPriceChartingSite("www.sportscardspro.com", query, limit) } catch (_: Exception) { emptyList() }
            if (scpSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(scpSales, isSoldData = true, sourceName = "SportsCardsPro (eBay Sold)")))
                }
                return@Thread
            }

            // Nguồn 3: PriceCharting (Chuyên thẻ Pokémon, Yu-Gi-Oh!, One Piece, thể thao)
            val pcSales = try { fetchFromPriceChartingSite("www.pricecharting.com", query, limit) } catch (_: Exception) { emptyList() }
            if (pcSales.isNotEmpty()) {
                mainHandler.post {
                    onResult(Result.success(FetchResult(pcSales, isSoldData = true, sourceName = "PriceCharting (eBay Sold)")))
                }
                return@Thread
            }

            mainHandler.post {
                onResult(Result.failure(RuntimeException(
                    "Không lấy được dữ liệu tự động ($reason130). Hãy kiểm tra kết nối mạng hoặc thử từ khóa ngắn hơn (VD: messi donruss)."
                )))
            }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun fetchVia130PointWebView(
        context: Context,
        query: String,
        limit: Int,
        callback: (Result<List<Sale>>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            var finished = false
            var submitted = false
            var ticks = 0

            val webView = WebView(context.applicationContext)
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webView, true)
            }
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadsImagesAutomatically = false
                blockNetworkImage = true
            }

            fun done(res: Result<List<Sale>>) {
                if (finished) return
                finished = true
                mainHandler.removeCallbacksAndMessages(null)
                try {
                    webView.stopLoading()
                    webView.destroy()
                } catch (_: Exception) {}
                callback(res)
            }

            val escapedQuery = query.replace("\\", "\\\\").replace("'", "\\'")

            val poller = object : Runnable {
                override fun run() {
                    if (finished) return
                    ticks++
                    if (ticks > 22) { // ~22 giây timeout
                        done(Result.failure(RuntimeException("130point phản hồi chậm")))
                        return
                    }

                    if (!submitted) {
                        // Kiểm tra xem form tìm kiếm của 130point đã sẵn sàng chưa, nếu sẵn sàng thì tự điền từ khóa và bấm tìm
                        val submitJs = """
                            (function() {
                                var inp = document.querySelector('#searchBar, input[name="query"], input[type="text"]');
                                var btn = document.querySelector('#searchButton, button[type="submit"], input[type="submit"]');
                                if (inp && btn) {
                                    inp.value = '$escapedQuery';
                                    inp.dispatchEvent(new Event('input', { bubbles: true }));
                                    btn.click();
                                    return 'SUBMITTED';
                                }
                                return 'WAITING';
                            })();
                        """.trimIndent()

                        webView.evaluateJavascript(submitJs) { res ->
                            if (res != null && res.contains("SUBMITTED")) {
                                submitted = true
                            }
                            mainHandler.postDelayed(this, 1000)
                        }
                    } else {
                        // Đã bấm tìm kiếm -> đọc HTML bảng kết quả trả về
                        webView.evaluateJavascript("document.documentElement.outerHTML") { rawJson ->
                            val html = decodeJsString(rawJson)
                            val sales = parse130PointHtml(html)
                            if (sales.isNotEmpty()) {
                                done(Result.success(sales.take(limit)))
                            } else if (html.contains("No results found", true) || html.contains("0 results", true)) {
                                done(Result.success(emptyList()))
                            } else {
                                mainHandler.postDelayed(this, 1000)
                            }
                        }
                    }
                }
            }

            webView.webViewClient = WebViewClient()
            webView.loadUrl("https://130point.com/sales/")
            mainHandler.postDelayed(poller, 1500)
        }
    }

    private fun decodeJsString(jsResult: String?): String {
        if (jsResult == null || jsResult == "null") return ""
        return try {
            JSONArray("[$jsResult]").getString(0)
        } catch (_: Exception) {
            jsResult
        }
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

    /**
     * Lấy giá thẻ từ SportsCardsPro / PriceCharting (cơ sở dữ liệu mở, không chặn HTTP, tổng hợp giá eBay Sold).
     */
    private fun fetchFromPriceChartingSite(domain: String, query: String, limit: Int): List<Sale> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://$domain/search-products?q=$encoded&type=prices"
        val req = Request.Builder()
            .url(searchUrl)
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val html = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string() ?: ""
        }

        val doc = Jsoup.parse(html, "https://$domain/")
        val out = ArrayList<Sale>()
        val priceRegex = Regex("""\$\s?([0-9][0-9,]*\.?[0-9]*)""")

        // Bảng kết quả tìm kiếm trên SportsCardsPro / PriceCharting
        val rows = doc.select("table#games_table tbody tr, table.hoverable-rows tbody tr")
        for (row in rows) {
            val titleEl = row.selectFirst("td.title a") ?: continue
            val title = titleEl.text().trim()
            val setEl = row.selectFirst("td.console a")?.text()?.trim() ?: ""
            val fullTitle = if (setEl.isNotEmpty()) "$title ($setEl)" else title
            val itemUrl = titleEl.absUrl("href")

            // Cột giá Ungraded (thẻ thường) thường là td.used_price
            val ungradedText = row.selectFirst("td.used_price")?.text()?.trim() ?: ""
            val priceStr = priceRegex.find(ungradedText)?.groupValues?.get(1)?.replace(",", "") ?: continue
            val price = priceStr.toDoubleOrNull() ?: continue
            if (price <= 0.0) continue

            out.add(Sale(fullTitle, price, "Giá thị trường (Ungraded)", itemUrl))
            if (out.size >= limit) break
        }
        return out
    }
}
