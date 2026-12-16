package com.tbest.cardpricer

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.jsoup.Jsoup
import java.net.URLEncoder

data class FetchResult(
    val sales: List<Sale>,
    val isSoldData: Boolean,
    val sourceName: String = "eBay"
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

    @SuppressLint("SetJavaScriptEnabled")
    fun fetchLastSoldWithWebView(
        context: Context,
        query: String,
        limit: Int = 10,
        onResult: (Result<FetchResult>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            loadPageInWebView(context, searchUrl(query, soldOnly = true), limit, allowInteractiveCaptcha = true) { soldRes ->
                soldRes.fold(
                    onSuccess = { soldList ->
                        if (soldList.isNotEmpty()) {
                            onResult(Result.success(FetchResult(soldList, isSoldData = true, sourceName = "eBay (Đã bán)")))
                        } else {
                            loadPageInWebView(context, searchUrl(query, soldOnly = false), limit, allowInteractiveCaptcha = false) { activeRes ->
                                activeRes.fold(
                                    onSuccess = { activeList ->
                                        onResult(Result.success(FetchResult(activeList, isSoldData = false, sourceName = "eBay (Đang rao bán)")))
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
        allowInteractiveCaptcha: Boolean,
        callback: (Result<List<Sale>>) -> Unit
    ) {
        var finished = false
        var captchaDialog: Dialog? = null
        var checkCount = 0

        val webView = WebView(context)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // Giữ nguyên User-Agent gốc của hệ thống để khớp hoàn toàn với dấu vân tay TLS của Chrome/Android
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        val handler = Handler(Looper.getMainLooper())

        fun cleanupAndReturn(res: Result<List<Sale>>) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            try {
                cookieManager.flush()
                captchaDialog?.dismiss()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.stopLoading()
                webView.destroy()
            } catch (_: Exception) {}
            callback(res)
        }

        fun showCaptchaPopup() {
            if (captchaDialog != null || !allowInteractiveCaptcha) return
            try {
                val dlg = Dialog(context)
                val container = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(24, 24, 24, 24)
                }
                val header = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val title = TextView(context).apply {
                    text = "eBay yêu cầu xác minh (tích vào ô vuông bên dưới, app sẽ tự động lấy giá ngay sau khi xong):"
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val closeBtn = Button(context).apply {
                    text = "Đóng"
                    setOnClickListener {
                        cleanupAndReturn(Result.failure(RuntimeException("Đã hủy xác minh eBay. Bạn có thể bấm 'Mở Web eBay' để xem trực tiếp.")))
                    }
                }
                header.addView(title)
                header.addView(closeBtn)
                container.addView(header)

                (webView.parent as? ViewGroup)?.removeView(webView)
                container.addView(webView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1100
                ))

                dlg.setContentView(container)
                dlg.setCancelable(false)
                dlg.show()
                captchaDialog = dlg
            } catch (_: Exception) {}
        }

        // Vòng lặp kiểm tra mỗi 1.5 giây xem trang đã vượt qua JS challenge / Captcha và có dữ liệu chưa
        val pollRunnable = object : Runnable {
            override fun run() {
                if (finished) return
                checkCount++
                // Nếu đang hiện Captcha cho người dùng bấm thì cho tối đa 60 giây, ngược lại 20 giây
                val maxChecks = if (captchaDialog != null) 40 else 14
                if (checkCount > maxChecks) {
                    cleanupAndReturn(Result.failure(RuntimeException("Hết thời gian chờ eBay phản hồi. Hãy thử lại hoặc bấm 'Mở Web eBay'.")))
                    return
                }

                webView.evaluateJavascript("document.documentElement.outerHTML") { rawJson ->
                    if (finished) return@evaluateJavascript
                    try {
                        val html = decodeJsString(rawJson)
                        val isChallenge = html.contains("Pardon Our Interruption", true) ||
                            html.contains("Checking your browser", true) ||
                            html.contains("captcha", true)

                        if (isChallenge) {
                            // Đợi 2 lần poll (3 giây) xem JS của eBay có tự giải challenge không; nếu không thì bật popup cho người dùng tích 1 cái
                            if (checkCount >= 3) {
                                showCaptchaPopup()
                            }
                            handler.postDelayed(this, 1500)
                            return@evaluateJavascript
                        }

                        val parsed = parse(html)
                        if (parsed.isNotEmpty() || html.contains("srp-results", true) || html.contains("No exact matches found", true)) {
                            cleanupAndReturn(Result.success(parsed.take(limit)))
                        } else {
                            handler.postDelayed(this, 1500)
                        }
                    } catch (_: Exception) {
                        handler.postDelayed(this, 1500)
                    }
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }
        }

        webView.loadUrl(url)
        handler.postDelayed(pollRunnable, 2000)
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
