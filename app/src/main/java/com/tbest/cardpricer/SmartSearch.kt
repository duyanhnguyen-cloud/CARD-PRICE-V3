package com.tbest.cardpricer

import org.json.JSONObject
import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class IndexedCard(
    val key: String,
    val foldedKey: String,
    val displayTitle: String,
    val setName: String,
    val cardType: String,
    val effAuto: Boolean,
    val effPatch: Boolean,
    val effBase: Boolean,
    val hasRealEbay: Boolean,
    val year: Int,
    val priceUsd: Double,
    val soldCount: Int,
    val tokenSet: Set<String>,
    val keyTokenSet: Set<String>,
    val cardNums: Set<String>,
    val sales: List<Sale>,
    val popularity: Float
)

data class SearchHit(
    val card: IndexedCard,
    val score: Float,
    val matchedAllCore: Boolean,
    val exactMatch: Boolean,
    val relaxed: Boolean
)

data class SearchResponse(
    val query: String,
    val hits: List<SearchHit>,
    val totalMatched: Int,
    val didYouMean: Boolean,
    val elapsedMs: Long
)

data class RarityEstimate(
    val targetRun: Int,
    val baseRun: Int,
    val baseAssumed: Boolean,
    val multiplier: Double,
    val pctChange: Int,
    val estimatedUsd: Double,
    val empiricalSamples: Int
)

class RepoIndex(
    val updatedAt: String,
    val cards: List<IndexedCard>,
    val byKey: Map<String, IndexedCard>,
    val tokenToDocs: Map<String, IntArray>,
    val vocab: Array<String>,
    val vocabByLen: Map<Int, Array<String>>,
    val rarityExponent: Double = 0.42,
    val rarityPairSamples: Int = 0
) {
    private val fuzzyCache: MutableMap<String, List<Pair<String, Float>>> =
        Collections.synchronizedMap(LinkedHashMap<String, List<Pair<String, Float>>>())

    fun getFuzzyCached(term: String, compute: () -> List<Pair<String, Float>>): List<Pair<String, Float>> {
        synchronized(fuzzyCache) {
            fuzzyCache[term]?.let { return it }
        }
        val res = compute()
        synchronized(fuzzyCache) {
            if (fuzzyCache.size > 400) {
                val iter = fuzzyCache.entries.iterator()
                repeat(100) {
                    if (iter.hasNext()) {
                        iter.next()
                        iter.remove()
                    }
                }
            }
            fuzzyCache[term] = res
        }
        return res
    }
}

object SmartSearch {

    private val DIACRITICS_RE = Regex("""\p{InCombiningDiacriticalMarks}+""")
    private val SEASON_RE = Regex("""\b(20\d{2})\s*[-/]\s*\d{2}\b""")
    private val YEAR_RE = Regex("""\b(20\d{2})\b""")
    private val WORD_RE = Regex("""[a-z0-9]+""")
    private val CARD_NUM_RE = Regex("""#\s*([a-z0-9][a-z0-9-]*)""")
    private val PAREN_SET_RE = Regex("""^(.*?)\s*\(([^)]+)\)\s*$""")
    private val WS_RE = Regex("""\s+""")

    private val NON_HIT_RE = Regex(
        """(?:\[\s*(?:white|red|blue|black|yellow|green|navy|sky|pink|orange|purple|gold|silver|striped|alternate|home|away|third|keeper|goalkeeper|retro|classic|throwback)\s+jerseys?\s*\]|\bjersey\s+(?:numbers?|match)\b|\b(?:signature\s+style|(?:facsimile|printed|replica|laser|stamped)\s+(?:autos?|autographs?|signatures?)|unsigned|no\s+(?:autos?|autographs?)|non[- ]?auto)\b)"""
    )
    private val AUTO_RE = Regex(
        """\b(?:autos?|autographs?|autographed|signed|signatures?|signings?|penmanship|ink|scripts?|masterstrokes?|endorsements?|scribbles?|autographics?|monikers?|chirography|marks\s+of\s+(?:excellence|greatness|distinction|honor|fame)|modern\s+marks|timeless\s+marks|lightning\s+strike|canvas\s+creations?|select\s+pairings?|pitchside|(?:global|international|club|flashback|star|rookie|dual|triple|hoodie)\s+graphs?|rpa(?!\s*[-]?\s*\d))\b"""
    )
    private val PATCH_RE = Regex(
        """\b(?:patch(?:es)?|relics?|jerseys?|memorabilia|mem|swatch(?:es)?|materials?|kit\s+kings?|galaxy\s+gear|cutting\s+edge|(?:laundry|treasured)\s+tags?|brand\s+logos?|silhouettes?|double\s+team|sparks\s+memorabilia|game[- ]?used|match[- ]?worn|player[- ]?worn|rpa(?!\s*[-]?\s*\d))\b"""
    )
    private val WORN_PHRASE_RE = Regex("""\b(?:game|match|player)[- ]?(?:used|worn)\b""")

    private val VN_AUTO_RE = Regex("""\b(?:chu\s*ky|ky\s*tay|co\s*chu\s*ky|the\s*ky)\b""")
    private val VN_PATCH_RE = Regex("""\b(?:manh\s*ao|cat\s*ao|vai\s*ao|ao\s*dau|the\s*ao)\b""")
    private val VN_BASE_RE = Regex("""\b(?:ban\s*thuong|the\s*thuong|co\s*ban)\b""")
    private val NUMBER_WORD_RE = Regex("""\b(?:numbered|number|numbers|serial|num)\b""")
    private val VN_NUMBER_RE = Regex("""\b(?:the\s*so|danh\s*so|ban\s*so)\b""")
    private val PARALLEL_WORD_RE = Regex("""\b(?:parallel|parallels|the\s*mau|ban\s*mau)\b""")
    private val VN_PREM_RE = Regex("""\bngoai\s*hang(?:\s*anh)?\b""")
    private val VN_WC_RE = Regex("""\bwc\b""")

