package com.tbest.cardpricer

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

data class Sale(
    val title: String,
    val priceUsd: Double,
    val date: String,
    val url: String
)

data class Stats(
    val total: Int,
    val used: Int,
    val median: Double,
    val mean: Double,
    val low: Double,
    val high: Double
)

object Pricing {

    private fun percentile(sorted: List<Double>, p: Double): Double {
        val idx = (sorted.size - 1) * p
        val lo = floor(idx).toInt()
        val hi = ceil(idx).toInt()
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo)
    }

    fun stats(prices: List<Double>): Stats? {
        if (prices.isEmpty()) return null
        val sorted = prices.sorted()
        var used = sorted
        if (sorted.size >= 5) {
            val q1 = percentile(sorted, 0.25)
            val q3 = percentile(sorted, 0.75)
            val iqr = q3 - q1
            val lowBound = q1 - 1.5 * iqr
            val highBound = q3 + 1.5 * iqr
            val filtered = sorted.filter { it in lowBound..highBound }
            if (filtered.isNotEmpty()) used = filtered
        }
        return Stats(
            total = sorted.size,
            used = used.size,
            median = percentile(used, 0.5),
            mean = used.average(),
            low = used.first(),
            high = used.last()
        )
    }

    fun suggestedVnd(medianUsd: Double, rate: Double, marginPercent: Double): Double =
        medianUsd * rate * (1.0 + marginPercent / 100.0)

    fun vnd(x: Double): String =
        NumberFormat.getInstance(Locale("vi", "VN")).format(Math.round(x)) + "đ"

    fun usd(x: Double): String = String.format(Locale.US, "$%.2f", x)
}

object QueryBuilder {
    private val knownBrands = listOf(
        "donruss", "prizm", "topps", "panini", "select", "chronicles", "adrenalyn",
        "match attax", "museum", "chrome", "mosaic", "optic",
        "merlin", "finest", "stadium club", "immaculate", "national treasures",
        "obsidian", "spectra", "impeccable", "noir", "megacracks", "score",
        "upper deck", "pokemon", "yugioh", "one piece"
    )

    private val subSets = listOf(
        "skill star", "man of the match", "hat-trick hero", "100 club", "road to world cup", "road to qatar"
    )

    private val noiseWords = setOf(
        "official", "licensed", "product", "trading", "card", "cards", "game", "soccer", "football",
        "the", "and", "for", "with", "from", "all", "rights", "reserved", "sale", "ebay", "com",
        "printed", "italy", "usa", "china", "manufactured", "distributed", "stickers", "sticker",
        "uefa", "fifa", "champions", "league", "premier", "laliga", "serie", "world", "cup", "qatar",
        "bundesliga", "att", "def", "mid", "gk", "fw", "st", "cb", "lb", "rb", "cm", "cam", "lw", "rw",
        "power", "control", "speed", "sped", "total", "rating", "rookie", "rc", "limited", "edition",
        "pass", "skil", "skill", "shoot", "tackle", "defence", "attack", "super", "rakuten", "fly", "emirates",
        "argentina", "portugal", "france", "brazil", "spain", "england", "germany", "barcelona", "real", "madrid"
    )

    /**
     * Chuẩn hóa mọi chuỗi đầu vào (từ OCR hoặc từ tiêu đề Lens AI) thành từ khóa tìm giá gọn & chuẩn xác nhất:
     * Ví dụ: "2022-23 donruss fifa #10 lionel messi argentina" -> "donruss lionel messi"
     */
    fun normalizeQuery(rawText: String): String {
        val text = rawText
            .replace("0ONRUSS", "DONRUSS", ignoreCase = true)
            .replace("O0NRUSS", "DONRUSS", ignoreCase = true)
            .replace("PR1ZM", "PRIZM", ignoreCase = true)
            .replace("SMLLSTAR", "SKILL STAR", ignoreCase = true)
            .replace("SK1LL", "SKILL", ignoreCase = true)
            .replace("ISSW", "MESSI", ignoreCase = true)

        val lower = text.lowercase(Locale.ROOT)
        val tokens = LinkedHashSet<String>()

        // 1. Nhận diện hãng/dòng thẻ chính
        if (lower.contains("skill star") || (lower.contains("tackle") && lower.contains("shoot"))) {
            tokens.add("match attax")
            tokens.add("skill star")
        } else {
            for (brand in knownBrands) {
                if (lower.contains(brand)) {
                    tokens.add(brand)
                    break
                }
            }
            for (sub in subSets) {
                if (lower.contains(sub)) {
                    tokens.add(sub)
                    break
                }
            }
        }

        // 2. Chỉ giữ lại tên riêng/cầu thủ bằng chữ cái Latinh (loại bỏ tiếng Nga, số năm, mã # gây nhiễu)
        val personWords = LinkedHashSet<String>()
        Regex("""\b[a-zA-Z]{3,}\b""").findAll(lower).forEach { m ->
            val w = m.value
            if (w !in noiseWords && knownBrands.none { it.contains(w) } && subSets.none { it.contains(w) }) {
                personWords.add(w)
            }
        }
        // Lấy tối đa 2 từ tên cầu thủ (vd: "lionel", "messi")
        personWords.take(2).forEach { tokens.add(it) }

        return tokens.joinToString(" ").trim()
    }

    fun fromOcr(rawText: String): String = normalizeQuery(rawText)
}
