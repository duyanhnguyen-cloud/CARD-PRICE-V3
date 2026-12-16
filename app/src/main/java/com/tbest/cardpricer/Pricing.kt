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
    private val knownSets = listOf(
        "topps", "panini", "prizm", "select", "chronicles", "adrenalyn",
        "match attax", "museum", "chrome", "donruss", "mosaic", "optic",
        "merlin", "finest", "stadium club", "immaculate", "national treasures",
        "obsidian", "spectra", "impeccable", "noir", "megacracks", "score",
        "upper deck", "pokemon", "yugioh", "one piece", "road to world cup",
        "skill star", "man of the match", "hat-trick hero", "100 club"
    )

    private val noiseWords = setOf(
        "official", "licensed", "product", "trading", "card", "cards", "game",
        "the", "and", "for", "with", "from", "all", "rights", "reserved",
        "printed", "italy", "usa", "china", "manufactured", "distributed",
        "uefa", "fifa", "champions", "league", "premier", "laliga", "serie",
        "bundesliga", "att", "def", "mid", "gk", "fw", "st", "cb", "lb", "rb", "cm", "cam", "lw", "rw",
        "power", "control", "speed", "sped", "total", "rating", "rookie", "rc", "limited", "edition",
        "pass", "skil", "skill", "shoot", "tackle", "defence", "attack", "super", "rakuten", "qatar", "fly", "emirates"
    )

    fun fromOcr(rawText: String): String {
        // Sửa lỗi OCR phổ biến trên logo hãng thẻ và chữ dọc
        val text = rawText
            .replace("0ONRUSS", "DONRUSS", ignoreCase = true)
            .replace("O0NRUSS", "DONRUSS", ignoreCase = true)
            .replace("PR1ZM", "PRIZM", ignoreCase = true)
            .replace("SMLLSTAR", "SKILL STAR", ignoreCase = true)
            .replace("SK1LL", "SKILL", ignoreCase = true)
            .replace("ISSW", "MESSI", ignoreCase = true)

        val lower = text.lowercase(Locale.ROOT)
        val resultTokens = LinkedHashSet<String>()

        // Nếu thấy dấu hiệu thẻ Match Attax (có chữ SKILL STAR hoặc chỉ số PASS/SHOOT/TACKLE) thì tự thêm "match attax"
        if (lower.contains("skill star") || (lower.contains("tackle") && lower.contains("shoot"))) {
            resultTokens.add("match attax")
        }

        val yearMatch = Regex("\\b(199\\d|20[0-2]\\d)(?:[-/]\\d{2,4})?\\b").find(text)
        if (yearMatch != null) {
            resultTokens.add(yearMatch.groupValues[1])
        }

        for (set in knownSets) {
            if (lower.contains(set)) {
                resultTokens.add(set)
            }
        }

        val words = LinkedHashSet<String>()
        Regex("[\\p{L}][\\p{L}'.-]{2,}").findAll(text).forEach { m ->
            val w = m.value.trim('.', '-', '\'').lowercase(Locale.ROOT)
            if (w.length >= 3 && w !in noiseWords && knownSets.none { it.contains(w) }) {
                words.add(w)
            }
        }
        words.take(4).forEach { resultTokens.add(it) }

        val numberMatch = Regex("(?:No\\.?|#|№)\\s*([A-Za-z0-9-]{1,8})").find(text)
        if (numberMatch != null) {
            val num = numberMatch.groupValues[1]
            if (num.any { it.isDigit() }) {
                resultTokens.add("#$num")
            }
        }

        return resultTokens.joinToString(" ")
    }
}