    private val MARKET_LABEL = "Gi\u00e1 th\u1ecb tr\u01b0\u1eddng"

    private val NOISE_WORDS = hashSetOf(
        "prices", "price", "for", "of", "the", "and", "with", "from", "checklist",
        "soccer", "football", "card", "cards", "trading", "game", "edition", "series", "base"
    )

    private val HIT_SYN_TOKENS = hashSetOf(
        "auto", "autos", "autograph", "autographs", "autographed", "signed",
        "signature", "signatures", "patch", "patches", "relic", "relics",
        "jersey", "jerseys", "memorabilia", "mem", "swatch", "swatches", "material", "materials",
        "number", "numbers", "numbered", "serial", "num", "parallel", "parallels"
    )

    private val ALIASES: Map<String, List<String>> = mapOf(
        "sel" to listOf("select"),
        "nt" to listOf("national", "treasures"),
        "immac" to listOf("immaculate"),
        "impec" to listOf("impeccable"),
        "obs" to listOf("obsidian"),
        "mos" to listOf("mosaic"),
        "don" to listOf("donruss"),
        "opt" to listOf("optic"),
        "chron" to listOf("chronicles"),
        "mus" to listOf("museum"),
        "inc" to listOf("inception"),
        "fin" to listOf("finest"),
        "dyn" to listOf("dynasty"),
        "rev" to listOf("reverence", "revolution"),
        "bow" to listOf("bowman"),
        "simp" to listOf("simplicidad"),
        "mem" to listOf("memorabilia"),
        "sig" to listOf("signature", "signatures"),
        "sigs" to listOf("signatures", "signature"),
        "ma" to listOf("attax"),
        "scc" to listOf("stadium"),
        "epl" to listOf("premier"),
        "pl" to listOf("premier"),
        "prem" to listOf("premier"),
        "ucl" to listOf("uefa", "champions"),
        "ucc" to listOf("uefa"),
        "c1" to listOf("uefa", "champions"),
        "uwcl" to listOf("women", "champions"),
        "cwc" to listOf("world", "cup"),
        "rtwc" to listOf("road", "fifa"),
        "rtf" to listOf("road", "fifa"),
        "laliga" to listOf("la", "liga"),
        "seriea" to listOf("serie"),
        "ligue1" to listOf("ligue"),
        "buli" to listOf("bundesliga"),
        "bundes" to listOf("bundesliga"),
        "copa" to listOf("copa", "america"),
        "cr7" to listOf("ronaldo"),
        "r9" to listOf("ronaldo"),
        "lm10" to listOf("messi"),
        "njr" to listOf("neymar"),
        "vini" to listOf("vinicius"),
        "kdb" to listOf("bruyne"),
        "vvd" to listOf("virgil", "dijk"),
        "taa" to listOf("alexander", "arnold"),
        "lewa" to listOf("lewandowski"),
        "zizou" to listOf("zidane"),
        "dinho" to listOf("ronaldinho"),
        "ibra" to listOf("ibrahimovic"),
        "becks" to listOf("beckham"),
        "kun" to listOf("aguero"),
        "sonny" to listOf("son"),
        "szobo" to listOf("szoboszlai"),
        "barca" to listOf("barcelona"),
        "lfc" to listOf("liverpool"),
        "bvb" to listOf("dortmund"),
        "psg" to listOf("paris"),
        "mufc" to listOf("manchester"),
        "manutd" to listOf("manchester"),
        "mancity" to listOf("manchester"),
        "realmadrid" to listOf("madrid"),
        "cfc" to listOf("chelsea"),
        "afc" to listOf("arsenal"),
        "spurs" to listOf("tottenham"),
        "utd" to listOf("united")
    )

    fun foldText(input: String): String {
        if (input.isEmpty()) return ""
        val pre = input
            .replace('\u0111', 'd')
            .replace('\u0110', 'D')
            .replace("0ONRUSS", "DONRUSS", ignoreCase = true)
            .replace("O0NRUSS", "DONRUSS", ignoreCase = true)
            .replace("PR1ZM", "PRIZM", ignoreCase = true)
            .replace("SMLLSTAR", "SKILL STAR", ignoreCase = true)
            .replace("SK1LL", "SKILL", ignoreCase = true)
            .replace("ISSW", "MESSI", ignoreCase = true)
            .replace("'", "")
            .replace("\u2019", "")
            .lowercase(Locale.ROOT)
        val norm = Normalizer.normalize(pre, Normalizer.Form.NFD)
        return DIACRITICS_RE.replace(norm, "")
            .replace(SEASON_RE, "$1")
            .replace(WS_RE, " ")
            .trim()
    }

    fun cleanDisplaySetName(raw: String): String {
        var s = raw.replace(WS_RE, " ").trim()
        s = Regex("""(?i)^(?:most\s+expensive\s+|prices\s+for\s+|checklist(?:\s*:\s*|\s+for\s+))\s*""").replace(s, "").trim()
        s = Regex("""(?i)\s+(?:soccer\s+cards|soccer|card\s+prices|price\s+guide|checklist)$""").replace(s, "").trim()
        s = Regex("""(?i)\s+soccer$""").replace(s, "").trim()
        return s.replace(WS_RE, " ").trim()
    }

