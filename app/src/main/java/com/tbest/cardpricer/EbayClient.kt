package com.tbest.cardpricer

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.jsoup.Jsoup
import java.net.URLEncoder

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean
)

object EbayClient {

    fun searchUrl(query: String, soldOnly: Boolean = true): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return if (soldOnly) {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&LH_Sold=1&LH_Complete=1&_ipg=60&_sop=13"
        } else {
            "https://www.ebay.com/sch/i.html?_nkw=$encoded&_ipg=60&_sop=15"
        }
    }

    /**
     * Dùng WebView Chromium thật của Android chạy ngầm để tải eBay, tránh lỗi HTTP 403.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun fetchLastSoldWithWebView(
        context: Context,
        query: String,
        limit: Int = 10,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            loadPageInWebView(context, searchUrl(query, soldOnly = true), limit) { soldRes ->
                soldRes.fold(
                    onSuccess = { soldList ->
                        if (soldList.isNotEmpty()) {
                            onResult(Result.success(FetchResult(soldList, isSoldData = true)))
                        } else {
                            // Nếu chưa có giao dịch đã bán -> fallback sang tin đang rao bán
                            loadPageInWebView(context, searchUrl(query, soldOnly = false), limit) { activeRes ->
                                activeRes.fold(
                                    onSuccess = { activeList ->
                                        onResult(Result.success(FetchResult(activeList, isSoldData = false)))
                                    },
                                    onFailure = { err -> onResult(Result.failure(err)) }
                                )
                            }
                        }
                    },
                    onFailure = { err -> onResult(Result.failure(err)) }
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun loadPageInWebView(
        context: Context,
        url: String,
        limit: Int,
        callback: (Result<List<Sale>>) -> Unit
    ) {
        var finished = false
        val webView = WebView(context.applicationContext)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString =
                "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
        }

        val handler = Handler(Looper.getMainLooper())

        fun cleanupAndReturn(res: Result<List<Sale>>) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            try {
                webView.stopLoading()
                webView.destroy()
            } catch (_: Exception) {}
            callback(res)
        }

        // Timeout 22 giây đề phòng mạng chậm
        handler.postDelayed({
            cleanupAndReturn(Result.failure(RuntimeException("Quá thời gian tải dữ liệu từ eBay. Hãy kiểm tra mạng hoặc bấm 'Mở Web eBay'.")))
        }, 22000)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                if (finished) return
                // Chờ 1.2 giây để JS của eBay render xong danh sách giá
                handler.postDelayed({
                    if (finished) return@postDelayed
                    webView.evaluateJavascript("document.documentElement.outerHTML") { rawJson ->
                        try {
                            val html = decodeJsString(rawJson)
                            if (html.contains("Pardon Our Interruption", true) || html.contains("Checking your browser", true)) {
                                cleanupAndReturn(Result.failure(RuntimeException("eBay yêu cầu xác minh trình duyệt (Captcha). Hãy bấm nút 'Mở Web eBay' để xem trực tiếp.")))
                                return@evaluateJavascript
                            }
                            val parsed = parse(html).take(limit)
                            cleanupAndReturn(Result.success(parsed))
                        } catch (e: Exception) {
                            cleanupAndReturn(Result.failure(e))
                        }
                    }
                }, 1200)
            }
        }

        webView.loadUrl(url)
    }

    private fun decodeJsString(jsResult: String?): String {
        if (jsResult == null || jsResult == "null") return ""
        return try {
            JSONArray("[$jsResult]").getString(0)
        } catch (_: Exception) {
            jsResult
        }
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
