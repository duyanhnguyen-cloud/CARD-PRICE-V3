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
        "match attax", "stadium club", "national treasures", "upper deck", "one piece",
        "donruss", "prizm", "topps", "panini", "select", "chronicles", "adrenalyn",
        "museum", "chrome", "mosaic", "optic", "merlin", "finest", "immaculate",
        "obsidian", "spectra", "impeccable", "noir", "megacracks", "score",
        "pokemon", "yugioh"
    )

    private val subSets = listOf(
        "skill star", "man of the match", "hat-trick hero", "100 club",
        "road to world cup", "road to qatar", "black edge", "cup champion",
        "club champion", "stealth strike", "vintage vibes", "limited edition",
        "award winner", "lethal combo", "hall of fame", "gladiators", "worldies",
        "platinum pull", "infinity"
    )

    private val brandWords = knownBrands.flatMap { it.split(" ", "-") }.toSet()
    private val subSetWords = subSets.flatMap { it.split(" ", "-") }.toSet()

    private val shortNameParticles = setOf(
        "de", "di", "da", "el", "la", "al", "jr", "sr", "ii", "iv",
        "ha", "jo", "yu", "li", "wu", "he", "xu"
    )

    private val noiseWords = setOf(
        "official", "licensed", "product", "trading", "card", "cards", "game", "soccer", "football",
        "the", "and", "for", "with", "from", "all", "rights", "reserved", "sale", "ebay", "com",
        "printed", "italy", "usa", "china", "manufactured", "distributed", "stickers", "sticker",
        "prices", "price", "checklist", "series", "club", "competitions", "competition", "base",
        "uefa", "fifa", "champions", "league", "premier", "laliga", "serie", "world", "cup", "qatar",
        "bundesliga", "att", "def", "mid", "gk", "fw", "st", "cb", "lb", "rb", "cm", "cam", "lw", "rw",
        "power", "control", "speed", "sped", "total", "rating", "rookie", "rc", "limited", "edition",
        "pass", "skil", "skill", "star", "shoot", "tackle", "defence", "attack", "super",
        "rakuten", "fly", "emirates", "better", "standard", "chartered", "spotify", "etihad",
        "argentina", "portugal", "france", "brazil", "spain", "england", "germany", "barcelona", "real", "madrid"
    )

    fun cleanRaw(rawText: String): String {
        return rawText.lowercase(Locale.ROOT)
            .replace(Regex("""\b(20\d{2})\s*[-/]\s*\d{2}\b"""), "$1")
            .replace(Regex("""[^a-z0-9#\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    /**
     * Chuẩn hóa chuỗi OCR hoặc tiêu đề Lens AI thành từ khóa tìm giá gọn & chuẩn xác:
     * Ví dụ: "2025 topps match attax uefa virgil van dijk" -> "match attax virgil van dijk"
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

        // 1. Nhận diện hãng/dòng thẻ chính (ưu tiên cụm nhiều từ như "match attax" trước "topps")
        if (lower.contains("skill star") || (lower.contains("tackle") && lower.contains("shoot"))) {
            tokens.add("match attax")
            tokens.add("skill star")
        } else {
            for (brand in knownBrands) {
                if (Regex("""\b${Regex.escape(brand)}\b""").containsMatchIn(lower)) {
                    tokens.add(brand)
                    break
                }
            }
            for (sub in subSets) {
                if (Regex("""\b${Regex.escape(sub)}\b""").containsMatchIn(lower)) {
                    tokens.add(sub)
                    break
                }
            }
        }

        // 2. Giữ tên riêng/cầu thủ Latinh (tối đa 3 từ để không cắt mất họ kép như "virgil van dijk")
        val hitCleaned = lower.replace(
            Regex("""\b(?:jersey\s+(?:numbers?|match)|signature\s+style|(?:facsimile|printed|replica)\s+(?:autos?|autographs?|signatures?)|unsigned|no\s+(?:autos?|autographs?))\b"""),
            " "
        )
        val autoHit = Regex("""\b(?:autos?|autographs?|autographed|signed|signatures?|signings?|penmanship|ink|scripts?|masterstrokes?|lightning\s+strike|select\s+pairings?|pitchside|international\s+ink|global\s+graphs?|rpa(?!\s*[-]?\s*\d))\b""").find(hitCleaned)?.value
        val patchHit = Regex("""\b(?:patch(?:es)?|relics?|jerseys?|memorabilia|mem|swatch(?:es)?|materials?|kit\s+kings?|galaxy\s+gear|cutting\s+edge|silhouettes?|game[- ]?used|match[- ]?worn|player[- ]?worn|rpa(?!\s*[-]?\s*\d))\b""").find(hitCleaned)?.value
        val hitParts = LinkedHashSet<String>()
        if (autoHit != null) hitParts.addAll(autoHit.split(Regex("""[\s-]+""")).filter { it.isNotEmpty() })
        if (patchHit != null) hitParts.addAll(patchHit.split(Regex("""[\s-]+""")).filter { it.isNotEmpty() })

        val personWords = LinkedHashSet<String>()
        Regex("""\b[a-zA-Z]{2,}\b""").findAll(lower).forEach { m ->
            val w = m.value
            val isValidLen = w.length >= 3 || w in shortNameParticles
            if (isValidLen && w !in noiseWords && w !in brandWords && w !in subSetWords && w !in hitParts) {
                personWords.add(w)
            }
        }
        personWords.take(3).forEach { tokens.add(it) }
        hitParts.forEach { tokens.add(it) }

        return tokens.joinToString(" ").trim()
    }

    fun fromOcr(rawText: String): String = normalizeQuery(rawText)
}