    fun isMarketDate(date: String): Boolean {
        if (date.isEmpty()) return false
        val low = date.lowercase(Locale.ROOT)
        val folded = foldText(date)
        return folded.contains("gia thi truong") ||
            low.contains("market price") ||
            low.contains("gi\u00e3\u00a1") ||
            low.contains("th\u00e1\u00bb") ||
            low.contains("tr\u00e6\u00b0")
    }

    fun cleanDisplayDate(date: String): String {
        if (date.isEmpty()) return ""
        val low = date.lowercase(Locale.ROOT)
        if (low.contains("gi\u00e3\u00a1") || low.contains("th\u00e1\u00bb") || low.contains("tr\u00e6\u00b0")) {
            val idx = date.indexOf('(')
            return if (idx >= 0) "$MARKET_LABEL ${date.substring(idx).trim()}" else MARKET_LABEL
        }
        return date
    }

    private fun extractCardNums(folded: String): Set<String> {
        val out = LinkedHashSet<String>()
        CARD_NUM_RE.findAll(folded).forEach { m ->
            val raw = m.groupValues[1].trim('-')
            if (raw.isNotEmpty()) {
                out.add(raw)
                val compact = raw.replace("-", "")
                if (compact.length >= 2) out.add(compact)
            }
        }
        return out
    }

