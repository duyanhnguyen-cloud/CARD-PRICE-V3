package com.tbest.cardpricer

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

data class VisionCardResult(
    val isCard: Boolean,
    val player: String,
    val year: String,
    val brand: String,
    val setName: String,
    val subset: String,
    val parallel: String,
    val cardNumber: String,
    val searchQuery: String,
    val shortQuery: String,
    val confidence: String,
    val note: String
) {
    fun summaryTitle(): String {
        val parts = ArrayList<String>()
        if (year.isNotEmpty()) parts.add(year)
        if (setName.isNotEmpty()) parts.add(setName)
        else if (brand.isNotEmpty()) parts.add(brand)
        if (subset.isNotEmpty() && !subset.equals("base", ignoreCase = true)) parts.add(subset)
        if (parallel.isNotEmpty()) parts.add("[$parallel]")
        if (player.isNotEmpty()) parts.add(player)
        if (cardNumber.isNotEmpty()) parts.add(cardNumber)
        return parts.joinToString(" ").ifEmpty { searchQuery }
    }
}

object VisionClient {

    // Dán URL Web app Google Apps Script (.../exec) vào đây (không chứa GEMINI_API_KEY)
    const val WORKER_URL = "https://script.google.com/macros/s/AKfycbxarLPi_O6GWZVTu7Ps6E3deE0fczumRDOF1AlD3qT-TvianzVy_yyakyMOMI0u6PpX/exec"

    // Để rỗng vì Apps Script không dùng APP_TOKEN
    private const val APP_TOKEN = ""

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun bitmapToBase64Jpeg(bmp: Bitmap, maxDim: Int = 1024, quality: Int = 82): String {
        val w = bmp.width
        val h = bmp.height
        val scaled = if (maxOf(w, h) > maxDim) {
            val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bmp, nw, nh, true)
        } else {
            bmp
        }
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        if (scaled !== bmp) {
            scaled.recycle()
        }
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    fun identifyCard(
        bmp: Bitmap,
        onResult: (Result<VisionCardResult>) -> Unit
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        val url = WORKER_URL.trim().trimEnd('/')

        if (url.contains("DAN-LINK-") || !url.startsWith("https://")) {
            mainHandler.post {
                onResult(
                    Result.failure(
                        IllegalStateException(
                            "Chưa điền WORKER_URL trong VisionClient.kt. Hãy dán đúng link Google Apps Script kết thúc bằng /exec."
                        )
                    )
                )
            }
            return
        }

        Thread {
            try {
                val b64 = bitmapToBase64Jpeg(bmp)
                val payload = JSONObject().apply {
                    put("image_base64", b64)
                    put("mime_type", "image/jpeg")
                }.toString()

                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .header("Content-Type", "application/json")
                if (APP_TOKEN.isNotBlank()) {
                    reqBuilder.header("X-App-Token", APP_TOKEN)
                }

                val respText = http.newCall(reqBuilder.build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val serverErr = try {
                            JSONObject(body).optString("error", "")
                        } catch (_: Exception) {
                            ""
                        }
                        throw RuntimeException(
                            serverErr.ifBlank { "Backend trả về HTTP ${resp.code}" }
                        )
                    }
                    body
                }

                val trimmed = respText.trim()
                if (!trimmed.startsWith("{")) {
                    throw RuntimeException(
                        "Backend trả về HTML thay vì JSON. Kiểm tra lại quyền 'Bất kỳ ai' và link kết thúc bằng /exec."
                    )
                }

                val root = JSONObject(trimmed)
                if (!root.optBoolean("ok", false)) {
                    throw RuntimeException(root.optString("error", "Không nhận diện được ảnh."))
                }
                val c = root.optJSONObject("card")
                    ?: throw RuntimeException("Thiếu dữ liệu thẻ trong phản hồi.")

                val result = VisionCardResult(
                    isCard = c.optBoolean("is_card", false),
                    player = c.optString("player", "").trim(),
                    year = c.optString("year", "").trim(),
                    brand = c.optString("brand", "").trim(),
                    setName = c.optString("set_name", "").trim(),
                    subset = c.optString("subset", "").trim(),
                    parallel = c.optString("parallel", "").trim(),
                    cardNumber = c.optString("card_number", "").trim(),
                    searchQuery = c.optString("search_query", "").trim(),
                    shortQuery = c.optString("short_query", "").trim(),
                    confidence = c.optString("confidence", "low").trim(),
                    note = c.optString("note", "").trim()
                )
                mainHandler.post { onResult(Result.success(result)) }
            } catch (e: Exception) {
                mainHandler.post { onResult(Result.failure(e)) }
            }
        }.start()
    }
}