package com.tbest.cardpricer

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var preview: ImageView
    private lateinit var visualScanBtn: Button
    private lateinit var visualResultsBox: LinearLayout
    private lateinit var ocrLabel: TextView
    private lateinit var queryInput: EditText
    private lateinit var rateInput: EditText
    private lateinit var marginInput: EditText
    private lateinit var limitGroup: RadioGroup
    private lateinit var radio5: RadioButton
    private lateinit var radio10: RadioButton
    private lateinit var progress: ProgressBar
    private lateinit var resultCard: LinearLayout
    private lateinit var resultText: TextView
    private lateinit var copyPriceBtn: Button
    private lateinit var salesBox: LinearLayout
    private var photoUri: Uri? = null
    private var currentBitmap: Bitmap? = null
    private var lastSuggestedPriceText: String = ""

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) handleImage(uri)
        }

    private val takePhoto =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            if (ok) photoUri?.let { handleImage(it) }
        }

    private val requestCameraPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) openCameraInternal()
            else toast("Cần cấp quyền Camera để chụp ảnh thẻ")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        setContentView(buildUi())
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(bgColor: String, strokeColor: String? = null, radiusDp: Int = 12): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgColor))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), Color.parseColor(strokeColor))
        }

    private fun label(text: String, size: Float = 14f, bold: Boolean = false, color: String = "#1F2937"): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun styledButton(text: String, bgHex: String, textHex: String = "#FFFFFF", onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 14f
            isAllCaps = false
            setTextColor(Color.parseColor(textHex))
            background = roundedBg(bgHex, null, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { onClick() }
        }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F3F4F6"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }

        root.addView(label("Định Giá Thẻ Tự Động", 21f, true, "#111827"))
        root.addView(label("Chụp ảnh thẻ → Nhận diện hình ảnh & chữ chuẩn xác → Định giá theo 5–10 Last Sold", 13f, false, "#4B5563"))

        // Khối 1: Camera & Nhận diện hình ảnh
        val card1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", "#E5E7EB", 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val card1Params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnParamsLeft = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
        val btnParamsRight = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }

        btnRow.addView(styledButton("📷 Chụp ảnh thẻ", "#2563EB") { launchCamera() }, btnParamsLeft)
        btnRow.addView(styledButton("🖼️ Chọn ảnh có sẵn", "#4B5563") { pickImage.launch("image/*") }, btnParamsRight)
        card1.addView(btnRow)

        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            maxHeight = dp(240)
            visibility = View.GONE
        }
        card1.addView(preview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        visualScanBtn = styledButton("👁️ Nhận diện lại bằng AI (Vision)", "#7C3AED") {
            runInAppVisualRecognition()
        }.apply {
            visibility = View.GONE
        }
        card1.addView(visualScanBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        visualResultsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        card1.addView(visualResultsBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        ocrLabel = label("Bấm 'Chụp ảnh thẻ' để nhận diện tự động.", 13f, false, "#6B7280")
        card1.addView(ocrLabel)
        root.addView(card1, card1Params)

        // Khối 2: Từ khóa & Định giá
        val card2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", "#E5E7EB", 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val card2Params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }

        card2.addView(label("Tên thẻ / Từ khóa định giá:", 13f, true))

        val queryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        queryInput = EditText(this).apply {
            hint = "VD: donruss lionel messi"
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 15f
            background = roundedBg("#F9FAFB", "#D1D5DB", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val clearBtn = styledButton("Xóa", "#E5E7EB", "#374151") {
            queryInput.setText("")
            queryInput.requestFocus()
        }
        queryRow.addView(queryInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        queryRow.addView(clearBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card2.addView(queryRow)

        limitGroup = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        radio5 = RadioButton(this).apply {
            text = "5 Last Sold gần nhất"
            textSize = 13f
            id = View.generateViewId()
        }
        radio10 = RadioButton(this).apply {
            text = "10 Last Sold gần nhất"
            textSize = 13f
            id = View.generateViewId()
        }
        limitGroup.addView(radio5, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        limitGroup.addView(radio10, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val savedLimit = prefs.getInt("sold_limit", 10)
        if (savedLimit == 5) radio5.isChecked = true else radio10.isChecked = true
        card2.addView(limitGroup)

        card2.addView(label("Tỷ giá USD→VNĐ & % Lợi nhuận cộng thêm:", 13f, true))
        val settingsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rateInput = EditText(this).apply {
            hint = "Tỷ giá (26000)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
            background = roundedBg("#F9FAFB", "#D1D5DB", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("rate", "26000"))
        }
        marginInput = EditText(this).apply {
            hint = "Lợi nhuận % (20)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
            background = roundedBg("#F9FAFB", "#D1D5DB", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("margin", "20"))
        }
        settingsRow.addView(rateInput, btnParamsLeft)
        settingsRow.addView(marginInput, btnParamsRight)
        card2.addView(settingsRow)

        val searchBtn = styledButton("🔍 Định Giá Ngay", "#059669") { search() }
        card2.addView(searchBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        root.addView(card2, card2Params)

        progress = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(16)
        })

        resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#ECFDF5", "#6EE7B7", 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            visibility = View.GONE
        }
        val resultCardParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) }

        resultText = label("", 15f, false, "#064E3B")
        resultCard.addView(resultText)

        copyPriceBtn = styledButton("📋 Sao chép giá gợi ý", "#047857") {
            if (lastSuggestedPriceText.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Giá thẻ", lastSuggestedPriceText))
                toast("Đã sao chép: $lastSuggestedPriceText")
            }
        }
        resultCard.addView(copyPriceBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        root.addView(resultCard, resultCardParams)

        salesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(salesBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        scroll.addView(root)
        return scroll
    }

    private fun launchCamera() {
        val perm = Manifest.permission.CAMERA
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            openCameraInternal()
        } else {
            requestCameraPerm.launch(perm)
        }
    }

    private fun openCameraInternal() {
        try {
            val dir = File(cacheDir, "images").apply { mkdirs() }
            val file = File.createTempFile("card_", ".jpg", dir)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            photoUri = uri
            takePhoto.launch(uri)
        } catch (e: Exception) {
            toast("Không mở được camera: ${e.message}")
        }
    }

    private fun handleImage(uri: Uri) {
        ocrLabel.text = "⏳ Đang đọc file ảnh (mẹo: đặt 1 thẻ ở giữa khung)..."
        visualResultsBox.removeAllViews()
        visualResultsBox.visibility = View.GONE
        Thread {
            val bmp = try { loadBitmap(uri) } catch (e: Exception) { null }
            runOnUiThread {
                if (bmp == null) {
                    ocrLabel.text = "❌ Không đọc được file ảnh này."
                    return@runOnUiThread
                }
                currentBitmap = bmp
                preview.visibility = View.VISIBLE
                preview.setImageBitmap(bmp)
                visualScanBtn.visibility = View.VISIBLE
                runInAppVisualRecognition()
            }
        }.start()
    }

    private fun runOcrFallback(bmp: Bitmap) {
        ocrLabel.text = "⏳ Đang thử đọc chữ dự phòng (OCR)..."
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { result ->
                val query = QueryBuilder.fromOcr(result.text)
                if (query.isNotBlank()) {
                    queryInput.setText(query)
                    ocrLabel.text = "ℹ️ OCR dự phòng: $query"
                    search()
                } else {
                    ocrLabel.text = "⚠️ OCR không đọc được chữ rõ trên thẻ."
                }
            }
            .addOnFailureListener {
                ocrLabel.text = "⚠️ OCR dự phòng gặp lỗi."
            }
    }

    private fun runInAppVisualRecognition() {
        val bmp = currentBitmap
        if (bmp == null) {
            toast("Vui lòng chụp hoặc chọn ảnh thẻ trước")
            return
        }

        visualScanBtn.isEnabled = false
        visualScanBtn.text = "⏳ Đang nhận diện thẻ bằng Vision AI..."
        ocrLabel.text = "⏳ Đang gửi ảnh để AI phân tích hình ảnh thẻ..."
        visualResultsBox.removeAllViews()
        visualResultsBox.visibility = View.VISIBLE
        visualResultsBox.addView(label("⏳ Đang đối chiếu hình ảnh thẻ bằng Vision AI...", 13f, false, "#6D28D9"))

        VisionClient.identifyCard(bmp) { res ->
            visualScanBtn.isEnabled = true
            visualScanBtn.text = "👁️ Nhận diện lại bằng AI (Vision)"
            visualResultsBox.removeAllViews()

            res.fold(
                onSuccess = { card ->
                    if (!card.isCard || (card.player.isBlank() && card.searchQuery.isBlank())) {
                        ocrLabel.text = "⚠️ Không thấy thẻ rõ ràng trong ảnh."
                        visualResultsBox.addView(label(
                            card.note.ifBlank { "Đặt 1 thẻ ngay giữa khung ảnh, đủ sáng rồi chụp lại." },
                            13f, false, "#92400E"
                        ))
                        return@fold
                    }

                    val primaryQ = card.searchQuery.ifEmpty { card.shortQuery }.ifEmpty { card.summaryTitle() }
                    val fallbackQ = card.shortQuery.takeIf { it.isNotBlank() && !it.equals(primaryQ, ignoreCase = true) }
                    val confLabel = when (card.confidence) {
                        "high" -> "Cao"
                        "medium" -> "Trung bình"
                        else -> "Thấp"
                    }

                    val cardItem = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedBg("#F5F3FF", "#C4B5FD", 8)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        setOnClickListener {
                            queryInput.setText(primaryQ)
                            search(fallbackQuery = fallbackQ)
                        }
                    }
                    cardItem.addView(TextView(this).apply {
                        text = "🎯 ${card.summaryTitle()}"
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor("#4C1D95"))
                    })
                    val meta = buildString {
                        append("Độ tin cậy: $confLabel")
                        if (card.subset.isNotEmpty()) append(" • Subset: ${card.subset}")
                        if (card.cardNumber.isNotEmpty()) append(" • Mã: ${card.cardNumber}")
                    }
                    cardItem.addView(TextView(this).apply {
                        text = meta
                        textSize = 12f
                        setTextColor(Color.parseColor("#5B21B6"))
                    })
                    if (card.note.isNotEmpty()) {
                        cardItem.addView(TextView(this).apply {
                            text = card.note
                            textSize = 12f
                            setTextColor(Color.parseColor("#6B7280"))
                            setPadding(0, dp(2), 0, 0)
                        })
                    }
                    visualResultsBox.addView(cardItem)

                    if (fallbackQ != null) {
                        val altBtn = styledButton("Tìm rộng hơn: $fallbackQ", "#EDE9FE", "#5B21B6") {
                            queryInput.setText(fallbackQ)
                            search()
                        }
                        visualResultsBox.addView(altBtn, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(6) })
                    }

                    queryInput.setText(primaryQ)
                    ocrLabel.text = "✅ AI nhận diện: ${card.summaryTitle()}"
                    search(fallbackQuery = fallbackQ)
                },
                onFailure = { err ->
                    ocrLabel.text = "⚠️ Không nhận diện được bằng AI."
                    visualResultsBox.addView(label("❌ Lỗi Vision AI: ${err.message}", 13f, false, "#991B1B"))
                    val ocrBtn = styledButton("Thử đọc chữ dự phòng (OCR)", "#E5E7EB", "#374151") {
                        runOcrFallback(bmp)
                    }
                    visualResultsBox.addView(ocrBtn, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) })
                }
            )
        }
    }

    private fun loadBitmap(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        val rotation = try {
            contentResolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (e: Exception) { 0 }

        if (rotation == 0) return bmp
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    private fun search(fallbackQuery: String? = null) {
        val rawQ = queryInput.text.toString().trim()
        if (rawQ.isEmpty()) { toast("Vui lòng chụp ảnh hoặc nhập tên thẻ trước"); return }
        val limit = if (radio5.isChecked) 5 else 10

        val rate = rateInput.text.toString().toDoubleOrNull() ?: 26000.0
        val margin = marginInput.text.toString().toDoubleOrNull() ?: 0.0
        prefs.edit()
            .putString("rate", rate.toString())
            .putString("margin", margin.toString())
            .putInt("sold_limit", limit)
            .apply()

        progress.visibility = View.VISIBLE
        resultCard.visibility = View.GONE
        salesBox.removeAllViews()

        EbayClient.fetchLastSoldAuto(rawQ, limit) { res ->
            res.fold(
                onSuccess = { fetchRes -> showResult(fetchRes, rate, margin) },
                onFailure = { e ->
                    if (!fallbackQuery.isNullOrBlank() && !fallbackQuery.equals(rawQ, ignoreCase = true)) {
                        ocrLabel.text = "ℹ️ Không khớp bản kèm mã số, tự thử tìm rộng: $fallbackQuery"
                        queryInput.setText(fallbackQuery)
                        search(fallbackQuery = null)
                    } else {
                        progress.visibility = View.GONE
                        resultCard.visibility = View.VISIBLE
                        resultCard.background = roundedBg("#FEF2F2", "#FCA5A5", 14)
                        resultText.setTextColor(Color.parseColor("#991B1B"))
                        copyPriceBtn.visibility = View.GONE
                        resultText.text = "❌ ${e.message}"
                    }
                }
            )
        }
    }

    private fun showResult(fetchRes: FetchResult, rate: Double, margin: Double) {
        progress.visibility = View.GONE
        resultCard.visibility = View.VISIBLE

        val sales = fetchRes.sales
        val stats = Pricing.stats(sales.map { it.priceUsd })
        if (stats == null) {
            resultCard.background = roundedBg("#FFFBEB", "#FCD34D", 14)
            resultText.setTextColor(Color.parseColor("#92400E"))
            copyPriceBtn.visibility = View.GONE
            resultText.text = "⚠️ Không tìm thấy giao dịch khớp. Hãy bấm '👁️ Nhận diện lại bằng AI (Vision)' ở trên!"
            return
        }

        resultCard.background = roundedBg("#ECFDF5", "#6EE7B7", 14)
        resultText.setTextColor(Color.parseColor("#064E3B"))
        copyPriceBtn.visibility = View.VISIBLE

        val suggested = Pricing.suggestedVnd(stats.median, rate, margin)
        lastSuggestedPriceText = Pricing.vnd(suggested)

        resultText.text = buildString {
            append("💰 GIÁ GỢI Ý BÁN: ${Pricing.vnd(suggested)}\n\n")
            append("• Trung vị (Median): ${Pricing.usd(stats.median)} (≈ ${Pricing.vnd(stats.median * rate)})\n")
            append("• Trung bình (Mean): ${Pricing.usd(stats.mean)} (≈ ${Pricing.vnd(stats.mean * rate)})\n")
            append("• Khoảng giá: ${Pricing.usd(stats.low)} – ${Pricing.usd(stats.high)}\n")
            append("• Nguồn: ${fetchRes.sourceName} (${stats.used}/${stats.total} mẫu chuẩn)")
        }

        salesBox.addView(label("Danh sách ${sales.size} giao dịch đã bán gần nhất:", 14f, true, "#111827"))

        sales.forEachIndexed { index, s ->
            val itemCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg("#FFFFFF", "#E5E7EB", 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                if (s.url.isNotEmpty()) {
                    setOnClickListener {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.url)))
                    }
                }
            }
            val dateInfo = if (s.date.isNotEmpty()) "  •  ${s.date}" else ""
            val priceLine = TextView(this).apply {
                text = "#${index + 1}  ${Pricing.usd(s.priceUsd)} (≈ ${Pricing.vnd(s.priceUsd * rate)})$dateInfo"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#059669"))
            }
            val titleLine = TextView(this).apply {
                text = s.title
                textSize = 13f
                setTextColor(Color.parseColor("#1D4ED8"))
                setPadding(0, dp(3), 0, 0)
            }
            itemCard.addView(priceLine)
            itemCard.addView(titleLine)

            salesBox.addView(itemCard, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