    private fun tokenize(folded: String): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        WORD_RE.findAll(folded).forEach { m ->
            val t = m.value
            val isNum = t.all { it.isDigit() }
            if ((t.length >= 2 || isNum) && t !in NOISE_WORDS) {
                out.add(t)
            }
        }
        return out
    }

    fun buildIndex(jsonStr: String): RepoIndex {
        val root = JSONObject(jsonStr)
        val updatedAt = root.optString("updated_at", "")
        val dataObj = root.optJSONObject("data")
            ?: return RepoIndex(updatedAt, emptyList(), emptyMap(), emptyMap(), emptyArray(), emptyMap())

        val cards = ArrayList<IndexedCard>(min(dataObj.length(), 60_000))
        val byKey = HashMap<String, IndexedCard>(dataObj.length() * 4 / 3 + 16)
        val postings = HashMap<String, ArrayList<Int>>()

        val keys = dataObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val cardObj = dataObj.optJSONObject(k) ?: continue
            val soldArr = cardObj.optJSONArray("last_sold") ?: continue
            if (soldArr.length() == 0) continue

            val sales = ArrayList<Sale>(soldArr.length())
            for (i in 0 until soldArr.length()) {
                val item = soldArr.optJSONObject(i) ?: continue
                val title = item.optString("title", "")
                val price = item.optDouble("price_usd", 0.0)
                val date = cleanDisplayDate(item.optString("sold_date", ""))
                val url = item.optString("url", "")
                if (title.isNotEmpty() && price > 0.0) {
                    sales.add(Sale(title, price, date, url))
                }
            }
            if (sales.isEmpty()) continue

            val firstTitle = sales[0].title
            val pm = PAREN_SET_RE.matchEntire(firstTitle.trim())
            val displayTitle = pm?.groupValues?.get(1)?.trim().orEmpty().ifBlank { firstTitle }
            val setName = cleanDisplaySetName(pm?.groupValues?.get(2)?.trim().orEmpty())

            val foldedKey = foldText(k)
            val keyTokens = tokenize(foldedKey)
            val allTokens = LinkedHashSet<String>(keyTokens)

            val sampleTitles = if (sales.size == 1) firstTitle else {
                sales.take(3).joinToString(" ") { it.title }
            }
            val foldedSample = foldText(sampleTitles)
            allTokens.addAll(tokenize(foldedSample))

            val cardNums = LinkedHashSet<String>()
            cardNums.addAll(extractCardNums(foldedKey))
            cardNums.addAll(extractCardNums(foldedSample))
            for (cn in cardNums) {
                if (cn.length >= 2) allTokens.add(cn)
            }

            val hitText = "$foldedKey $foldedSample".replace(NON_HIT_RE, " ")
            val textAuto = AUTO_RE.containsMatchIn(hitText)
            val textPatch = PATCH_RE.containsMatchIn(hitText)
            val cType = cardObj.optString("card_type", "").lowercase(Locale.ROOT)
            val isBaseFlag = cardObj.optBoolean("is_base", false)

            val effAuto = when (cType) {
                "auto" -> true
                "patch" -> false
                "auto_relic" -> if (textAuto || textPatch) textAuto else true
                else -> textAuto
            }
            val effPatch = when (cType) {
                "patch" -> true
                "auto" -> false
                "auto_relic" -> if (textAuto || textPatch) textPatch else true
                else -> textPatch
            }
            val effBase = (cType == "base" || isBaseFlag) && !effAuto && !effPatch

            val hasRealEbay = sales.any { !isMarketDate(it.date) }
            val years = YEAR_RE.findAll(foldedKey).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
            val year = years.maxOrNull() ?: YEAR_RE.find(foldText(setName))?.groupValues?.get(1)?.toIntOrNull() ?: 0

            val priceUsd = if (sales.size == 1) {
                sales[0].priceUsd
            } else {
                val sorted = sales.map { it.priceUsd }.sorted()
                sorted[sorted.size / 2]
            }
            val pop = min(sales.size, 10) * 0.3f + (if (hasRealEbay) 1.5f else 0f)

            val docId = cards.size
            val card = IndexedCard(
                key = k,
                foldedKey = foldedKey,
                displayTitle = displayTitle,
                setName = setName,
                cardType = cType.ifBlank {
                    when {
                        effAuto && effPatch -> "auto_relic"
                        effAuto -> "auto"
                        effPatch -> "patch"
                        effBase -> "base"
                        else -> "base"
                    }
                },
                effAuto = effAuto,
                effPatch = effPatch,
                effBase = effBase,
                hasRealEbay = hasRealEbay,
                year = year,
                priceUsd = priceUsd,
                soldCount = sales.size,
                tokenSet = allTokens,
                keyTokenSet = keyTokens,
                cardNums = cardNums,
                sales = sales,
                popularity = pop
            )
            cards.add(card)
            byKey[k] = card
            for (tok in allTokens) {
                var list = postings[tok]
                if (list == null) {
                    list = ArrayList(4)
                    postings[tok] = list
                }
                list.add(docId)
            }
        }

        val tokenToDocs = HashMap<String, IntArray>(postings.size * 4 / 3 + 16)
        val vocabList = ArrayList<String>(postings.size)
        val lenGroups = HashMap<Int, ArrayList<String>>()
        for ((tok, list) in postings) {
            tokenToDocs[tok] = list.toIntArray()
            vocabList.add(tok)
            if (tok.length >= 3 && !tok.all { it.isDigit() }) {
                var g = lenGroups[tok.length]
                if (g == null) {
                    g = ArrayList()
                    lenGroups[tok.length] = g
                }
                g.add(tok)
            }
        }
        vocabList.sort()
        val vocab = vocabList.toTypedArray()
        val vocabByLen = HashMap<Int, Array<String>>(lenGroups.size)
        for ((len, list) in lenGroups) {
            vocabByLen[len] = list.toTypedArray()
        }
        val (empExp, empCnt) = calibrateRarityExponent(cards)
        return RepoIndex(updatedAt, cards, byKey, tokenToDocs, vocab, vocabByLen, empExp, empCnt)
    }

    private fun damerauDist(a: String, b: String, maxDist: Int): Int {
        val la = a.length
        val lb = b.length
        if (abs(la - lb) > maxDist) return maxDist + 1
        if (a == b) return 0
        if (la == 0) return lb
        if (lb == 0) return la

        var prevPrev = IntArray(lb + 1)
        var prev = IntArray(lb + 1) { it }
        var curr = IntArray(lb + 1)
        var prevRowMin = 0

        for (i in 1..la) {
            curr[0] = i
            var rowMin = i
            val ca = a[i - 1]
            for (j in 1..lb) {
                val cb = b[j - 1]
                val cost = if (ca == cb) 0 else 1
                var v = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                    v = min(v, prevPrev[j - 2] + cost)
                }
                curr[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDist && prevRowMin > maxDist) return maxDist + 1
            prevRowMin = rowMin
            val tmp = prevPrev
            prevPrev = prev
            prev = curr
            curr = tmp
        }
        return prev[lb]
    }

    private fun findPrefixWords(vocab: Array<String>, prefix: String, cap: Int = 80): List<String> {
        var lo = 0
        var hi = vocab.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (vocab[mid] < prefix) lo = mid + 1 else hi = mid
        }
        val candidates = ArrayList<String>()
        var idx = lo
        while (idx < vocab.size && candidates.size < 250) {
            val w = vocab[idx]
            if (!w.startsWith(prefix)) break
            if (w != prefix && w.length <= prefix.length + 14) {
                candidates.add(w)
            }
            idx++
        }
        if (candidates.size <= cap) return candidates
        candidates.sortBy { it.length }
        return candidates.subList(0, cap)
    }

    private fun findFuzzyWords(index: RepoIndex, term: String): List<Pair<String, Float>> {
        val len = term.length
        if (len < 4 || term.all { it.isDigit() }) return emptyList()
        val maxDist = if (len <= 5) 1 else 2
        return index.getFuzzyCached(term) {
            val hits = ArrayList<Pair<String, Int>>()
            for (l in (len - maxDist)..(len + maxDist)) {
                val bucket = index.vocabByLen[l] ?: continue
                for (w in bucket) {
                    if (w == term) continue
                    val d = damerauDist(term, w, maxDist)
                    if (d in 1..maxDist) {
                        hits.add(w to d)
                    }
                }
            }
            hits.sortWith(compareBy<Pair<String, Int>> { it.second }.thenBy { abs(it.first.length - len) })
            hits.take(25).map { (w, d) ->
                val weight = if (d == 1) 0.68f else 0.50f
                w to weight
            }
        }
    }

    fun parseFilterSet(typeFilter: String): Set<String> {
        if (typeFilter.isBlank()) return emptySet()
        return typeFilter.lowercase(Locale.ROOT)
            .split(',', '+', '|', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private val ANY_BRACKET_RE = Regex("""\[[^\]]+\]""")

    // Nhom mau / hieu ung thuong la the danh so (Numbered Proxy) tren Panini & Topps
    private val NUMBERED_PROXY_BRACKET_RE = Regex(
        """\[[^\]]*(?:gold|black|orange|red|purple|green|blue|aqua|choice|lava|geometric|mojo|superfractor|foilfractor|nebula|platinum|camo|tie[- ]?dye|dragon|tiger|elephant|peacock|zebra|snakeskin|cracked ice|atomic|shimmer|pulsar|scope|disco|velocity|white sparkle|printing plate|1/1|one of one)[^\]]*\]""",
        RegexOption.IGNORE_CASE
    )

    // Nhom parallel pho thong thuong KHONG danh so (Silver, Pink, Base Refractor, Hyper...)
    private val UNNUMBERED_PARALLEL_ONLY_RE = Regex(
        """\[(?:silver|silver\s+prizm|refractor|prizm|pink|pink\s+(?:ice|prizm|laser|wave)|yellow|laser|holo|astro|hyper|press\s+proof|rated\s+rookie|raywave|sapphire|sepia|x-?fractor|negative|wave)\]""",
        RegexOption.IGNORE_CASE
    )

    fun hasParallelBracket(card: IndexedCard): Boolean {
        return ANY_BRACKET_RE.containsMatchIn(card.key) || card.cardType == "parallel"
    }

    fun numberTierForRun(card: IndexedCard, targetRun: Int?): Int {
        // 2 = Exact print run (/25, 1/1...), 1 = Proxy mau hiem tuong ung, 0 = Khong khop
        val cRun = extractCardPrintRun(card)
        if (targetRun == null) {
            if (cRun != null || card.cardType == "numbered") return 2
            if (UNNUMBERED_PARALLEL_ONLY_RE.containsMatchIn(card.key)) return 0
            return if (isSerialNumbered(card)) 1 else 0
        }
        if (cRun == targetRun) return 2
        if (cRun != null && cRun != targetRun) return 0
        val k = card.key
        val proxyRe = when (targetRun) {
            1 -> Regex("""\[[^\]]*(?:superfractor|foilfractor|nebula|platinum|one of one|1/1|white sparkle|printing plate)[^\]]*\]""", RegexOption.IGNORE_CASE)
            5 -> Regex("""\[[^\]]*(?:red|black)(?:\s+(?:refractor|sapphire|wave|lava|geometric|shimmer|prizm))?\]""", RegexOption.IGNORE_CASE)
            10 -> Regex("""\[(?:black|black\s+(?:refractor|sapphire|lava|geometric|wave|gold)|gold\s+(?:power|vinyl)|red\s+sapphire)\]""", RegexOption.IGNORE_CASE)
            25 -> Regex("""\[(?:gold|preferred gold|choice gold|gold\s+(?:refractor|lava|geometric|wave|shimmer|sapphire|inferno)|orange(?:\s+(?:refractor|sapphire|wave|lava|shimmer))?|mojo|camo|tie[- ]?dye|purple\s+sapphire)\]""", RegexOption.IGNORE_CASE)
            49, 50 -> Regex("""\[[^\]]*(?:gold|mother of pearl|aqua\s+sapphire|blue\s+shimmer)[^\]]*\]""", RegexOption.IGNORE_CASE)
            75, 99 -> Regex("""\[[^\]]*(?:green|purple|blue\s+sapphire|vintage stock)[^\]]*\]""", RegexOption.IGNORE_CASE)
            else -> NUMBERED_PROXY_BRACKET_RE
        }
        return if (proxyRe.containsMatchIn(k)) 1 else 0
    }

    fun matchesCombo(
        card: IndexedCard,
        wantAuto: Boolean,
        wantPatch: Boolean,
        wantNumber: Boolean,
        wantParallel: Boolean,
        wantBase: Boolean,
        targetRun: Int? = null
    ): Boolean {
        if (wantBase) {
            return card.effBase && !card.effAuto && !card.effPatch && !hasParallelBracket(card) && extractCardPrintRun(card) == null
        }
        if (wantAuto && !card.effAuto) return false
        if (wantPatch && !card.effPatch) return false

        // Quy tac vang: Neu nguoi dung chon Number hoac Parallel MA KHONG chon Auto/Patch
        // -> Chi hien the Number/Parallel thuan, loai bo Auto va Patch de khong bi nhieu!
        if ((wantNumber || wantParallel) && !wantAuto && !wantPatch) {
            if (card.effAuto || card.effPatch) return false
        }
        // Neu nguoi dung chi chon Auto (khong chon Patch) thi van cho phep Auto+Patch o duoi,
        // nhung neu chon Number thi bat buoc phai co yeu to Number
        if (wantNumber) {
            if (card.effBase && !hasParallelBracket(card) && extractCardPrintRun(card) == null) return false
            if (!isSerialNumbered(card)) return false
            if (targetRun != null && numberTierForRun(card, targetRun) == 0) return false
        }
        if (wantParallel && !wantNumber) {
            if (!hasParallelBracket(card)) return false
            // Khi chi bam Parallel (khong bam Number), uu tien the mau khong so in ro
            if (extractCardPrintRun(card) != null || card.cardType == "numbered") return false
        }
        return true
    }

    private fun matchesChip(card: IndexedCard, typeFilter: String): Boolean {
        val fs = parseFilterSet(typeFilter)
        if (fs.isEmpty()) return true
        return matchesCombo(
            card = card,
            wantAuto = "auto" in fs,
            wantPatch = "patch" in fs,
            wantNumber = "numbered" in fs,
            wantParallel = "parallel" in fs,
            wantBase = "base" in fs,
            targetRun = null
        )
    }

    private val PRINT_RUN_SLASH_RE = Regex(
        """(?<!\d)(?:#?\d{0,3}\s*/\s*|#\s*/\s*|/\s*)(1|2|3|4|5|6|7|8|9|10|11|12|15|16|17|18|20|22|23|24|25|27|29|30|32|35|36|39|40|45|49|50|55|60|65|70|75|79|80|85|88|90|99|100|125|149|150|175|199|225|249|250|275|299|349|350|399|499|599|799|999)\b""",
        RegexOption.IGNORE_CASE
    )
    private val ONE_OF_ONE_RE = Regex("""\b(?:1\s*/\s*1|1\s+of\s+1|one\s+of\s+one)\b""", RegexOption.IGNORE_CASE)

    fun extractPrintRunFromText(raw: String): Int? {
        if (raw.isBlank()) return null
        val cleaned = raw
            .replace(Regex("https?://[^\\s,)]+"), " ")
            .replace(Regex("\\b(?:19|20)\\d{2}\\s*/\\s*\\d{2,4}\\b"), " ")
            .replace(Regex("\\b\\d{1,2}/\\d{1,2}/\\d{2,4}\\b"), " ")
        if (ONE_OF_ONE_RE.containsMatchIn(cleaned)) return 1
        val runs = ArrayList<Int>()
        PRINT_RUN_SLASH_RE.findAll(cleaned).forEach { m ->
            val v = m.groupValues[1].toIntOrNull()
            if (v != null && v in 1..999) runs.add(v)
        }
        return runs.minOrNull()
    }

    fun extractCardPrintRun(card: IndexedCard): Int? {
        extractPrintRunFromText(card.displayTitle)?.let { return it }
        extractPrintRunFromText(card.key)?.let { return it }
        val saleRuns = card.sales.take(5).mapNotNull { extractPrintRunFromText(it.title) }
        if (saleRuns.isNotEmpty()) {
            return saleRuns.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        }
        return null
    }

    fun extractSalePrintRun(sale: Sale, fallbackCard: IndexedCard? = null): Int? {
        return extractPrintRunFromText(sale.title) ?: fallbackCard?.let { extractCardPrintRun(it) }
    }

    private fun stripPrintRunTokens(rawQuery: String, folded: String): Pair<Int?, Set<String>> {
        val run = extractPrintRunFromText(rawQuery) ?: return (null to emptySet())
        val skip = HashSet<String>()
        PRINT_RUN_SLASH_RE.findAll(rawQuery).forEach { m ->
            Regex("\\d+").findAll(m.value).forEach { d -> skip.add(d.value) }
        }
        if (ONE_OF_ONE_RE.containsMatchIn(rawQuery)) {
            skip.add("1")
            skip.add("one")
        }
        return (run to skip)
    }

    private fun calibrateRarityExponent(cards: List<IndexedCard>): Pair<Double, Int> {
        val stopSet = setOf(
            "1","2","3","4","5","7","8","10","12","15","16","17","20","25","30","35","40","45","49","50",
            "60","65","75","80","85","88","99","100","125","149","150","175","199","249","250","299","350","399","499",
            "gold","silver","bronze","orange","red","purple","blue","green","aqua","black","pink","magenta","yellow",
            "neon","rose","tie","dye","camo","mojo","wave","speckle","shimmer","atomic","cracked","ice","snakeskin",
            "lava","sapphire","geometric","superfractor","foilfractor","printing","plate","disco","scope","hyper",
            "pulsar","velocity","choice","dragon","peacock","tiger","zebra","astro","refractor","prizm","parallel"
        )
        val groups = HashMap<String, ArrayList<Pair<Int, Double>>>()
        for (c in cards) {
            if (c.priceUsd <= 0.5) continue
            val run = extractCardPrintRun(c) ?: continue
            val sigTokens = c.keyTokenSet.filter { it !in stopSet && !it.all { ch -> ch.isDigit() } }.sorted().take(6)
            if (sigTokens.size < 2) continue
            val gKey = "${c.year}|${c.cardType}|${sigTokens.joinToString(" ")}"
            groups.getOrPut(gKey) { ArrayList() }.add(run to c.priceUsd)
        }
        val slopes = ArrayList<Double>()
        for (list in groups.values) {
            if (list.size < 2) continue
            for (i in 0 until list.size) {
                for (j in i + 1 until list.size) {
                    val (r1, p1) = list[i]
                    val (r2, p2) = list[j]
                    if (r1 == r2) continue
                    val hiRun = maxOf(r1, r2)
                    val loRun = minOf(r1, r2)
                    val pAtHi = if (r1 > r2) p1 else p2
                    val pAtLo = if (r1 < r2) p1 else p2
                    if (hiRun.toDouble() / loRun.toDouble() < 1.4) continue
                    if (pAtLo <= pAtHi * 1.03) continue
                    val alpha = ln(pAtLo / pAtHi) / ln(hiRun.toDouble() / loRun.toDouble())
                    if (alpha in 0.12..0.85) slopes.add(alpha)
                }
            }
        }
        if (slopes.isEmpty()) return 0.42 to 0
        slopes.sort()
        val median = slopes[slopes.size / 2]
        // Pha tron giua du lieu that trong kho va moc chuan thi truong (0.42) de on dinh khi it mau
        val weight = (slopes.size.toDouble() / 20.0).coerceAtMost(0.75)
        val blended = (median * weight + 0.42 * (1.0 - weight)).coerceIn(0.32, 0.54)
        return blended to slopes.size
    }

    fun estimatePriceForPrintRun(
        basePriceUsd: Double,
        targetRun: Int?,
        soldRun: Int?,
        index: RepoIndex? = null,
        isSerialCard: Boolean = false
    ): RarityEstimate? {
        if (targetRun == null || targetRun <= 0 || basePriceUsd <= 0.0) return null
        val assumedBase = soldRun == null || soldRun <= 0
        val effectiveBaseRun = when {
            !assumedBase -> soldRun!!
            isSerialCard -> 99
            else -> 250
        }
        if (effectiveBaseRun == targetRun) return null
        val exp = index?.rarityExponent ?: 0.42
        val samples = index?.rarityPairSamples ?: 0
        val ratio = effectiveBaseRun.toDouble() / targetRun.toDouble()
        // Giam chan nhe khi nhay qua xa (vi du tu /99 len 1/1) de gia khong bi ao
        val rawMult = if (targetRun == 1 && effectiveBaseRun >= 50) {
            (effectiveBaseRun.toDouble() / 5.0).pow(exp) * 2.15
        } else {
            ratio.pow(exp)
        }
        val mult = rawMult.coerceIn(0.18, 9.5)
        val pct = ((mult - 1.0) * 100.0).roundToInt()
        if (abs(pct) < 4) return null
        return RarityEstimate(
            targetRun = targetRun,
            baseRun = effectiveBaseRun,
            baseAssumed = assumedBase,
            multiplier = mult,
            pctChange = pct,
            estimatedUsd = basePriceUsd * mult,
            empiricalSamples = samples
        )
    }

    fun isSerialNumbered(card: IndexedCard): Boolean {
        val salesText = card.sales.take(5).joinToString(" ") { it.title }
        val raw = "${card.key} ${card.displayTitle} $salesText"
            .replace(Regex("https?://[^\\s,)]+"), " ")
            .replace(Regex("\\b(?:19|20)\\d{2}\\s*/\\s*\\d{2,4}\\b"), " ")
            .replace(Regex("\\b\\d{1,2}/\\d{1,2}/\\d{2,4}\\b"), " ")
        if (raw.contains("unnumbered", true)) return false
        if (card.cardType == "numbered") return true
        if (extractCardPrintRun(card) != null) return true
        if (raw.contains("numbered", true) || raw.contains("serial", true) || raw.contains("#/", true)) return true
        if (UNNUMBERED_PARALLEL_ONLY_RE.containsMatchIn(card.key)) return false
        return NUMBERED_PROXY_BRACKET_RE.containsMatchIn(card.key)
    }

    fun search(
        index: RepoIndex,
        rawQuery: String,
        typeFilter: String = "",
        limit: Int = 8
    ): SearchResponse {
        val startNs = System.nanoTime()
        val nDocs = index.cards.size
        if (nDocs == 0) {
            return SearchResponse(rawQuery, emptyList(), 0, false, 0L)
        }

        val cleanFilter = typeFilter.lowercase(Locale.ROOT).trim()
        val filterSet = parseFilterSet(cleanFilter)
        var folded = foldText(rawQuery)
        val rawNums = extractCardNums(folded)

        val vnAuto = VN_AUTO_RE.containsMatchIn(folded)
        val vnPatch = VN_PATCH_RE.containsMatchIn(folded)
        val vnBase = VN_BASE_RE.containsMatchIn(folded)
        val vnNumber = VN_NUMBER_RE.containsMatchIn(folded)
        val wordNumber = NUMBER_WORD_RE.containsMatchIn(folded)
        val wordParallel = PARALLEL_WORD_RE.containsMatchIn(folded)

        folded = folded
            .replace(VN_AUTO_RE, " ")
            .replace(VN_PATCH_RE, " ")
            .replace(VN_BASE_RE, " ")
            .replace(VN_NUMBER_RE, " ")
            .replace(NUMBER_WORD_RE, " ")
            .replace(PARALLEL_WORD_RE, " ")
            .replace(VN_PREM_RE, " premier ")
            .replace(VN_WC_RE, " world cup ")
            .replace(WS_RE, " ")
            .trim()

        val hitQuery = folded.replace(NON_HIT_RE, " ")
        val hasSlashRun = extractPrintRunFromText(rawQuery) != null
        val wantAuto = "auto" in filterSet || AUTO_RE.containsMatchIn(hitQuery) || vnAuto
        val wantPatch = "patch" in filterSet || PATCH_RE.containsMatchIn(hitQuery) || vnPatch
        val wantNumber = "numbered" in filterSet || vnNumber || wordNumber || hasSlashRun
        val wantParallel = "parallel" in filterSet || wordParallel
        val wantBase = ("base" in filterSet || Regex("""\bbase\b""").containsMatchIn(folded) || vnBase) &&
            !wantAuto && !wantPatch && !wantNumber && !wantParallel

        val qForTokens = folded.replace(WORN_PHRASE_RE, " ")
        val allQTokens = tokenize(qForTokens)
        val years = allQTokens.filter { it.length == 4 && it.startsWith("20") && it.all { c -> c.isDigit() } }
            .mapNotNull { it.toIntOrNull() }
            .toSet()

        val (queryPrintRun, printRunDigitTokens) = stripPrintRunTokens(rawQuery, folded)
        val filteredWithoutRun = allQTokens
            .filter { it !in HIT_SYN_TOKENS && !(it == "rpa" && (wantAuto || wantPatch)) && it !in printRunDigitTokens }
        val coreTerms = (if (filteredWithoutRun.isNotEmpty()) filteredWithoutRun else allQTokens.filter { it !in HIT_SYN_TOKENS })
            .take(12)

        if (coreTerms.isEmpty()) {
            val out = ArrayList<SearchHit>()
            var total = 0
            for (card in index.cards) {
                if (!matchesCombo(card, wantAuto, wantPatch, wantNumber, wantParallel, wantBase, queryPrintRun)) continue
                total++
                val nTier = if (wantNumber) numberTierForRun(card, queryPrintRun) else 0
                val baseScore = (if (card.hasRealEbay) 20f else 0f) +
                    (card.year - 2015).coerceIn(0, 15) * 1.2f +
                    card.popularity +
                    (if (wantAuto && !wantPatch && card.effAuto && !card.effPatch) 12f else 0f) +
                    (if (wantPatch && !wantAuto && card.effPatch && !card.effAuto) 12f else 0f) +
                    (if (wantAuto && !wantNumber && !hasParallelBracket(card)) 8f else 0f) +
                    (nTier * 45f)
                out.add(SearchHit(card, baseScore, true, false, false))
            }
            out.sortWith(compareByDescending<SearchHit> { it.score }.thenByDescending { it.card.priceUsd })
            val elapsed = (System.nanoTime() - startNs) / 1_000_000L
            return SearchResponse(rawQuery, out.take(limit), total, false, elapsed)
        }

        val totalWeight = FloatArray(nDocs)
        val matchedCount = IntArray(nDocs)
        val curBestW = FloatArray(nDocs)
        val touched = ArrayList<Int>(256)
        val seenAny = BooleanArray(nDocs)
        val activeDocs = ArrayList<Int>(256)

        for (term in coreTerms) {
            val termMatches = LinkedHashMap<String, Float>()
            if (term in index.tokenToDocs) {
                termMatches[term] = 1.0f
            }
            val aliasWords = ALIASES[term]
            if (aliasWords != null) {
                for (alt in aliasWords) {
                    if (alt in index.tokenToDocs && alt !in termMatches) {
                        termMatches[alt] = 0.94f
                    }
                }
            }
            if (term.length >= 2 && !term.all { it.isDigit() }) {
                val pWords = findPrefixWords(index.vocab, term)
                for (pw in pWords) {
                    val ratio = term.length.toFloat() / pw.length.toFloat()
                    val w = (0.76f + 0.16f * ratio).coerceAtMost(0.92f)
                    val prev = termMatches[pw] ?: 0f
                    if (w > prev) termMatches[pw] = w
                }
            }
            val needsFuzzy = term.length >= 4 && !term.all { it.isDigit() } && (term !in index.tokenToDocs || termMatches.size <= 1)
            if (needsFuzzy) {
                val fWords = findFuzzyWords(index, term)
                for ((fw, w) in fWords) {
                    val prev = termMatches[fw] ?: 0f
                    if (w > prev) termMatches[fw] = w
                }
            }

            touched.clear()
            for ((word, w) in termMatches) {
                val docs = index.tokenToDocs[word] ?: continue
                for (docId in docs) {
                    val prev = curBestW[docId]
                    if (prev == 0f) touched.add(docId)
                    if (w > prev) curBestW[docId] = w
                }
            }
            for (docId in touched) {
                totalWeight[docId] += curBestW[docId]
                matchedCount[docId] += 1
                curBestW[docId] = 0f
                if (!seenAny[docId]) {
                    seenAny[docId] = true
                    activeDocs.add(docId)
                }
            }
        }

        val numCore = coreTerms.size
        val phraseText = if (numCore >= 2) coreTerms.joinToString(" ") else ""
        val minRelaxed = if (numCore <= 2) numCore else maxOf(2, ceil(numCore * 0.6).toInt())

        val tier1 = ArrayList<SearchHit>()
        val tier2 = ArrayList<SearchHit>()

        val hasExplicitTypeConstraint = filterSet.isNotEmpty() || wantAuto || wantPatch || wantNumber || wantParallel || wantBase
        for (docId in activeDocs) {
            val card = index.cards[docId]
            if (hasExplicitTypeConstraint && !matchesCombo(card, wantAuto, wantPatch, wantNumber, wantParallel, wantBase, queryPrintRun)) {
                continue
            }

            val mCnt = matchedCount[docId]
            if (mCnt < minRelaxed) continue

            val typeOkQuery = matchesCombo(card, wantAuto, wantPatch, wantNumber, wantParallel, wantBase, queryPrintRun)

            val allMatched = mCnt == numCore
            val exactKey = card.foldedKey == folded
            val yearOk = years.isEmpty() || card.year in years
            val numHit = rawNums.isNotEmpty() && rawNums.any { it in card.cardNums }

            var score = (mCnt.toFloat() / numCore.toFloat()) * 50f +
                (totalWeight[docId] / numCore.toFloat()) * 40f +
                card.popularity +
                (if (card.year > 0) (card.year - 2015).coerceIn(0, 15) * 0.4f else 0f)

            if (exactKey) score += 120f
            if (allMatched) score += 80f
            if (phraseText.isNotEmpty() && card.foldedKey.contains(phraseText)) score += 22f
            if (years.isNotEmpty()) {
                score += if (yearOk) 40f else -25f
            }
            if (numHit) score += 60f
            if (queryPrintRun != null) {
                when (numberTierForRun(card, queryPrintRun)) {
                    2 -> score += 130f
                    1 -> score += 75f
                }
            } else if (wantNumber) {
                when (numberTierForRun(card, null)) {
                    2 -> score += 55f
                    1 -> score += 25f
                }
            }

            var keyExactHits = 0
            for (t in coreTerms) {
                if (t in card.keyTokenSet) keyExactHits++
            }
            score += (keyExactHits.toFloat() / numCore.toFloat()) * 12f

            if (wantAuto && wantPatch && card.effAuto && card.effPatch) score += 25f
            else if (wantAuto && card.effAuto) score += if (!card.effPatch) 25f else 12f
            else if (wantPatch && card.effPatch) score += if (!card.effAuto) 25f else 12f
            else if (wantBase && card.effBase) score += 20f

            val extraTokens = (card.keyTokenSet.size - numCore).coerceAtLeast(0)
            score -= min(extraTokens, 10) * 0.8f

            if (allMatched && typeOkQuery && yearOk) {
                tier1.add(SearchHit(card, score, true, exactKey, false))
            } else {
                tier2.add(SearchHit(card, score - (if (typeOkQuery) 0f else 18f), allMatched, exactKey, true))
            }
        }

        tier1.sortWith(compareByDescending<SearchHit> { it.score }.thenByDescending { it.card.priceUsd })
        tier2.sortWith(compareByDescending<SearchHit> { it.score }.thenByDescending { it.card.priceUsd })

        val finalHits: List<SearchHit>
        val didYouMean: Boolean
        val totalMatched: Int
        if (tier1.isNotEmpty()) {
            finalHits = tier1.take(limit)
            didYouMean = false
            totalMatched = tier1.size
        } else {
            finalHits = tier2.take(limit)
            didYouMean = tier2.isNotEmpty()
            totalMatched = tier2.size
        }

        val elapsed = (System.nanoTime() - startNs) / 1_000_000L
        return SearchResponse(rawQuery, finalHits, totalMatched, didYouMean, elapsed)
    }
}
