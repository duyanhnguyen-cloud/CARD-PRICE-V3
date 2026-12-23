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
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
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
    private var activeTypeFilter: String = ""
    private val activeTypeFilters = linkedSetOf<String>()
    private var suppressSuggest: Boolean = false
    private var suggestRunnable: Runnable? = null
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var smartSuggestBox: LinearLayout
    private val filterChipViews = linkedMapOf<String, TextView>()
    private lateinit var rateInput: EditText
    private lateinit var marginInput: EditText
    private lateinit var limitGroup: RadioGroup
    private lateinit var radio5: RadioButton
    private lateinit var radio10: RadioButton
    private lateinit var progress: ProgressBar
    private lateinit var loadingBox: LinearLayout
    private lateinit var loadingLogo: ImageView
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
            val shape = roundedBg(bgHex, null, 8)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.parseColor("#26383B36")),
                shape,
                roundedBg("#FFFFFF", null, 8)
            )
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { onClick() }
        }

    private fun buildShopeeBanner(): View {
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", "#DCE3DC", 16)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
                }
            }
            isClickable = true
            isFocusable = true
            contentDescription = "M\u1edf gian h\u00e0ng Shopee"
            setOnClickListener {
                val uri = Uri.parse("https://vn.shp.ee/vLB5Pxww")
                val shopeeIntent = Intent(Intent.ACTION_VIEW, uri).apply { setPackage("com.shopee.vn") }
                try {
                    if (shopeeIntent.resolveActivity(packageManager) != null) startActivity(shopeeIntent)
                    else startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }
            }
        }
        val resId = resources.getIdentifier("shopee_banner", "drawable", packageName)
        if (resId != 0) {
            banner.addView(ImageView(this).apply {
                setImageResource(resId)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(136)
                )
            })
        }
        return banner
    }
    private fun buildLoadingBox(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg("#F0F2EE", "#DCE3DC", 16)
            setPadding(dp(20), dp(18), dp(20), dp(16))
            visibility = View.GONE
        }
        val resId = resources.getIdentifier("shop_logo", "drawable", packageName)
        loadingLogo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (resId != 0) {
                setImageResource(resId)
            }
        }
        if (resId != 0) {
            box.addView(loadingLogo, LinearLayout.LayoutParams(dp(76), dp(76)))
        } else {
            box.addView(ProgressBar(this))
        }
        box.addView(TextView(this).apply {
            text = "\u0110ang t\u1ea3i d\u1eef li\u1ec7u..."
            textSize = 13f
            setTextColor(Color.parseColor("#5F665F"))
            setPadding(0, dp(10), 0, 0)
        })
        return box
    }

    private fun setLoading(show: Boolean) {
        if (::progress.isInitialized) {
            progress.visibility = View.GONE
        }
        if (!::loadingBox.isInitialized) return
        if (show) {
            loadingBox.visibility = View.VISIBLE
            if (::loadingLogo.isInitialized && loadingLogo.drawable != null) {
                loadingLogo.clearAnimation()
                val anim = RotateAnimation(
                    0f, 360f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f
                ).apply {
                    duration = 1400L
                    repeatCount = Animation.INFINITE
                    interpolator = LinearInterpolator()
                }
                loadingLogo.startAnimation(anim)
            }
        } else {
            if (::loadingLogo.isInitialized) loadingLogo.clearAnimation()
            loadingBox.visibility = View.GONE
        }
    }
    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F7F7F5"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(28))
        }

        root.addView(label("Định giá thẻ", 24f, true, "#1C211D"))
        root.addView(label("Tra cứu giao dịch đã bán để ước tính giá.", 14f, false, "#5F665F"))

        root.addView(buildShopeeBanner(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        val card1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(18), 0, 0)
        }
        val card1Params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        card1.addView(label("Ảnh thẻ", 17f, true, "#1C211D"))

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnParamsLeft = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
        val btnParamsRight = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }

        btnRow.addView(styledButton("Chụp ảnh", "#E8EAE6", "#28312A") { launchCamera() }, btnParamsLeft)
        btnRow.addView(styledButton("Chọn ảnh", "#E8EAE6", "#28312A") { pickImage.launch("image/*") }, btnParamsRight)
        card1.addView(btnRow)

        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            maxHeight = dp(240)
            visibility = View.GONE
        }
        card1.addView(preview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        visualScanBtn = styledButton("Nhận diện lại bằng Vision AI", "#E8EAE6", "#28312A") {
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

        ocrLabel = label("", 13f, false, "#5F665F")
        card1.addView(ocrLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        root.addView(card1, card1Params)

        val card2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(22), 0, 0)
        }
        val card2Params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )

        card2.addView(label("Tìm giao dịch", 17f, true, "#1C211D"))

        val queryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        queryInput = EditText(this).apply {
            hint = "Tên thẻ hoặc từ khóa"
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 15f
            background = roundedBg("#FFFFFF", "#D5D9D3", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val clearBtn = styledButton("Xóa", "#E8EAE6", "#28312A") {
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
            text = "5 giao dịch đã bán"
            textSize = 13f
            id = View.generateViewId()
        }
        radio10 = RadioButton(this).apply {
            text = "10 giao dịch đã bán"
            textSize = 13f
            id = View.generateViewId()
        }
        limitGroup.addView(radio5, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        limitGroup.addView(radio10, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val savedLimit = prefs.getInt("sold_limit", 10)
        if (savedLimit == 5) radio5.isChecked = true else radio10.isChecked = true
        card2.addView(limitGroup)

        card2.addView(label("Quy đổi và lợi nhuận", 14f, true, "#343B35"))
        val settingsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rateInput = EditText(this).apply {
            hint = "Tỷ giá USD/VNĐ"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
            background = roundedBg("#FFFFFF", "#D5D9D3", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("rate", "26000"))
        }
        marginInput = EditText(this).apply {
            hint = "Lợi nhuận (%)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 14f
            background = roundedBg("#FFFFFF", "#D5D9D3", 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(prefs.getString("margin", "0"))
        }
        settingsRow.addView(rateInput, btnParamsLeft)
        settingsRow.addView(marginInput, btnParamsRight)
        card2.addView(settingsRow)

        val searchBtn = styledButton("Định giá", "#386B45") { search() }
        card2.addView(searchBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        root.addView(card2, card2Params)

        progress = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(16)
        })
        loadingBox = buildLoadingBox()
        root.addView(loadingBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })

        resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#EAF1E9", null, 10)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
        }
        val resultCardParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) }

        resultText = label("", 15f, false, "#243126")
        resultCard.addView(resultText)

        copyPriceBtn = styledButton("Sao chép giá gợi ý", "#E8EAE6", "#28312A") {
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
        ).apply { topMargin = dp(18) })

        setupSmartSearchUi(root)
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
        ocrLabel.text = "Đang đọc ảnh…"
        visualResultsBox.removeAllViews()
        visualResultsBox.visibility = View.GONE
        Thread {
            val bmp = try { loadBitmap(uri) } catch (e: Exception) { null }
            runOnUiThread {
                if (bmp == null) {
                    ocrLabel.text = "Không đọc được ảnh này."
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
        ocrLabel.text = "Đang thử nhận diện chữ (OCR)…"
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { result ->
                val query = QueryBuilder.fromOcr(result.text)
                if (query.isNotBlank()) {
                    setQueryQuietly(query)
                    ocrLabel.text = "Nhận diện chữ: $query"
                    search()
                } else {
                    ocrLabel.text = "Không nhận diện được chữ rõ trên thẻ."
                }
            }
            .addOnFailureListener {
                ocrLabel.text = "Không thể nhận diện chữ. Bạn có thể nhập tên thẻ."
            }
    }

    private fun runInAppVisualRecognition() {
        val bmp = currentBitmap
        if (bmp == null) {
            toast("Vui lòng chụp hoặc chọn ảnh thẻ trước")
            return
        }

        visualScanBtn.isEnabled = false
        visualScanBtn.text = "Đang nhận diện…"
        ocrLabel.text = "Đang nhận diện thẻ…"
        visualResultsBox.removeAllViews()
        visualResultsBox.visibility = View.VISIBLE
        visualResultsBox.addView(label("Đang đối chiếu ảnh thẻ…", 13f, false, "#5F665F"))

        VisionClient.identifyCard(bmp) { res ->
            visualScanBtn.isEnabled = true
            visualScanBtn.text = "Nhận diện lại bằng Vision AI"
            visualResultsBox.removeAllViews()

            res.fold(
                onSuccess = { card ->
                    if (!card.isCard || (card.player.isBlank() && card.searchQuery.isBlank())) {
                        ocrLabel.text = "Chưa nhận diện được thẻ trong ảnh."
                        visualResultsBox.addView(label(
                            card.note.ifBlank { "Thử chụp lại với thẻ rõ nét và đủ sáng." },
                            13f, false, "#5F665F"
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
                        val selectableBackground = android.util.TypedValue()
                        theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)
                        background = ContextCompat.getDrawable(this@MainActivity, selectableBackground.resourceId)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        isClickable = true
                        isFocusable = true
                        contentDescription = "Chọn ${card.summaryTitle()} để tra cứu giá"
                        setOnClickListener {
                            setQueryQuietly(primaryQ)
                            search(fallbackQuery = fallbackQ)
                        }
                    }
                    cardItem.addView(TextView(this).apply {
                        text = card.summaryTitle()
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor("#1C211D"))
                    })
                    val meta = buildString {
                        append("Độ tin cậy: $confLabel")
                        if (card.subset.isNotEmpty()) append(" • ")
                        if (card.cardNumber.isNotEmpty()) append(" • ")
                    }
                    cardItem.addView(TextView(this).apply {
                        text = meta
                        textSize = 12f
                        setTextColor(Color.parseColor("#5F665F"))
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
                        val altBtn = styledButton("Tìm rộng hơn: $fallbackQ", "#E8EAE6", "#28312A") {
                            setQueryQuietly(fallbackQ)
                            search()
                        }
                        visualResultsBox.addView(altBtn, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(6) })
                    }

                    setQueryQuietly(primaryQ)
                    ocrLabel.text = "Đã nhận diện: ${card.summaryTitle()}"
                    search(fallbackQuery = fallbackQ)
                },
                onFailure = { err ->
                    ocrLabel.text = "Không nhận diện được bằng Vision AI."
                    visualResultsBox.addView(label("Chi tiết: ${err.message}", 13f, false, "#7A3531"))
                    val ocrBtn = styledButton("Thử nhận diện chữ (OCR)", "#E8EAE6", "#28312A") {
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

    private fun search(fallbackQuery: String? = null, exactKey: String? = null) {
        val rawQ = queryInput.text.toString().trim()
        if (rawQ.isEmpty() && exactKey.isNullOrBlank()) {
            toast("Vui lòng chụp ảnh hoặc nhập tên thẻ trước")
            return
        }
        val limit = if (radio5.isChecked) 5 else 10
        if (::smartSuggestBox.isInitialized) smartSuggestBox.visibility = View.GONE
        hideKeyboard()

        val rate = rateInput.text.toString().toDoubleOrNull() ?: 26000.0
        val margin = marginInput.text.toString().toDoubleOrNull() ?: 0.0
        prefs.edit()
            .putString("rate", rate.toString())
            .putString("margin", margin.toString())
            .putInt("sold_limit", limit)
            .apply()

        setLoading(true)
        resultCard.visibility = View.GONE
        salesBox.removeAllViews()

        EbayClient.fetchLastSoldAuto(
            rawQuery = rawQ,
            limit = limit,
            typeFilter = activeTypeFilter,
            exactKey = exactKey,
            allowDidYouMean = fallbackQuery.isNullOrBlank()
        ) { res ->
            res.fold(
                onSuccess = { fetchRes -> showResult(fetchRes, rate, margin) },
                onFailure = { e ->
                    if (!fallbackQuery.isNullOrBlank() && !fallbackQuery.equals(rawQ, ignoreCase = true)) {
                        ocrLabel.text = "Không khớp bản kèm mã số, đang thử tìm rộng hơn: $fallbackQuery"
                        setQueryQuietly(fallbackQuery)
                        search(fallbackQuery = null)
                    } else {
                        setLoading(false)
                        resultCard.visibility = View.VISIBLE
                        resultCard.background = roundedBg("#F7ECEA", null, 10)
                        resultText.setTextColor(Color.parseColor("#713B35"))
                        copyPriceBtn.visibility = View.GONE
                        resultText.text = e.message
                    }
                }
            )
        }
    }
    private fun showResult(fetchRes: FetchResult, rate: Double, margin: Double) {
        setLoading(false)
        resultCard.visibility = View.VISIBLE

        val sales = fetchRes.sales
        val stats = Pricing.stats(sales.map { it.priceUsd })
        if (stats == null) {
            resultCard.background = roundedBg("#F6F0E2", null, 10)
            resultText.setTextColor(Color.parseColor("#65522B"))
            copyPriceBtn.visibility = View.GONE
            resultText.text = "Không tìm thấy giao dịch khớp. Hãy thử từ khóa ngắn hơn."
            return
        }

        if (fetchRes.didYouMean) {
            resultCard.background = roundedBg("#F6F0E2", null, 10)
            resultText.setTextColor(Color.parseColor("#65522B"))
        } else {
            resultCard.background = roundedBg("#EAF1E9", null, 10)
            resultText.setTextColor(Color.parseColor("#243126"))
        }
        copyPriceBtn.visibility = View.VISIBLE

        val detectedSoldRun = fetchRes.matchedCardPrintRun
            ?: sales.mapNotNull { SmartSearch.extractPrintRunFromText(it.title) }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val targetRun = fetchRes.targetPrintRun
            ?: SmartSearch.extractPrintRunFromText(queryInput.text.toString())
        val rarityEst = SmartSearch.estimatePriceForPrintRun(
            basePriceUsd = stats.median,
            targetRun = targetRun,
            soldRun = detectedSoldRun,
            index = EbayClient.currentIndex(),
            isSerialCard = fetchRes.matchedIsSerial || detectedSoldRun != null
        )

        val effectiveMedianUsd = rarityEst?.estimatedUsd ?: stats.median
        val suggested = Pricing.suggestedVnd(effectiveMedianUsd, rate, margin)
        lastSuggestedPriceText = Pricing.vnd(suggested)

        val resultSummary = buildString {
            if (fetchRes.didYouMean) {
                append("Chưa khớp hoàn toàn. Gợi ý gần nhất:\n")
            }
            if (rarityEst != null) {
                val sign = if (rarityEst.pctChange >= 0) "+" else ""
                val baseLabel = if (rarityEst.baseAssumed) "bản thường (~/${rarityEst.baseRun})" else "bản /${rarityEst.baseRun}"
                append("Giá bán gợi ý (/${rarityEst.targetRun}): ${Pricing.vnd(suggested)}\n")
                append("Đề xuất độ hiếm /${rarityEst.targetRun}: ~${Pricing.usd(rarityEst.estimatedUsd)} ($sign${rarityEst.pctChange}% so với $baseLabel gốc ${Pricing.usd(stats.median)})\n\n")
            } else {
                append("Giá bán gợi ý: ${Pricing.vnd(suggested)}\n\n")
            }
            append("Giá trung bình: ${Pricing.usd(stats.mean)} (≈ ${Pricing.vnd(stats.mean * rate)})")
        }
        val suggestedLineStart = resultSummary.indexOf("Giá bán gợi ý")
        if (suggestedLineStart >= 0) {
            val suggestedLineEnd = resultSummary.indexOf('\n', suggestedLineStart).let {
                if (it < 0) resultSummary.length else it
            }
            resultText.text = android.text.SpannableString(resultSummary).apply {
                setSpan(
                    android.text.style.StyleSpan(Typeface.BOLD),
                    suggestedLineStart,
                    suggestedLineEnd,
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    android.text.style.RelativeSizeSpan(1.12f),
                    suggestedLineStart,
                    suggestedLineEnd,
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    android.text.style.ForegroundColorSpan(Color.parseColor("#386B45")),
                    suggestedLineStart,
                    suggestedLineEnd,
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        } else {
            resultText.text = resultSummary
        }

        salesBox.addView(label("${sales.size} giao dịch đã bán", 17f, true, "#1C211D"))

        sales.forEachIndexed { index, s ->
            val itemCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val selectableBackground = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)
                background = ContextCompat.getDrawable(this@MainActivity, selectableBackground.resourceId)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                minimumHeight = dp(48)
                isClickable = s.url.isNotEmpty()
                isFocusable = s.url.isNotEmpty()
                if (s.url.isNotEmpty()) {
                    contentDescription = "Mở giao dịch: ${s.title}, ${Pricing.usd(s.priceUsd)}"
                    setOnClickListener {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.url)))
                    }
                }
            }
            val cleanDate = SmartSearch.cleanDisplayDate(s.date)
            val dateInfo = if (cleanDate.isNotEmpty()) "  •  $cleanDate" else ""
            val priceLine = TextView(this).apply {
                text = "#${index + 1}  ${Pricing.usd(s.priceUsd)} (≈ ${Pricing.vnd(s.priceUsd * rate)})$dateInfo"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#386B45"))
            }
            val titleLine = TextView(this).apply {
                text = s.title
                textSize = 13f
                setTextColor(Color.parseColor("#343B35"))
                setPadding(0, dp(3), 0, 0)
            }
            itemCard.addView(priceLine)
            itemCard.addView(titleLine)

            salesBox.addView(itemCard, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }

        if (fetchRes.suggestions.isNotEmpty()) {
            val headerTxt = if (fetchRes.didYouMean) {
                "Có thể bạn muốn tìm (chạm để xem giá):"
            } else {
                "Gợi ý khác (${fetchRes.suggestions.size})"
            }
            salesBox.addView(label(headerTxt, 14f, true, "#343B35"), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) })

            val relCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            fetchRes.suggestions.forEachIndexed { idx, hit ->
                addSuggestionRow(relCard, hit, rate, idx < fetchRes.suggestions.size - 1)
            }
            salesBox.addView(relCard, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }
    }

    private fun setupSmartSearchUi(root: LinearLayout) {
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipDefs = listOf(
            "" to "Tất cả",
            "base" to "Base",
            "parallel" to "Parallel",
            "numbered" to "Number",
            "auto" to "Auto",
            "patch" to "Patch"
        )
        filterChipViews.clear()
        chipDefs.forEach { (code, title) ->
            val tv = TextView(this).apply {
                text = title
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(11), dp(4), dp(11), dp(4))
                minHeight = dp(44)
                gravity = Gravity.CENTER
                setOnClickListener {
                    if (code.isEmpty()) {
                        activeTypeFilters.clear()
                    } else if (code == "base") {
                        // Base la the co ban khong mau/khong so/khong ky -> bat rieng
                        if ("base" in activeTypeFilters) activeTypeFilters.clear()
                        else {
                            activeTypeFilters.clear()
                            activeTypeFilters.add("base")
                        }
                    } else {
                        activeTypeFilters.remove("base")
                        if (code == "numbered") activeTypeFilters.remove("parallel")
                        if (code == "parallel") activeTypeFilters.remove("numbered")
                        if (code in activeTypeFilters) activeTypeFilters.remove(code)
                        else activeTypeFilters.add(code)
                    }
                    activeTypeFilter = activeTypeFilters.joinToString(",")
                    updateChipStyles()
                    val q = queryInput.text.toString().trim()
                    if (q.length >= 2 || activeTypeFilter.isNotEmpty()) {
                        triggerSuggest(q, immediate = true)
                    } else {
                        smartSuggestBox.visibility = View.GONE
                    }
                }
            }
            filterChipViews[code] = tv
            chipRow.addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) })
        }
        updateChipStyles()

        smartSuggestBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", "#D5D9D3", 8)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            visibility = View.GONE
        }

        val qParent = queryInput.parent as? LinearLayout
        val qGrand = qParent?.parent as? LinearLayout
        if (qParent != null && qParent.orientation == LinearLayout.HORIZONTAL && qGrand != null) {
            val idx = qGrand.indexOfChild(qParent)
            qGrand.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }, idx + 1, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
            qGrand.addView(smartSuggestBox, idx + 2, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        } else if (qParent != null && qParent.orientation == LinearLayout.VERTICAL) {
            val idx = qParent.indexOfChild(queryInput)
            qParent.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }, idx + 1, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
            qParent.addView(smartSuggestBox, idx + 2, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        } else {
            root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }, 0, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
            root.addView(smartSuggestBox, 1, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }

        queryInput.setSingleLine(true)
        queryInput.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        queryInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                actionId == android.view.inputmethod.EditorInfo.IME_NULL
            ) {
                search()
                true
            } else false
        }

        queryInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (suppressSuggest) return
                val q = s?.toString()?.trim() ?: ""
                if (q.length >= 2 || (q.isEmpty() && activeTypeFilter.isNotEmpty())) {
                    triggerSuggest(q, immediate = false)
                } else {
                    suggestRunnable?.let { uiHandler.removeCallbacks(it) }
                    smartSuggestBox.visibility = View.GONE
                }
            }
        })

        EbayClient.warmupRepoAsync()
    }

    private fun updateChipStyles() {
        filterChipViews.forEach { (code, tv) ->
            val selected = if (code.isEmpty()) activeTypeFilters.isEmpty() else code in activeTypeFilters
            if (selected) {
                tv.background = roundedBg("#386B45", null, 16)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.background = roundedBg("#E8EAE6", null, 16)
                tv.setTextColor(Color.parseColor("#343B35"))
            }
        }
    }

    private fun setQueryQuietly(text: String) {
        suppressSuggest = true
        try {
            queryInput.setText(text)
            queryInput.setSelection(text.length)
        } finally {
            suppressSuggest = false
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(queryInput.windowToken, 0)
    }

    private fun triggerSuggest(q: String, immediate: Boolean) {
        suggestRunnable?.let { uiHandler.removeCallbacks(it) }
        val r = Runnable {
            EbayClient.suggestCards(q, activeTypeFilter, 8) { resp ->
                if (!suppressSuggest) renderSuggestions(resp)
            }
        }
        suggestRunnable = r
        uiHandler.postDelayed(r, if (immediate) 10L else 120L)
    }

    private fun renderSuggestions(resp: SearchResponse) {
        smartSuggestBox.removeAllViews()
        if (queryInput.text.toString().trim().isEmpty() && activeTypeFilter.isEmpty()) {
            smartSuggestBox.visibility = View.GONE
            return
        }
        smartSuggestBox.visibility = View.VISIBLE
        val header = TextView(this).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            if (resp.hits.isEmpty()) {
                text = "Không tìm thấy thẻ phù hợp"
                setTextColor(Color.parseColor("#713B35"))
            } else if (resp.didYouMean) {
                text = "Có thể bạn muốn tìm"
                setTextColor(Color.parseColor("#65522B"))
            } else {
                text = "Gợi ý thẻ"
                setTextColor(Color.parseColor("#5F665F"))
            }
        }
        smartSuggestBox.addView(header)

        val rate = rateInput.text.toString().toDoubleOrNull() ?: 26000.0
        resp.hits.forEachIndexed { idx, hit ->
            addSuggestionRow(smartSuggestBox, hit, rate, idx < resp.hits.size - 1)
        }
    }

    private fun addSuggestionRow(parent: LinearLayout, hit: SearchHit, rate: Double, showDivider: Boolean) {
        val c = hit.card
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val selectableBackground = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, selectableBackground, true)
            background = ContextCompat.getDrawable(this@MainActivity, selectableBackground.resourceId)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = "Tìm ${c.displayTitle}"
            setOnClickListener {
                hideKeyboard()
                smartSuggestBox.visibility = View.GONE
                val typedRun = SmartSearch.extractPrintRunFromText(queryInput.text.toString())
                val cardRun = SmartSearch.extractCardPrintRun(c)
                val nextQuery = if (typedRun != null && typedRun != cardRun) "${c.key} /$typedRun" else c.key
                setQueryQuietly(nextQuery)
                search(fallbackQuery = null, exactKey = c.key)
            }
        }

        val topLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(this).apply {
            text = c.displayTitle
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1C211D"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val typedRunForRow = SmartSearch.extractPrintRunFromText(queryInput.text.toString())
        val cardRunForRow = SmartSearch.extractCardPrintRun(c)
        val rowRarityEst = SmartSearch.estimatePriceForPrintRun(
            basePriceUsd = c.priceUsd,
            targetRun = typedRunForRow,
            soldRun = cardRunForRow,
            index = EbayClient.currentIndex(),
            isSerialCard = SmartSearch.isSerialNumbered(c)
        )
        val displayRowUsd = rowRarityEst?.estimatedUsd ?: c.priceUsd
        val priceView = TextView(this).apply {
            text = if (rowRarityEst != null) {
                val sign = if (rowRarityEst.pctChange >= 0) "+" else ""
                "~${Pricing.usd(rowRarityEst.estimatedUsd)} ($sign${rowRarityEst.pctChange}%)"
            } else {
                Pricing.usd(c.priceUsd)
            }
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(if (rowRarityEst != null) "#B45309" else "#386B45"))
            setPadding(dp(8), 0, 0, 0)
        }
        topLine.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topLine.addView(priceView)

        val subLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }
        val bracketColor = Regex("""\[([^\]]+)\]""").find(c.displayTitle)?.groupValues?.get(1)?.uppercase()
        val runSuffix = when {
            cardRunForRow != null -> " /$cardRunForRow"
            bracketColor != null -> " • $bracketColor"
            else -> ""
        }
        val badgeTxt = when {
            c.effAuto && c.effPatch -> "AUTO + PATCH$runSuffix"
            c.effAuto -> "AUTO$runSuffix"
            c.effPatch -> "PATCH$runSuffix"
            cardRunForRow != null -> "NUMBER /$cardRunForRow"
            SmartSearch.isSerialNumbered(c) && bracketColor != null -> "NUMBER • $bracketColor"
            c.cardType == "numbered" -> "NUMBERED"
            c.cardType == "parallel" || bracketColor != null -> "PARALLEL${if (bracketColor != null) " • $bracketColor" else ""}"
            c.cardType == "insert" -> "INSERT"
            else -> "BASE"
        }
        val badgeView = TextView(this).apply {
            text = badgeTxt
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#5F665F"))
        }
        val srcTag = if (c.hasRealEbay) "eBay" else "TT"
        val metaText = buildString {
            if (rowRarityEst != null) {
                val fromLbl = if (rowRarityEst.baseAssumed) "bản thường" else "/${rowRarityEst.baseRun}"
                append("Gợi ý /${rowRarityEst.targetRun} từ $fromLbl (${Pricing.usd(c.priceUsd)})")
                append(" • ≈ ")
                append(Pricing.vnd(displayRowUsd * rate))
            } else {
                if (c.setName.isNotEmpty()) append(c.setName)
                if (isNotEmpty()) append(" • ")
                append(srcTag)
                append(" • ≈ ")
                append(Pricing.vnd(c.priceUsd * rate))
            }
        }
        val metaView = TextView(this).apply {
            text = metaText
            textSize = 11f
            setTextColor(Color.parseColor("#64748B"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), 0, 0, 0)
        }
        subLine.addView(badgeView)
        subLine.addView(metaView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(topLine)
        row.addView(subLine)
        parent.addView(row)

        if (showDivider) {
            val div = View(this).apply {
                setBackgroundColor(Color.parseColor("#E2E8F0"))
            }
            parent.addView(div, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        }
    }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
