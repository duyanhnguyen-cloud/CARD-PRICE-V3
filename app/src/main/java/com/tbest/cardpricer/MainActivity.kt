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
import android.widget.CheckBox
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
import java.io.FileOutputStream
import java.net.URLEncoder

class MainActivity : ComponentActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var preview: ImageView
    private lateinit var lensBtn: Button
    private lateinit var ocrLabel: TextView
    private lateinit var queryInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var rateInput: EditText
    private lateinit var marginInput: EditText
    private lateinit var excludeGradedCheck: CheckBox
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

        root.addView(label("Định Giá Thẻ eBay (ScraperAPI)", 21f, true, "#111827"))
        root.addView(label("Chụp ảnh thẻ → Quét tên hoặc Google Lens → Cào trực tiếp 5–10 giao dịch đã bán gần nhất từ eBay.com", 13f, false, "#4B5563"))

        // Card 1: Camera, Ảnh & Google Lens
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

        lensBtn = styledButton("👁️ Quét Hình Ảnh Thẻ (Google Lens)", "#7C3AED") {
            searchByImageWithLens()
        }.apply {
            visibility = View.GONE
        }
        card1.addView(lensBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        ocrLabel = label("Bấm 'Chụp ảnh thẻ' để quét chữ & hình ảnh tự động.", 13f, false, "#6B7280")
        card1.addView(ocrLabel)
        root.addView(card1, card1Params)

        // Card 2: Tìm kiếm & Cấu hình ScraperAPI
        val card2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", "#E5E7EB", 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val card2Params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }

        card2.addView(label("Từ khóa tìm kiếm thẻ:", 13f, true))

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

        // Cấu hình ScraperAPI Key
        card2.addView(label("ScraperAPI Key (để cào trực tiếp 100% eBay Last Sold không Captcha):", 13f, true, "#1D4ED8"))
        val apiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        apiKeyInput = EditText(this).apply {
            hint = "Dán ScraperAPI Key miễn phí vào đây..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            textSize = 13f
            background = roundedBg("#EFF6FF", "#93C5FD", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("scraper_api_key", ""))
        }
        val getKeyBtn = styledButton("Lấy Key", "#1D4ED8") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dashboard.scraperapi.com/signup")))
        }
        apiRow.addView(apiKeyInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        apiRow.addView(getKeyBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card2.addView(apiRow)

        card2.addView(label("Số giao dịch đã bán gần nhất (Last Sold) dùng để định giá:", 13f, true))
        limitGroup = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        radio5 = RadioButton(this).apply {
            text = "5 giao dịch gần nhất"
            textSize = 13f
            id = View.generateViewId()
        }
        radio10 = RadioButton(this).apply {
            text = "10 giao dịch gần nhất"
            textSize = 13f
            id = View.generateViewId()
        }
        limitGroup.addView(radio5, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        limitGroup.addView(radio10, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val savedLimit = prefs.getInt("sold_limit", 10)
        if (savedLimit == 5) radio5.isChecked = true else radio10.isChecked = true
        card2.addView(limitGroup)

        excludeGradedCheck = CheckBox(this).apply {
            text = "Bỏ qua thẻ đã chấm điểm (PSA, BGS, SGC, CGC)"
            textSize = 13f
            setTextColor(Color.parseColor("#374151"))
            isChecked = prefs.getBoolean("exclude_graded", true)
        }
        card2.addView(excludeGradedCheck)

        card2.addView(label("Tỷ giá USD→VNĐ & % Lợi nhuận cộng thêm:", 13f, true))
        val settingsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rateInput = EditText(this).apply {
            hint = "Tỷ giá (VD: 26000)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
            background = roundedBg("#F9FAFB", "#D1D5DB", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("rate", "26000"))
        }
        marginInput = EditText(this).apply {
            hint = "Lợi nhuận % (VD: 20)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
            background = roundedBg("#F9FAFB", "#D1D5DB", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("margin", "20"))
        }
        settingsRow.addView(rateInput, btnParamsLeft)
        settingsRow.addView(marginInput, btnParamsRight)
        card2.addView(settingsRow)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        actionRow.addView(styledButton("🔍 Cào Giá eBay Ngay", "#059669") { search() }, btnParamsLeft)
        actionRow.addView(styledButton("🌐 Xem Trên eBay", "#D97706") { openEbay() }, btnParamsRight)
        card2.addView(actionRow)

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

    // ---------- Camera & Hình ảnh ----------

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
        ocrLabel.text = "⏳ Đang trích xuất chữ từ ảnh thẻ..."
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
                lensBtn.visibility = View.VISIBLE
                runOcr(bmp)
            }
        }.start()
    }

    private fun runOcr(bmp: Bitmap) {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { result ->
                val text = result.text
                val query = QueryBuilder.fromOcr(text)
                if (query.isNotBlank()) {
                    queryInput.setText(query)
                }
                ocrLabel.text = if (text.isBlank()) {
                    "⚠️ Không nhận diện được chữ trên ảnh. Hãy bấm 'Quét Hình Ảnh Thẻ (Google Lens)' ở trên!"
                } else {
                    "✅ Đã quét: " + text.replace("\n", " · ").take(180)
                }
            }
            .addOnFailureListener { e ->
                ocrLabel.text = "❌ Lỗi nhận diện chữ: ${e.message}"
            }
    }

    private fun searchByImageWithLens() {
        val bmp = currentBitmap
        if (bmp == null) {
            toast("Vui lòng chụp hoặc chọn ảnh thẻ trước")
            return
        }

        try {
            val dir = File(cacheDir, "images").apply { mkdirs() }
            val shareFile = File(dir, "lens_query.jpg")
            FileOutputStream(shareFile).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            val contentUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", shareFile)

            val lensPackages = listOf("com.google.ar.lens", "com.google.android.googlequicksearchbox")
            for (pkg in lensPackages) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    setPackage(pkg)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (intent.resolveActivity(packageManager) != null) {
                    startActivity(intent)
                    return
                }
            }
            uploadAndOpenWebLens(bmp)
        } catch (_: Exception) {
            uploadAndOpenWebLens(bmp)
        }
    }

    private fun uploadAndOpenWebLens(bmp: Bitmap) {
        toast("Đang tải ảnh lên Google Lens để nhận diện thẻ...")
        progress.visibility = View.VISIBLE
        Thread {
            try {
                val imageUrl = EbayClient.uploadImageForLens(bmp)
                val lensWebUrl = "https://lens.google.com/uploadbyurl?url=" + URLEncoder.encode(imageUrl, "UTF-8")
                runOnUiThread {
                    progress.visibility = View.GONE
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(lensWebUrl)))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    toast("Lỗi mở Google Lens: ${e.message}")
                }
            }
        }.start()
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

    // ---------- Tra giá tự động ----------

    private fun buildEffectiveQuery(): String {
        val raw = queryInput.text.toString().trim()
        if (raw.isEmpty()) return ""
        return if (excludeGradedCheck.isChecked && !raw.contains("-PSA", true)) {
            "$raw -PSA -BGS -SGC -CGC"
        } else {
            raw
        }
    }

    private fun openEbay() {
        val q = buildEffectiveQuery()
        if (q.isEmpty()) { toast("Vui lòng nhập tên thẻ cần tra trước"); return }
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(EbayClient.searchUrl(q, soldOnly = true))))
    }

    private fun search() {
        val rawQ = queryInput.text.toString().trim()
        if (rawQ.isEmpty()) { toast("Vui lòng chụp ảnh hoặc nhập tên thẻ trước"); return }
        val effectiveQ = buildEffectiveQuery()
        val limit = if (radio5.isChecked) 5 else 10
        val apiKey = apiKeyInput.text.toString().trim()

        val rate = rateInput.text.toString().toDoubleOrNull() ?: 26000.0
        val margin = marginInput.text.toString().toDoubleOrNull() ?: 0.0
        prefs.edit()
            .putString("rate", rate.toString())
            .putString("margin", margin.toString())
            .putString("scraper_api_key", apiKey)
            .putBoolean("exclude_graded", excludeGradedCheck.isChecked)
            .putInt("sold_limit", limit)
            .apply()

        progress.visibility = View.VISIBLE
        resultCard.visibility = View.GONE
        salesBox.removeAllViews()

        EbayClient.fetchLastSold(effectiveQ, limit, apiKey) { res ->
            res.fold(
                onSuccess = { fetchRes -> showResult(fetchRes, rate, margin) },
                onFailure = { e ->
                    progress.visibility = View.GONE
                    resultCard.visibility = View.VISIBLE
                    resultCard.background = roundedBg("#FEF2F2", "#FCA5A5", 14)
                    resultText.setTextColor(Color.parseColor("#991B1B"))
                    copyPriceBtn.visibility = View.GONE
                    resultText.text = "❌ Lỗi tra giá: ${e.message}"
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
            resultText.text = "⚠️ Không tìm thấy giao dịch khớp trên eBay.\n" +
                "Mẹo: Rút gọn từ khóa hoặc bấm '👁️ Quét Hình Ảnh Thẻ (Google Lens)'!"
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

        salesBox.addView(label("Danh sách ${sales.size} giao dịch gần nhất (bấm để xem trên eBay):", 14f, true, "#111827"))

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
