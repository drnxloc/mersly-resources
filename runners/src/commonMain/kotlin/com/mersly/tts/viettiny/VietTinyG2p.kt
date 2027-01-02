package com.mersly.tts.viettiny

import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `VietTiny-TTS` official bilingual Vietnamese/English G2P (`web/g2p.js` / `data/vi/g2p.py`,
 * Apache-2.0) over decompressed UTF-8 `lexicon.txt`.
 *
 * Neural OOV pronunciation runs through the native ONNX Runtime [lettersSession] (`letters.onnx`) with CTC argmax
 * decoding, falling back to lexicon-piece `guess()` when [lettersSession] is absent.
 */
class VietTinyG2p(
    lexiconText: String,
    private val nfc: (String) -> String = { it },
    private val nfkd: (String) -> String = { it },
    private val lettersSession: ModelSession? = null
) {
    data class Passage(val phonemes: String, val english: Boolean)

    private val words: Map<String, List<String>>
    private val caps: Map<String, String>
    private val sounds: List<Char>
    private val cost: Map<String, Double>
    private val two: Map<String, Homograph>
    private val weight: Map<String, Double>
    private val learned = mutableMapOf<String, List<String>>()

    private data class Homograph(val first: String, val second: String, val baseScore: Double)

    init {
        val sections = lexiconText.split("\n\n")
        val wordsRaw = sections.getOrNull(0).orEmpty()
        val capsRaw = sections.getOrNull(1).orEmpty()
        val soundsRaw = sections.getOrNull(2).orEmpty()
        val costRaw = sections.getOrNull(3).orEmpty()
        val twoRaw = sections.getOrNull(4).orEmpty()

        val wordMap = HashMap<String, List<String>>(32_768)
        for (line in wordsRaw.lineSequence()) {
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            if (parts.size >= 2) {
                wordMap[parts[0]] = parts.subList(1, parts.size)
            }
        }
        words = wordMap

        val capsMap = HashMap<String, String>()
        for (line in capsRaw.trim().lineSequence()) {
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            if (parts.size >= 2) capsMap[parts[0]] = parts[1]
        }
        caps = capsMap

        sounds = soundsRaw.trimEnd().toList()

        val costMap = HashMap<String, Double>(16_384)
        for (line in costRaw.trim().lineSequence()) {
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            if (parts.size >= 2) {
                parts[1].toDoubleOrNull()?.let { costMap[parts[0]] = it }
            }
        }
        cost = costMap

        val twoMap = HashMap<String, Homograph>()
        val weightMap = HashMap<String, Double>()
        for (line in twoRaw.trim().lineSequence()) {
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            when (parts.size) {
                4 -> parts[3].toDoubleOrNull()?.let { twoMap[parts[0]] = Homograph(parts[1], parts[2], it) }
                2 -> parts[1].toDoubleOrNull()?.let { weightMap[parts[0]] = it }
            }
        }
        two = twoMap
        weight = weightMap
    }

    /** Splits [text] into sentences while keeping abbreviations and lowercase-continued quoted ellipses intact. */
    fun sentences(text: String): List<String> {
        val prepped = text.lineSequence().joinToString("\n") { line ->
            if (hasVietnameseDiacritic(line)) line else expandShort(line)
        }
        val out = mutableListOf<String>()
        for (rawLine in prepped.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            var start = 0
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                if (ch in SENTENCE_END) {
                    var end = i + 1
                    while (end < line.length && line[end] in SENTENCE_END) end++
                    var after = end
                    while (after < line.length && line[after] in QUOTE_CLOSERS) after++
                    val atWhitespace = after < line.length && line[after].isWhitespace()
                    val atEnd = after >= line.length
                    if (atEnd || atWhitespace) {
                        val isSingleDot = ch == '.' && end == i + 1 && after == end
                        val isEllipsis = (ch == '\u2026' && end == i + 1) ||
                            (end - i >= 2 && (i until end).all { line[it] == '.' })
                        val keepBreak = when {
                            isSingleDot -> isNonBreakAbbrev(line, i)
                            isEllipsis -> {
                                var nextIdx = after
                                while (nextIdx < line.length && line[nextIdx].isWhitespace()) nextIdx++
                                nextIdx < line.length && line[nextIdx].isLowerCase()
                            }
                            else -> false
                        }
                        if (!keepBreak) {
                            val seg = line.substring(start, after).trim()
                            if (HAS_ALNUM.containsMatchIn(seg)) out += seg
                            start = after
                            i = after
                            continue
                        }
                    }
                    i = after
                    continue
                }
                i++
            }
            if (start < line.length) {
                val tail = line.substring(start).trim()
                if (HAS_ALNUM.containsMatchIn(tail)) out += tail
            }
        }
        return out
    }

    /** Returns `true` when [text] is predominantly English. */
    fun isEnglish(text: String): Boolean {
        val cleaned = nfc(text)
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
        val spaced = CAMEL_SPLIT_RE.replace(cleaned, " ").lowercase()
        val toks = WORD_ONLY_RE.findAll(spaced).map { it.value }.toList()
        if (toks.isEmpty()) return false
        val viCount = toks.count { hasVietnameseDiacritic(it) }
        if (viCount > toks.size / 10.0) return false
        val enCount = toks.count { w ->
            val e = words[w]
            '\'' in w || (if (e != null) e.size > 1 && e[1].isNotEmpty() || EN_SOUND_RE.containsMatchIn(e[0]) else w.length > 2)
        }
        val hasDigit = text.any { it.isDigit() }
        if (toks.size == 1 && hasDigit && (toks[0] in EN_ALONE || (enCount > 0 && EN_ED_RE.matches(toks[0])))) return true
        if (toks.size < 3 && enCount == 1 && hasDigit && (toks[0] == "it" || toks[0] == "it's")) return true
        return enCount > 1 && enCount >= 0.6 * toks.size
    }

    /** For each sentence returns `(isEnglish, useEnglishStyle)`. */
    fun languages(sentences: List<String>): List<Pair<Boolean, Boolean>> {
        val en = sentences.map { isEnglish(it) }
        val out = ArrayList<Pair<Boolean, Boolean>>(sentences.size)
        for (i in sentences.indices) {
            val s = sentences[i]
            val w = WORD_ONLY_RE.findAll(s.replace('\u2019', '\'')).map { it.value }.toList()
            val prevEn = i > 0 && en[i - 1]
            val nextEn = i + 1 < sentences.size && en[i + 1]
            val prevStyle = i > 0 && out[i - 1].second
            val near = !en[i] && w.size < 2 && !hasVietnameseDiacritic(s) && (en[i] || prevEn || nextEn || prevStyle)
            val e = if (near && w.isNotEmpty()) words[w[0].lowercase()] else null
            val useEn = en[i] || (near && (e == null || (e.size > 1 && e[1].isNotEmpty()) || EN_SOUND_RE.containsMatchIn(e[0])))
            out += useEn to (en[i] || near)
        }
        return out
    }

    /** Normalizes [text] into clean words plus `, . ? !` punctuation (matches upstream `G2P.normalize`). */
    fun normalize(text: String): String {
        val sents = sentences(text)
        val langs = languages(sents)
        return sents.mapIndexed { i, s ->
            if (langs[i].first) normalizeEnglish(s) else normalizeVietnamese(s)
        }.filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Converts [text] into `(phonemes, useEnglishStyle)` sentence pairs. */
    fun styled(text: String): List<Passage> {
        val sents = sentences(text)
        val langs = languages(sents)
        return sents.mapIndexedNotNull { i, s ->
            val ph = phonemize(s, langs[i].first)
            if (HAS_NON_PUNCT.containsMatchIn(ph)) Passage(ph, langs[i].second) else null
        }
    }

    /** Groups neighboring same-language sentences up to [MAX_PASSAGE_PHONEMES] chars; keeps EN separate. */
    fun passages(text: String): List<Passage> = groupPassages(styled(text))

    /** Runs native ONNX `letters.onnx` over any OOV words in [text] and caches learned pronunciations. */
    suspend fun learn(text: String) {
        val session = lettersSession ?: return
        if (sounds.isEmpty()) return
        val all = sentences(text)
        val langs = languages(all)
        for (i in all.indices) {
            val en = langs[i].first
            val norm = if (en) normalizeEnglish(all[i]) else normalizeVietnamese(all[i])
            for (m in TOKEN_RE.findAll(norm)) {
                val w = m.value
                if (w.length == 1 && w[0] in ",.?!;:") continue
                val key = w.removeSuffix("'s")
                val plain = plainLetters(w).removeSuffix("'s")
                if (entry(w) != null) continue
                if (!OOV_PLAIN_RE.matches(plain)) continue
                if (!en && !OOV_VI_KEY_RE.matches(key)) continue

                val ids = LongArray(plain.length) { idx -> LETTERS_VOCAB.indexOf(plain[idx]).coerceAtLeast(0).toLong() }
                val out = session.run(
                    mapOf("letters" to Tensor(longArrayOf(1L, ids.size.toLong()), longs = ids)),
                    listOf("sounds")
                )["sounds"] ?: continue
                val data = out.floats ?: continue
                val steps = out.shape.getOrNull(1)?.toInt() ?: continue
                val classes = out.shape.getOrNull(2)?.toInt() ?: continue
                val decoded = StringBuilder()
                var last = 0
                for (t in 0 until steps) {
                    var best = 0
                    var bestVal = data[t * classes]
                    for (c in 1 until classes) {
                        val v = data[t * classes + c]
                        if (v > bestVal) {
                            bestVal = v
                            best = c
                        }
                    }
                    if (best != 0 && best != last && best - 1 < sounds.size) {
                        decoded.append(sounds[best - 1])
                    }
                    last = best
                }
                if (decoded.isNotEmpty()) {
                    learned[key] = listOf(decoded.toString())
                }
            }
        }
    }

    /** Converts one sentence into VietTiny IPA phonemes. */
    fun phonemize(text: String, english: Boolean = isEnglish(text)): String {
        val norm = if (english) normalizeEnglish(text) else normalizeVietnamese(text)
        val tok = TOKEN_RE.findAll(norm).map { it.value }.toList()
        if (tok.isEmpty()) return ""
        val entries = tok.map { entry(it) }
        val join = if (english) BooleanArray(tok.size) else joined(tok)
        val compound = BooleanArray(tok.size) { i -> join[i] || (i + 1 < tok.size && join[i + 1]) }
        val enFlags = BooleanArray(tok.size) { i ->
            val w = tok[i]
            val e = entries[i]
            english ||
                w.startsWith('§') ||
                '\'' in w ||
                (if (e != null) {
                    EN_SOUND_RE.containsMatchIn(e[0]) || (ASCII_ALPHA_RE.matches(w) && !SYLLABLE_RE.matches(w))
                } else {
                    ASCII_FOUR_PLUS_RE.matches(w)
                })
        }
        for (i in tok.indices) {
            val e = entries[i]
            val prevEn = i > 0 && enFlags[i - 1]
            if (!enFlags[i] && !compound[i] && e != null && e.size > 1 && e[1].isNotEmpty() && prevEn) {
                enFlags[i] = true
            }
        }
        for (i in tok.indices.reversed()) {
            val e = entries[i]
            val nextEn = i + 1 < tok.size && enFlags[i + 1]
            if (!enFlags[i] && !compound[i] && e != null && e.size > 1 && e[1].isNotEmpty() && nextEn) {
                enFlags[i] = true
            }
        }

        val out = StringBuilder(tok.size * 6)
        for (i in tok.indices) {
            val w = tok[i]
            if (w.length == 1 && w[0] in ",.?!;:") {
                out.append(w[0])
                continue
            }
            val e = entries[i]
            val p = when {
                w.startsWith('§') -> w.substring(1).mapNotNull { EN_LETTER[it] }.joinToString(" ")
                enFlags[i] && w in two -> reading(tok, i)
                e != null -> if (enFlags[i] && e.size > 1 && e[1].isNotEmpty()) e[1] else e[0]
                else -> {
                    val plain = plainLetters(w)
                    guess(if (plain == w || !english) w else plain)
                }
            }
            if (p.isNotEmpty()) {
                if (out.isNotEmpty()) out.append(' ')
                out.append(p)
            }
        }
        return out.toString()
    }

    private fun entry(w: String): List<String>? {
        val hit = words[w] ?: learned[w]
        if (hit != null || !w.endsWith("'s")) return hit
        val base = entry(w.removeSuffix("'s")) ?: return null
        val p = if (base.size > 1 && base[1].isNotEmpty()) base[1] else base[0]
        val suffix = when {
            SIBILANT_END_RE.containsMatchIn(p) -> "ᵻz"
            VOICELESS_END_RE.containsMatchIn(p) -> "s"
            else -> "z"
        }
        return listOf(p + suffix)
    }

    private fun guess(w: String): String {
        val n = w.length
        if (n == 0) return ""
        val bestCost = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
        val bestPieces = arrayOfNulls<List<String>>(n + 1)
        bestCost[n] = 0.0
        bestPieces[n] = emptyList()
        for (i in n - 1 downTo 0) {
            for (j in n downTo i + 1) {
                val tail = bestPieces[j] ?: continue
                val part = w.substring(i, j)
                val e = if (j - i > 1) words[part] else null
                if (j - i > 1 && e == null) continue
                val c = bestCost[j] + (if (e != null) 1.0 + 1.0 / (j - i) else 2.2)
                if (c < bestCost[i]) {
                    val p = if (e != null) {
                        if (e.size > 1 && e[1].isNotEmpty()) e[1] else e[0]
                    } else {
                        LETTER[part].orEmpty().split(' ').mapNotNull { words[it]?.firstOrNull() }.joinToString(" ")
                    }
                    bestCost[i] = c
                    bestPieces[i] = if (p.isNotEmpty()) listOf(p) + tail else tail
                }
            }
        }
        return bestPieces[0].orEmpty().filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun reading(tok: List<String>, i: Int): String {
        val w = tok[i]
        val h = two.getValue(w)
        var score = h.baseScore
        val neighbors = arrayOf(
            "a" to i - 1, "b" to i - 2, "c" to i - 3,
            "x" to i + 1, "y" to i + 2, "z" to i + 3
        )
        val features = ArrayList<String>(10)
        for ((name, j) in neighbors) {
            val v = if (j in tok.indices) tok[j].removePrefix("§") else "^"
            features += name + v
            if (v.length > 4 && name in "abxy") {
                features += "$name~${v.takeLast(2)}"
            }
        }
        for (k in features) {
            score += weight["$w:$k"] ?: 0.0
            if (w != "read" && w != "content") {
                score += weight[k] ?: 0.0
            }
        }
        for (v in tok.toSet()) {
            score += weight["$w:*$v"] ?: 0.0
        }
        return if (score > 0.0) h.second else h.first
    }

    private fun joined(tok: List<String>): BooleanArray {
        val out = BooleanArray(tok.size)
        var i = 0
        while (i < tok.size) {
            var j = i
            while (j < tok.size && !(tok[j].length == 1 && tok[j][0] in ",.?!;:")) j++
            val len = j - i
            if (len > 0) {
                val bestCost = DoubleArray(len + 1) { Double.POSITIVE_INFINITY }
                val bestStep = IntArray(len + 1)
                bestCost[0] = 0.0
                for (e in 1..len) {
                    for (k in 1..min(4, e)) {
                        val phrase = tok.subList(i + e - k, i + e).joinToString(" ")
                        val c = cost[phrase] ?: if (k == 1) 40.0 else continue
                        if (bestCost[e - k] + c < bestCost[e]) {
                            bestCost[e] = bestCost[e - k] + c
                            bestStep[e] = k
                        }
                    }
                }
                var e = len
                while (e > 0) {
                    val step = bestStep[e]
                    if (step <= 0) break
                    for (k in 1 until step) out[i + e - k] = true
                    e -= step
                }
            }
            i = j + 1
        }
        return out
    }

    // ---- Vietnamese normalization ----
    internal fun normalizeVietnamese(text: String): String {
        var s = nfc(text)
            .replace(ZERO_WIDTH_RE, "")
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace(LINE_BREAK_RE, ". ")
        s = lowDigits(s)
            .replace("§", " mục ")
            .replace(HTTP_RE, "")
        s = MV_RE.replace(s, " mi li vôn")
        s = MA_RE.replace(s, " mi li am pe")
        s = FILE_RE.replace(s) { m ->
            val base = m.groupValues[1].replace('_', ' ').replace('-', ' ').replace("@", " a còng ").replace("/", " trên ")
            val ext = m.groupValues[2].lowercase()
            "$base chấm ${if (ext.startsWith("j") && ext.endsWith("g")) "§jpg" else EN_FILE[ext] ?: ext}"
        }
        s = MAH_RE.replace(s, " mi li am pe giờ")
        s = EMAIL_RE.replace(s) { it.value.replace("@", " a còng ").replace(".", " chấm ").replace(UNDERSCORE_PLUS_DASH_RE, " ") }
        s = URL_RE.replace(s) { it.value.trimEnd('/').replace(".", " chấm ").replace("/", " trên ").replace("-", " ") }
        s = FORMULA_RE.replace(s) { m ->
            FORMULA_PART_RE.findAll(m.value).joinToString(" ") { part ->
                val v = part.value
                if (v.length == 1 && v[0].isLetter()) LETTER[v.lowercase()] ?: v else v
            }
        }
        for ((re, rep) in VI_ABBR) s = re.replace(s, rep)
        s = VIETTINY_NAME_RE.replace(s) { m ->
            if (m.groupValues[1].isNotEmpty()) "việt tai ni, ti ti ét" else "việt tai ni"
        }
        s = HYPHEN_TTS_RE.replace(s, ", TTS")
        s = SPACE_TTS_RE.replace(s, "$1$2, TTS")
        s = VI_SPELL_RE.replace(s) { SPELL[it.value] ?: it.value }
        s = VN_FLIGHT_RE.replace(s, "§vn ")

        s = applyRules(s, VI_RULES)
        s = PRICE_RE.replace(s) { m -> "${m.groupValues[1]} một ${UNIT[m.groupValues[2]] ?: m.groupValues[2]}" }
        s = NUMERAL_UP_RE.replace(s) { m ->
            val n = m.groupValues[2]
            if (n.length == 1 && n[0] in "LCDM") m.value else "${m.groupValues[1]} ${integerVi(roman(n).toString())}"
        }
        s = NUMERAL_LOW_RE.replace(s) { m -> "${m.groupValues[1]} ${integerVi(roman(m.groupValues[2].uppercase()).toString())}" }
        s = VI_YEAR_ROMAN_RE.replace(s) { m ->
            val n = m.groupValues[2]
            if (n.length > 1) "${m.groupValues[1]} ${integerVi(roman(n).toString())}" else m.value
        }
        s = VI_FRAC_UNIT_RE.replace(s) { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            if (a < b) "${numberVi(m.groupValues[1])} phần ${if (b == 4) "tư" else integerVi(m.groupValues[2])} ${UNIT[m.groupValues[3]] ?: m.groupValues[3]}" else m.value
        }
        s = VI_MIXED_FRAC_RE.replace(s) { m ->
            val a = m.groupValues[2].toInt()
            val b = m.groupValues[3].toInt()
            if (a < b) "${m.groupValues[1]} và ${numberVi(m.groupValues[2])} phần ${if (b == 4) "tư" else integerVi(m.groupValues[3])}" else m.value
        }
        s = VI_DATE_DASH_RE.replace(s) { m ->
            val d = m.groupValues[2].toInt()
            val mo = m.groupValues[3].toInt()
            if (d > mo && okDate(d, mo)) "${m.groupValues[1]} ${integerVi(m.groupValues[2])} tháng ${integerVi(m.groupValues[3])}" else m.value
        }
        s = VI_CODE_SECRET_RE.replace(s) { m -> m.groupValues[1] + digitsVi(m.groupValues[2]) }
        s = HALF_SUFFIX_RE.replace(s, "$1 rưỡi")
        s = UNICODE_FRAC_RE.replace(s) { m ->
            val n = m.groupValues[1]
            val f = VI_FRACTION[m.groupValues[2]] ?: m.groupValues[2]
            if (n.isNotEmpty()) "$n và $f" else " $f"
        }
        s = VI_RATIO_RANGE_RE.replace(s) { m -> "${m.groupValues[1]} đến " }
        s = VI_SCORE_RE.replace(s, "$1 $2 ")
        s = GENERIC_G_RE.replace(s, "$1 gờ")
        s = ALPHANUM_CODE_RE.replace(s) { m ->
            CODE_PART_RE.findAll(m.value).joinToString(" ") { p ->
                val x = p.value
                if (x.none { it.isDigit() } || YEAR_OR_SHORT_RE.matches(x)) x else digitsVi(x)
            }
        }
        s = VERSION_RE.replace(s) { m ->
            val x = m.value
            if (THOUSANDS_DOT_RE.matches(x) || FULL_DOT_DATE_RE.matches(x)) x
            else " " + x.split('.').joinToString(" chấm ") { y -> if (y.length > 2 || y.startsWith('0')) digitsVi(y) else y }
        }
        s = HASH_NUM_RE.replace(s) { m ->
            val n = m.groupValues[1]
            "số " + n.split('-').joinToString(", ") { x -> if (x.length > 3 || x.startsWith('0') || '-' in n) digitsVi(x) else x }
        }
        s = PHONE_GROUP_RE.replace(s) { m ->
            val x = m.value
            val groups = x.removePrefix("+").split(' ')
            if (groups.joinToString("").length < 8 || (!x.startsWith('0') && !x.startsWith('+'))) x
            else (if (x.startsWith('+')) "cộng " else "") + groups.joinToString(", ") { digitsVi(it) }
        }
        s = NUMERAL_GEN_RE.replace(s) { m -> "${m.groupValues[1]} ${integerVi(roman(m.groupValues[2]).toString())}" }

        // Dates
        s = VI_DATE_FULL_RE.replace(s) { m ->
            val d = m.groupValues[2].toInt()
            val mo = m.groupValues[4].toInt()
            if (okDate(d, mo)) "ngày ${integerVi(m.groupValues[2])} tháng ${integerVi(m.groupValues[4])} năm ${integerVi(m.groupValues[5])}" else m.value
        }
        s = VI_DATE_ISO_RE.replace(s) { m ->
            val mo = m.groupValues[3].toInt()
            val d = m.groupValues[4].toInt()
            if (okDate(d, mo)) "ngày ${integerVi(m.groupValues[4])} tháng ${integerVi(m.groupValues[3])} năm ${integerVi(m.groupValues[2])}" else m.value
        }
        s = VI_MONTH_YEAR_RE.replace(s) { m ->
            val mo = m.groupValues[2].toInt()
            if (mo in 1..12) "${m.groupValues[1].ifEmpty { "tháng " }}${integerVi(m.groupValues[2])} năm ${integerVi(m.groupValues[3])}" else m.value
        }
        s = VI_DATE_SHORT_RE.replace(s) { m ->
            val p = m.groupValues[1]
            val dStr = m.groupValues[2]
            val mStr = m.groupValues[3]
            val d = dStr.toInt()
            val mo = mStr.toInt()
            if (okDate(d, mo) && m.value != "24/7" && (p.isNotEmpty() || (d > 12 && !(dStr == "24" && mStr == "7")))) {
                "$p${integerVi(dStr)} tháng ${integerVi(mStr)}"
            } else {
                "$p${plainVi(dStr)} trên ${plainVi(mStr)}"
            }
        }

        // Times
        s = TIME_COLON_RE.replace(s) { m ->
            val h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].toInt()
            val sec = m.groupValues[3]
            if (h < 25 && mi < 60) {
                "${integerVi(m.groupValues[1])} giờ ${integerVi(m.groupValues[2])} phút" +
                    if (sec.isNotEmpty()) " ${integerVi(sec)} giây" else ""
            } else m.value
        }
        s = VI_TIME_H_RE.replace(s) { m -> "${integerVi(m.groupValues[1])} giờ ${integerVi(m.groupValues[2])} phút" }

        // Dotted acronyms & dashed phone numbers
        s = DOTTED_ACRONYM_RE.replace(s) { m -> m.value.replace(".", "") + if (m.value.endsWith('.')) " " else "" }
        s = DASHED_PHONE_RE.replace(s) { m -> m.value.split('-').joinToString(", ") { digitsVi(it) } }

        // Currency prefix, height 1m75, minus, ranges
        s = CURRENCY_PREFIX_RE.replace(s) { m ->
            val c = m.groupValues[1]
            val n = m.groupValues[2]
            val k = m.groupValues[3]
            if (k.isNotEmpty()) {
                val word = when (c) { "$" -> "đô la"; "€" -> "euro"; else -> "bảng anh" }
                "$n$k $word"
            } else "$n $c"
        }
        s = HEIGHT_RE.replace(s) { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2]
            if (b == "2" || b == "3") m.value else "${DIGIT[a]} mét ${if (b.length == 1) DIGIT[b.toInt()] else integerVi(b)}"
        }
        s = VI_PHONE_RE.replace(s) { m -> "${digitsVi(m.groupValues[1])}, ${digitsVi(m.groupValues[2])}, ${digitsVi(m.groupValues[3])}" }
        s = MINUS_EQ_RE.replace(s, "$1 trừ ")
        s = VI_RANGE_RE.replace(s, "$1 đến ")
        s = NEGATIVE_NUM_RE.replace(s, "$1âm ").replace(PLUS_PHONE_RE, " cộng ")

        // Units and numbers
        s = VI_UNIT_NUM_RE.replace(s) { m ->
            val n = m.groupValues[1]
            val gap = m.groupValues[2]
            val u = m.groupValues[3]
            val v = UNIT[u.lowercase()] ?: u
            if (gap.isNotEmpty() && u.length == 1 && u[0].lowercaseChar() in 'a'..'z' && u[0] !in "mgl") {
                "${numberVi(n)} $u"
            } else " ${numberVi(n)} $v "
        }
        s = VI_ROMAN_AFTER_KW_RE.replace(s) { m -> "${m.groupValues[1]} ${integerVi(roman(m.groupValues[2]).toString())}" }
        s = LETTER_DIGIT_BOUNDARY_RE.replace(s, " ")
        s = VI_NUM_RE.replace(s) { m -> " ${numberVi(m.value)} " }

        // Punctuation and symbols: preserve natural pauses for ; : em-dash en-dash and ellipses (D9.4).
        s = SLASH_BETWEEN_LETTERS_RE.replace(s, " ")
        s = TIMES_X_RE.replace(s, " nhân ")
        s = STAR_UNDERSCORE_RE.replace(s, " ")
        s = SYMBOL_REPLACE_RE.replace(s) { SYMBOL[it.value] ?: it.value }
        s = s.replace("/", " trên ")
        s = s.replace(SPACED_DASH_RE, ", ")
        s = s.replace('\u2014', ';').replace('\u2013', ',').replace('-', ' ')
        s = LONE_APOS_RE.replace(s, " ")
        s = ELLIPSIS_RE.replace(s, ".")
        s = BRACKET_PUNCT_RE.replace(s, ",")
        s = KEEP_VI_CHARS_RE.replace(s, " ")

        val shout = text.none { it.isLowerCase() } && SHOUT_RE.containsMatchIn(text)
        s = CAPS_WORD_RE.replace(s) { m ->
            val w = m.value
            val low = w.lowercase()
            val c = caps[w]
            when {
                shout || !ASCII_VI_CAPS_RE.matches(w) -> low
                c == "*" -> "§$low"
                c != null && c != "=" -> c
                c == "=" || (w.length > 3 && low in words) -> low
                else -> low.mapNotNull { LETTER[it.toString()] }.joinToString(" ")
            }
        }
        s = s.lowercase()
        s = LONE_CONSONANT_RE.replace(s) { m -> LETTER[m.value] ?: m.value }
        return tidyPunctuation(s)
    }

    // ---- English normalization ----
    internal fun normalizeEnglish(text: String): String {
        var s = nfc(text)
            .replace(ZERO_WIDTH_RE, "")
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace('`', '\'')
            .replace(LINE_BREAK_RE, ". ")
        s = expandShort(lowDigits(s).replace("§", " section ").replace(HTTP_RE, ""))
        s = FILE_RE.replace(s) { m ->
            val base = m.groupValues[1].replace('_', ' ').replace('-', ' ').replace("@", " at ").replace("/", " slash ")
            val ext = m.groupValues[2].lowercase()
            "$base dot ${EN_FILE[ext] ?: ext}"
        }
        s = EN_DOMAIN_RE.replace(s) { m ->
            val x = m.value
            val clean = x.trimEnd('/', '.').replace(WWW_PREFIX_RE, "§www.")
                .replace("@", " at ").replace(".", " dot ").replace("/", " slash ")
                .replace(UNDERSCORE_PLUS_DASH_RE, " ")
            if (x.endsWith('.')) "$clean." else clean
        }
        s = EG_RE.replace(s, "for example")
        s = IE_RE.replace(s, "that is")
        s = ETC_RE.replace(s, "et cetera")
        s = EN_AMPM_RE.replace(s) { m ->
            val a = m.groupValues[1].lowercase()
            val dot = m.groupValues[3]
            " §${a}m${if (dot.isNotEmpty() && m.groupValues[2].isEmpty()) "." else ""} "
        }
        s = EN_TITLE_RE.replace(s) { m -> EN_TITLE[m.groupValues[1]] ?: m.value }
        s = DOTTED_ACRONYM_RE.replace(s) { m -> m.value.replace(".", "") + if (m.value.endsWith('.')) " " else "" }

        s = applyRules(s, EN_RULES)
        s = FORMULA_RE.replace(s) { m ->
            FORMULA_PART_RE.findAll(m.value).joinToString(" ") { p ->
                if (p.value.any { it.isDigit() }) p.value else "§${p.value.lowercase()}"
            }
        }
        s = EN_DATE_ISO_RE.replace(s) { m ->
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            if (mo in 1..12 && d in 1..31) "${MONTHS[mo - 1]} ${enOrdinal(m.groupValues[3])}, ${enYear(m.groupValues[1])}" else m.value
        }
        s = EN_TIME_RE.replace(s) { m ->
            val h = m.groupValues[1].toInt()
            val miStr = m.groupValues[2]
            val mi = miStr.toInt()
            val sec = m.groupValues[3]
            val ampm = m.groupValues[4]
            if (h < 25 && mi < 60) {
                val minPart = when {
                    miStr == "00" -> if (ampm.isNotEmpty()) "" else "o'clock"
                    miStr.startsWith('0') -> "oh ${EN_ONES[mi]}"
                    else -> enInteger(miStr)
                }
                val secPart = if (sec.isNotEmpty()) " and ${enInteger(sec)} seconds" else ""
                "${enInteger(m.groupValues[1])} $minPart$secPart$ampm".trim()
            } else m.value
        }
        s = EN_ORDINAL_RE.replace(s) { m -> enOrdinal(m.groupValues[1]) }
        s = EN_CURRENCY_RE.replace(s) { m ->
            val c = m.groupValues[1]
            val n = m.groupValues[2]
            val k = m.groupValues[3].lowercase()
            val (one, sub) = when (c) {
                "$" -> "dollar" to "cent"
                "€" -> "euro" to "cent"
                else -> "pound" to "penny"
            }
            if (k.isNotEmpty()) {
                val scale = when (k) { "k" -> "thousand"; "m" -> "million"; "bn", "b" -> "billion"; else -> k }
                "${enNumber(n)} $scale ${one}s"
            } else {
                val parts = n.replace(",", "").split('.')
                val a = parts[0]
                val b = parts.getOrNull(1).orEmpty()
                val aNum = a.toLongOrNull() ?: 0L
                val w = "${enInteger(a)} $one${if (aNum == 1L) "" else "s"}"
                if (b.length == 2 && (b.toIntOrNull() ?: 0) > 0) {
                    val bNum = b.toInt()
                    val subWord = if (bNum == 1) sub else if (sub == "penny") "pence" else "${sub}s"
                    if (aNum > 0L) "$w and ${enInteger(b)} $subWord" else "${enInteger(b)} $subWord"
                } else if (b.isNotEmpty() && (b.toIntOrNull() ?: 0) > 0) {
                    "${enNumber(n)} ${one}s"
                } else w
            }
        }
        s = s.replace(HALF_RE, " a half ").replace(QUARTER_RE, " a quarter ").replace(THREE_QUARTER_RE, " three quarters ")
        s = EN_RANGE_RE.replace(s, "$1 to ")
        s = NEGATIVE_NUM_RE.replace(s, "$1minus ")
        s = EN_UNIT_NUM_RE.replace(s) { m ->
            val n = m.groupValues[1]
            val u = m.groupValues[2].lowercase()
            val word = EN_UNIT[u] ?: u
            " ${enNumber(n)} ${if (n == "1") word else enPlural(word)} "
        }
        s = LETTER_DIGIT_BOUNDARY_RE.replace(s, " ")
        s = EN_YEAR_RE.replace(s) { m -> " ${enYear(m.value)} " }
        s = EN_NUM_RE.replace(s) { m -> " ${enNumber(m.value)} " }

        // Punctuation and symbols: keep natural pause tokens (D9.4).
        s = STAR_UNDERSCORE_RE.replace(s, " ")
        s = EN_SYMBOL_REPLACE_RE.replace(s) { EN_SYMBOL[it.value] ?: it.value }
        s = s.replace(SPACED_DASH_RE, ", ")
        s = s.replace('\u2014', ';').replace('\u2013', ',').replace('-', ' ')
        s = ELLIPSIS_RE.replace(s, ".")
        s = BRACKET_PUNCT_RE.replace(s, ",")
        s = LONE_APOS_RE.replace(s, " ")
        s = KEEP_VI_CHARS_RE.replace(s, " ")
        s = CAMEL_SPLIT_RE.replace(s, " ")

        val shout = text.none { it.isLowerCase() } && SHOUT_RE.containsMatchIn(text)
        s = CAPS_WORD_EN_RE.replace(s) { m ->
            val w = m.value
            val low = w.lowercase()
            when {
                shout || !ASCII_UPPER_RE.matches(w) -> low
                w == "US" || w == "IT" -> "§$low"
                low in EN_SMALL || caps[w] == "=" || (w.length > 3 && low in words) -> low
                else -> "§$low"
            }
        }
        s = s.lowercase()
        s = LONE_EN_CONSONANT_RE.replace(s) { m -> "§${m.value}" }
        return tidyPunctuation(s)
    }

    private fun expandShort(input: String): String {
        var s = input
        s = REF_NO_RE.replace(s, "reference number")
        s = NO_NUM_RE.replace(s, "$1umber$2 ")
        s = EG_RE.replace(s, "for example,")
        s = IE_RE.replace(s, "that is,")
        s = SHORT_RE.replace(s) { m -> EN_SHORT[m.groupValues[1].lowercase()] ?: m.value }
        s = SHORT_MID_RE.replace(s) { m -> EN_SHORT_MID[m.groupValues[1].lowercase()] ?: m.value }
        s = EN_NAME_RE.replace(s) { m -> "${EN_NAME[m.groupValues[1]]} " }
        s = EN_DAY_RE.replace(s) { m -> "${EN_DAY[m.groupValues[1]]}${m.groupValues[2].ifBlank { "." }}" }
        s = EN_MONTH_RE.replace(s) { m ->
            val prefix = m.groupValues[1].lowercase().take(3)
            val full = MONTHS.firstOrNull { it.lowercase().startsWith(prefix) } ?: m.groupValues[1]
            "$full "
        }
        return s
    }

    private fun isNonBreakAbbrev(line: String, dotIndex: Int): Boolean {
        var start = dotIndex - 1
        while (start >= 0 && (line[start].isLetterOrDigit() || line[start] == '.')) start--
        val tok = line.substring(start + 1, dotIndex)
        return tok in NON_BREAK_ABBREVS || tok.lowercase() in NON_BREAK_ABBREVS_LOWER
    }

    private fun plainLetters(w: String): String =
        COMBINING_MARKS_RE.replace(nfkd(w), "").replace('đ', 'd')

    private fun hasVietnameseDiacritic(s: String): Boolean =
        VI_MARK_RE.containsMatchIn(nfkd(s))

    private fun lowDigits(s: String): String = buildString(s.length) {
        for (ch in s) {
            if (ch in '\u2080'..'\u2089') append(('0'.code + (ch.code - 0x2080)).toChar())
            else append(ch)
        }
    }

    private fun applyRules(input: String, rules: List<Pair<Regex, String>>): String {
        var s = input
        for ((re, rep) in rules) s = re.replace(s, rep)
        return s
    }

    companion object {
        const val MAX_PASSAGE_PHONEMES = 330
        const val PASSAGE_PAUSE_SECONDS = 0.2

        private const val LETTERS_VOCAB = "\u0000abcdefghijklmnopqrstuvwxyz'"
        private const val SENTENCE_END = ".!?\u2026"
        private const val QUOTE_CLOSERS = "\"'\u201d\u2019)]"

        /** Groups neighboring same-language sentences up to [MAX_PASSAGE_PHONEMES]; keeps English separate. */
        fun groupPassages(sentences: List<Passage>): List<Passage> {
            val out = mutableListOf<Passage>()
            for (s in sentences) {
                val last = out.lastOrNull()
                if (last != null && last.english == s.english && last.phonemes.length + 1 + s.phonemes.length <= MAX_PASSAGE_PHONEMES) {
                    out[out.lastIndex] = Passage("${last.phonemes} ${s.phonemes}", s.english)
                } else {
                    out += s
                }
            }
            return out
        }

        private val DIGIT = arrayOf("không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín")
        private val LETTER = mapOf(
            "a" to "a", "b" to "bê", "c" to "xê", "d" to "đê", "đ" to "đê", "e" to "e", "f" to "ép", "g" to "gờ",
            "h" to "hát", "i" to "i", "j" to "giây", "k" to "ca", "l" to "lờ", "m" to "mờ", "n" to "nờ", "o" to "ô",
            "p" to "phê", "q" to "qui", "r" to "rờ", "s" to "ét", "t" to "tê", "u" to "u", "v" to "vê", "w" to "vê kép",
            "x" to "ích", "y" to "y", "z" to "dét"
        )
        private val EN_LETTER = mapOf(
            'a' to "ˈeɪ", 'b' to "bˈiː", 'c' to "sˈiː", 'd' to "dˈiː", 'e' to "ˈiː", 'f' to "ˈɛf", 'g' to "dʒˈiː",
            'h' to "ˈeɪtʃ", 'i' to "ˈaɪ", 'j' to "dʒˈeɪ", 'k' to "kˈeɪ", 'l' to "ˈɛl", 'm' to "ˈɛm", 'n' to "ˈɛn",
            'o' to "ˈoʊ", 'p' to "pˈiː", 'q' to "kjˈuː", 'r' to "ˈɑːɹ", 's' to "ˈɛs", 't' to "tˈiː", 'u' to "jˈuː",
            'v' to "vˈiː", 'w' to "dˈʌbəljˌuː", 'x' to "ˈɛks", 'y' to "wˈaɪ", 'z' to "zˈiː"
        )
        private val UNIT = linkedMapOf(
            "km/h" to "ki lô mét trên giờ", "m/s" to "mét trên giây", "m/phút" to "mét trên phút",
            "mg/ml" to "mi li gam trên mi li lít", "mg/l" to "mi li gam trên lít", "g/l" to "gam trên lít",
            "mg/kg" to "mi li gam trên ki lô gam", "kg/m³" to "ki lô gam trên mét khối", "kg/m3" to "ki lô gam trên mét khối",
            "g/cm³" to "gam trên xen ti mét khối", "mmol/l" to "mi li mol trên lít", "cm/s" to "xen ti mét trên giây",
            "km/s" to "ki lô mét trên giây", "cm²" to "xen ti mét vuông", "cm2" to "xen ti mét vuông",
            "mm²" to "mi li mét vuông", "mm2" to "mi li mét vuông", "cm³" to "xen ti mét khối", "cm3" to "xen ti mét khối",
            "km²" to "ki lô mét vuông", "km2" to "ki lô mét vuông", "mbps" to "megabits per second",
            "kcal" to "ki lô ca lo", "kwh" to "ki lô oát giờ", "mhz" to "mê ga héc", "ghz" to "gi ga héc",
            "vnd" to "việt nam đồng", "vnđ" to "việt nam đồng", "usd" to "§usd", "eur" to "euro",
            "km" to "ki lô mét", "cm" to "xen ti mét", "mm" to "mi li mét", "dm" to "đề xi mét",
            "kg" to "ki lô gam", "mg" to "mi li gam", "ml" to "mi li lít", "ha" to "héc ta",
            "m²" to "mét vuông", "m2" to "mét vuông", "m³" to "mét khối", "m3" to "mét khối",
            "°c" to "độ xê", "°f" to "độ ép", "tr" to "triệu", "gb" to "gigabyte", "mb" to "megabyte",
            "kb" to "kilobyte", "tb" to "terabyte", "kv" to "ki lô vôn", "db" to "đề xi ben",
            "kw" to "ki lô oát", "hz" to "héc", "hp" to "mã lực",
            "%" to "phần trăm", "°" to "độ", "đ" to "đồng", "₫" to "đồng", "$" to "§usd", "€" to "euro",
            "¥" to "yên", "₹" to "ru pi", "₩" to "uôn", "฿" to "bạt", "£" to "bảng anh",
            "k" to "nghìn", "h" to "giờ", "p" to "phút", "s" to "giây", "v" to "vôn", "w" to "oát",
            "m" to "mét", "g" to "gam", "l" to "lít"
        )
        private val SPELL = mapOf("LAN" to "lan", "NLP" to "en eo pi", "OEM" to "âu i em", "UI" to "iu ai")
        private val SYMBOL = mapOf(
            "&" to " và ", "+" to " cộng ", "=" to " bằng ", "@" to " a còng ", "~" to " khoảng ",
            "≈" to " khoảng ", "≥" to " lớn hơn hoặc bằng ", "≤" to " nhỏ hơn hoặc bằng ",
            ">" to " lớn hơn ", "<" to " nhỏ hơn ", "×" to " nhân ", "÷" to " chia ",
            "²" to " bình phương", "#" to " thăng ", "%" to " phần trăm ", "±" to " cộng trừ "
        )
        private val ROMAN = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
        private val VI_FRACTION = mapOf("½" to "một phần hai", "⅓" to "một phần ba", "⅔" to "hai phần ba", "¼" to "một phần tư", "¾" to "ba phần tư", "⅛" to "một phần tám")
        private val EN_ONES = arrayOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        private val EN_TENS = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        private val EN_ORD = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")
        private val EN_TITLE = mapOf("Mr" to "mister", "Mrs" to "missus", "Ms" to "miss", "Dr" to "doctor", "Prof" to "professor", "Capt" to "captain", "Lt" to "lieutenant", "Sgt" to "sergeant", "St" to "saint", "vs" to "versus", "Jr" to "junior", "Sr" to "senior")
        private val EN_SHORT = mapOf("rm" to "room", "approx" to "approximately", "dept" to "department", "ave" to "avenue", "blvd" to "boulevard", "rd" to "road", "ln" to "lane", "govt" to "government")
        private val EN_SHORT_MID = mapOf("max" to "maximum", "min" to "minimum", "est" to "estimated", "ref" to "reference", "vol" to "volume", "tel" to "telephone", "ext" to "extension", "fig" to "figure", "incl" to "including", "avg" to "average", "qty" to "quantity", "misc" to "miscellaneous", "etc" to "et cetera", "vs" to "versus", "fl" to "floor", "inc" to "incorporated", "ltd" to "limited", "corp" to "corporation")
        private val EN_NAME = mapOf("Mt" to "Mount", "Ft" to "Fort", "Rev" to "Reverend", "Gov" to "Governor", "Sen" to "Senator", "Gen" to "General", "Pres" to "President")
        private val EN_DAY = mapOf("Mon" to "Monday", "Tue" to "Tuesday", "Tues" to "Tuesday", "Wed" to "Wednesday", "Thu" to "Thursday", "Thur" to "Thursday", "Thurs" to "Thursday", "Fri" to "Friday")
        private val EN_FILE = mapOf("pdf" to "§pdf", "png" to "§png", "jpg" to "jay peg", "jpeg" to "jay peg", "gif" to "gif", "zip" to "zip", "txt" to "text", "csv" to "§csv", "docx" to "dock §x", "doc" to "dock", "xlsx" to "§xlsx", "xls" to "§xls", "pptx" to "§pptx", "exe" to "§exe", "mp3" to "§mp three", "mp4" to "§mp four", "wav" to "wave", "html" to "§html", "json" to "jason", "xml" to "§xml", "js" to "§js", "py" to "§py", "conf" to "conf", "md" to "§md")
        private val EN_UNIT = linkedMapOf(
            "km/h" to "kilometer per hour", "mph" to "mile per hour", "m/s" to "meter per second",
            "mbps" to "megabit per second", "gbps" to "gigabit per second", "kwh" to "kilowatt hour",
            "wh" to "watt hour", "mah" to "milliamp hour", "ghz" to "gigahertz", "mhz" to "megahertz",
            "hz" to "hertz", "km" to "kilometer", "cm" to "centimeter", "mm" to "millimeter",
            "kg" to "kilogram", "mg" to "milligram", "ml" to "milliliter", "gb" to "gigabyte",
            "mb" to "megabyte", "kb" to "kilobyte", "tb" to "terabyte", "kw" to "kilowatt",
            "mw" to "megawatt", "gw" to "gigawatt", "ms" to "millisecond", "hrs" to "hour",
            "hr" to "hour", "min" to "minute", "sec" to "second", "lbs" to "pound", "lb" to "pound",
            "ft" to "foot", "oz" to "ounce", "yd" to "yard", "mi" to "mile", "ha" to "hectare",
            "db" to "decibel", "hp" to "horsepower", "rpm" to "revolution per minute", "fps" to "frame per second",
            "m²" to "square meter", "m2" to "square meter", "km²" to "square kilometer", "km2" to "square kilometer",
            "cm²" to "square centimeter", "cm2" to "square centimeter", "m³" to "cubic meter", "m3" to "cubic meter",
            "cm³" to "cubic centimeter", "cm3" to "cubic centimeter",
            "°c" to "degree celsius", "°f" to "degree fahrenheit", "°" to "degree", "%" to "percent",
            "m" to "meter", "g" to "gram", "l" to "liter", "h" to "hour", "w" to "watt", "v" to "volt"
        )
        private val EN_SYMBOL = mapOf(
            "&" to " and ", "+" to " plus ", "=" to " equals ", "@" to " at ", "~" to " about ",
            "≈" to " about ", ">" to " greater than ", "<" to " less than ", "×" to " times ",
            "÷" to " divided by ", "#" to " number ", "%" to " percent ", "/" to " slash ",
            "±" to " plus or minus ", "≥" to " greater than or equal to ", "≤" to " less than or equal to ",
            "²" to " squared ", "³" to " cubed "
        )
        private val EN_ALONE = setOf("arrival", "arrives", "balance", "departs", "departure", "due", "gate", "noted", "open", "paid", "ready", "room", "score", "yes")
        private val EN_SMALL = setOf("in", "on", "at", "to", "of", "is", "it", "be", "we", "he", "me", "my", "by", "do", "go", "if", "no", "or", "so", "up", "us", "an", "as", "am", "the", "and", "not", "you", "all", "new", "now", "for", "but", "are", "was", "has", "had", "can", "get", "out", "see", "who", "why", "how", "yes", "oh", "ok", "pin")
        private val MONTHS = arrayOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        private val NON_BREAK_ABBREVS = setOf("Mr", "Mrs", "Ms", "Dr", "Prof", "Gen", "Capt", "Lt", "Sgt", "St", "vs", "TP", "GS", "PGS", "TS", "Th.S", "ThS", "BS", "Q", "P", "Stt")
        private val NON_BREAK_ABBREVS_LOWER = setOf("mr", "mrs", "ms", "dr", "prof", "gen", "capt", "lt", "sgt", "st", "vs", "tp", "gs", "pgs", "ts", "ths", "bs", "q", "p", "stt", "v.v", "tp.hcm")

        private val VI_ABBR = listOf(
            Regex("""\bTP\.?\s*HCM\b""", RegexOption.IGNORE_CASE) to "thành phố hồ chí minh",
            Regex("""\bTP\.\s*(?=\p{Lu})""") to "thành phố ",
            Regex("""\bTPHCM\b""") to "thành phố hồ chí minh",
            Regex("""\bv\.v\.?""", RegexOption.IGNORE_CASE) to "vân vân",
            Regex("""\bGS\.\s*TS\.?""") to "giáo sư tiến sĩ ",
            Regex("""\bPGS\.\s*TS\.?""") to "phó giáo sư tiến sĩ ",
            Regex("""\bTh\.?S\b\.?""") to "thạc sĩ",
            Regex("""\bTS\.\s*(?=\p{Lu})""") to "tiến sĩ ",
            Regex("""\bBS\.\s*(?=\p{Lu})""") to "bác sĩ ",
            Regex("""\bQ\.\s*(?=\d)""") to "quận ",
            Regex("""\bP\.\s*(?=\d)""") to "phường ",
            Regex("""\bSĐT\b""") to "số điện thoại",
            Regex("""\bzalo\b""", RegexOption.IGNORE_CASE) to "da lô",
            Regex("""(?<=\p{Ll})(?=\p{Lu})""") to " ",
            Regex("""(nghìn|ngàn|triệu|tỷ|tỉ)\s?(?:\$|usd\b)""", RegexOption.IGNORE_CASE) to "$1 đô la",
            Regex("""(nghìn|ngàn|triệu|tỷ|tỉ)\s?(?:₫|đ(?!\p{L})|vnđ\b|vnd\b)""", RegexOption.IGNORE_CASE) to "$1 đồng"
        )
        private val VI_RULES = listOf(
            Regex("""(?<!\p{L})([Qq]uý) ([IVX]+|\d)/((?:19|20)\d\d)(?!\d)""") to "$1 $2 năm $3",
            Regex("""(\d)\s?o\s?C(?!\p{L})""") to "$1°C",
            Regex("""\bNa\s?Cl\b""") to "nờ a xê lờ",
            Regex("""NĐ-CP(?!\p{L})""") to "nghị định chính phủ",
            Regex("""QĐ-T\s?Tg(?!\p{L})""") to "quyết định thủ tướng",
            Regex("""TT-(?=\p{Lu}{2})""") to "thông tư ",
            Regex("""NQ-(?=\p{Lu}{2})""") to "nghị quyết ",
            Regex("""(?<!\p{L})([Nn]gày) (\d{1,2})\s?[-\u2013]\s?(?=\d{1,2}/\d{1,2}(?!\d))""") to "$1 $2 đến ",
            Regex("""(?<![\d/.,])(3[01]|[12]\d|0?[1-9])/(1[0-2]|0?[1-9])\s?[-\u2013]\s?(3[01]|[12]\d|0?[1-9])/(1[0-2]|0?[1-9])(?![\d/]|[.,]\d)""") to "$1 tháng $2 đến $3 tháng $4",
            Regex("""(?<!\p{L})([Qq]uốc khánh|[Dd]ịp|[Đđ]ường|[Nn]ghỉ lễ|[Nn]ghỉ|[Kk]ỷ niệm|[Hh]ôm) (3[01]|[12]\d|0?[1-9])/(1[0-2]|0?[1-9])(?![\d/]|[.,]\d)""") to "$1 $2 tháng $3",
            Regex("""(?<!\p{L})([Tt]hứ) 1(?![\d/.,:]*\d)""") to "$1 nhất",
            Regex("""(?<!\p{L})([Tt]hứ) 4(?![\d/.,:]*\d)""") to "$1 tư",
            Regex("""(?<!\p{L})([Tt]háng \d{1,2}) ((?:19|20)\d\d)(?!\d)""") to "$1 năm $2",
            Regex("""(\d)tr(\d)(?![\p{L}\d])""") to "$1 triệu $2 trăm nghìn",
            Regex("""(\d)tr(\d{3})(?![\p{L}\d])""") to "$1 triệu $2 nghìn",
            Regex("""(nghìn|triệu|tỷ) (?:VND|VNĐ|vnd|vnđ)(?!\p{L})""") to "$1 đồng",
            Regex("""(?<![\d.,:])0(\d)(?=\s?h(?![\p{L}\d]))""") to "$1",
            Regex("""(\d:\d\d):00(?!\d)""") to "$1",
            Regex("""(?<![\d.,])0?(\d{1,2})p0?(\d{1,2})s(?![\p{L}\d])""") to "$1 phút $2 giây",
            Regex("""(\d)\s?oC(?!\p{L})""") to "$1°C",
            Regex("""(\d)\s?°\s?K(?!\p{L})""") to "$1 độ ca",
            Regex("""(\d|\d\s?[cmk]?m)\s?[x×]\s?(?=\d)""") to "$1 nhân ",
            Regex("""\(\+(\d{1,3})\)\s?""") to "+$1 ",
            Regex("""#(?=\p{L})""") to "hashtag ",
            Regex("""√\s?""") to "căn bậc hai của ",
            Regex("""π""") to " pi ",
            Regex("""≠""") to " khác ",
            Regex("""∞""") to " vô cực "
        )
        private val EN_RULES = listOf(
            Regex("""(\d\.\d+)\s?s\b""") to "$1 seconds",
            Regex("""\bSARS-?\s?Co\s?V-?(?=\d)""") to "sars cov ",
            Regex("""°\s?N(?![A-Za-z])""") to "° north",
            Regex("""°\s?S(?![A-Za-z])""") to "° south",
            Regex("""°\s?E(?![A-Za-z])""") to "° east",
            Regex("""°\s?W(?![A-Za-z])""") to "° west",
            Regex("""\bv(?=\d+\.\d)""") to "version ",
            Regex("""√\s?""") to "square root of ",
            Regex("""π""") to " pi ",
            Regex("""≠""") to " is not equal to ",
            Regex("""∞""") to " infinity ",
            Regex("""\b12:00 noon\b""") to "12 noon",
            Regex("""(\d:\d\d):00(?!\d)""") to "$1",
            Regex("""& Co\b\.?""") to "and Company",
            Regex("""\bApt\b\.?(?=\s?#?\d)""") to "Apartment",
            Regex("""\bBldg\b\.?(?=\s?#?\d)""") to "Building",
            Regex("""\bRm\b\.?(?=\s?#?\d)""") to "Room",
            Regex("""\bSte\b\.?(?=\s?#?\d)""") to "Suite",
            Regex("""\bNa\s?Cl\b""") to "§nacl",
            Regex("""\bHCl\b""") to "§hcl",
            Regex("""\bNa\s?OH\b""") to "§naoh"
        )

        private val NUM_PAT = """\d+(?:\.\d{3})+(?:,\d+)?(?!\d)|\d+(?:,\d{3}){2,}(?!\d)|\d+,000(?!\d)|\d+[.,]\d+|\d+"""
        private val EN_NUM_PAT = """\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+\.\d+|\d+"""
        private val VI_ROMAN_KW = """[Tt]hế kỷ|[Tt]hế kỉ|[Cc]hương|[Pp]hần|[Tt]ập|[Kk]hóa|[Hh]ạng|[Cc]ấp|[Qq]uý|[Kk]ỳ|[Kk]ì|[Ll]ần|[Vv]ua|[Đđ]ời|[Ll]oại|[Đđ]iều|[Kk]hoản|[Đđ]oạn|[Pp]hụ lục|[Tt]hứ|[Mm]ục"""
        private val IS_ROMAN = """(?=[IVXLCDM])M{0,3}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})"""

        private val HAS_ALNUM = Regex("""[\p{L}\d]""")
        private val HAS_NON_PUNCT = Regex("""[^\s,.?!;:]""")
        private val WORD_ONLY_RE = Regex("""[\p{L}\p{M}]+(?:'\p{L}+)*""")
        private val TOKEN_RE = Regex("""§[a-z]+|[\p{L}\p{M}]+(?:'\p{L}+)*|[,.?!;:]""")
        private val CAMEL_SPLIT_RE = Regex("""(?<=\p{Ll})(?=\p{Lu})""")
        private val VI_MARK_RE = Regex("""[\u0300\u0301\u0302\u0303\u0306\u0309\u031b\u0323đĐ]""")
        private val COMBINING_MARKS_RE = Regex("""\p{M}""")
        private val EN_SOUND_RE = Regex("""[æɚɑʌʒθðɾɡʊᵻɐd]|(?<!t)ʃ|[iuɔɜ]ː|aɪ|eɪ|ɔɪ|(?<!ə)ɪ""")
        private val EN_ED_RE = Regex("""^[a-z]{3,}ed$""")
        private val SYLLABLE_RE = Regex("""^(ngh|ng|nh|ch|gh|gi|kh|ph|qu|th|tr|[bcdđghklmnprstvx])?[aeiouy]{1,3}(ch|nh|ng|[cmnpt])?$""")
        private val ASCII_ALPHA_RE = Regex("""^[a-z]+$""")
        private val ASCII_FOUR_PLUS_RE = Regex("""^[a-z]{4,}$""")
        private val ASCII_VI_CAPS_RE = Regex("""^[A-ZĐ]+$""")
        private val ASCII_UPPER_RE = Regex("""^[A-Z]+$""")
        private val OOV_PLAIN_RE = Regex("""^[a-z']{2,30}$""")
        private val OOV_VI_KEY_RE = Regex("""^[a-z]{4,}$""")
        private val SIBILANT_END_RE = Regex("""(?:[szʃʒ])$""")
        private val VOICELESS_END_RE = Regex("""[ptkfθ]$""")
        private val ZERO_WIDTH_RE = Regex("""[\u200b-\u200d\ufeff]""")
        private val LINE_BREAK_RE = Regex("""[\r\n]+""")
        private val HTTP_RE = Regex("""https?://\S*""", RegexOption.IGNORE_CASE)
        private val MV_RE = Regex("""(?<=\d)\s?mV(?!\p{L})""")
        private val MA_RE = Regex("""(?<=\d)\s?mA(?!\p{L})""")
        private val MAH_RE = Regex("""(?<=\d)\s?mAh\b""")
        private val FILE_RE = Regex("""([\w@/-]*\w)\.(pdf|png|jpg|jpeg|gif|zip|txt|csv|docx|doc|xlsx|xls|pptx|exe|mp3|mp4|wav|html|json|xml|js|py|conf|md)(?![\w/])""", RegexOption.IGNORE_CASE)
        private val EMAIL_RE = Regex("""\b[\w.+-]+@[\w-]+(\.[\w-]+)+""")
        private val URL_RE = Regex("""\b(?:[a-z0-9-]+\.)+(?:com|vn|org|net|io|edu|gov|co)\b(/[\w/.-]*)?""", RegexOption.IGNORE_CASE)
        private val EN_DOMAIN_RE = Regex("""\b(?:[\w.+-]+@)?(?:[a-z0-9-]+\.)+(?:com|vn|org|net|io|edu|gov|co|ai|dev|sh|app|uk|info|xyz|ly|tv|eu)\b(?:/[\w/.-]*)?""", RegexOption.IGNORE_CASE)
        private val WWW_PREFIX_RE = Regex("""^www\.""", RegexOption.IGNORE_CASE)
        private val UNDERSCORE_PLUS_DASH_RE = Regex("""[_+-]""")
        private val FORMULA_RE = Regex("""(?<![\w§-])(?=[A-Za-z]*\d)(?:(?:He|Li|Be|Ne|Na|Mg|Al|Si|Cl|Ca|Fe|Cu|Zn|Br|Ag|Au|Hg|Pb|Mn|Cr|Ni|Ti|Ba|Sn|H|B|C|N|O|F|P|S|K|I)\d{0,2}){2,}(?![\w-])""")
        private val FORMULA_PART_RE = Regex("""[A-Za-z]|\d+""")
        private val VIETTINY_NAME_RE = Regex("""\bviet\s?tiny(([\s-]?tts)\b|\b)""", RegexOption.IGNORE_CASE)
        private val HYPHEN_TTS_RE = Regex("""(?<=\p{L})-tts\b""", RegexOption.IGNORE_CASE)
        private val SPACE_TTS_RE = Regex("""([^\s.!?:]\s+)(\p{Lu}\p{L}*\p{Ll}) TTS\b""")
        private val VI_SPELL_RE = Regex("""\b(?:LAN|NLP|OEM|UI)\b""")
        private val VN_FLIGHT_RE = Regex("""\bVN-?(?=\d)""")
        private val PRICE_RE = Regex("""(đ|₫|k|K|\$|€|VND|VNĐ|đồng|nghìn|ngàn|triệu|tr|USD)/(kg|g|h|giờ|km|m²|m2|lít|l|người|tháng|ngày|năm|tuần|đêm|cái|chiếc|hộp|ly|suất|lượt|buổi|khóa|tiếng|phút|gói|chai|con|cuốn|vé|phần|bộ|đôi|căn|phòng)(?!\p{L})""")
        private val NUMERAL_UP_RE = Regex("""(?<!\p{L})($VI_ROMAN_KW)\s+($IS_ROMAN)(?![\p{L}\d])""")
        private val NUMERAL_LOW_RE = Regex("""(?<!\p{L})($VI_ROMAN_KW)\s+(?!(?:vi|xi)(?!\p{L}))([ivx]{2,})(?![\p{L}\d])""")
        private val VI_YEAR_ROMAN_RE = Regex("""(?<!\p{L})([Nn]ăm) (M[MDCLXVI]*)(?![\p{L}\d])""")
        private val VI_FRAC_UNIT_RE = Regex("""(?<![\d/.,])(?<!\d )([1-9])/([2-9]|10)\s?(kg|g|m|l|cm|km|lít|tấn|cốc|chén|muỗng|thìa|gói|quả|trái|ổ|ly|giờ|tiếng)(?!\p{L})""")
        private val VI_MIXED_FRAC_RE = Regex("""(?<![\d/.,])(\d+) ([1-9])/([2-9])(?![\d/])""")
        private val VI_DATE_DASH_RE = Regex("""(?<!\p{L})([Nn]gày|[Mm]ùng) (\d{1,2})-(\d{1,2})(?![\d/-])""")
        private val VI_CODE_SECRET_RE = Regex("""(?<!\p{L})((?:OTP|PIN|[Mm]ã|[Mm]ật khẩu|STK|[Tt]ài khoản|CCCD|CMND)(?: số)?(?: là|:)? ?)(\d{4,})(?![.,-]?\d)""")
        private val HALF_SUFFIX_RE = Regex("""(\d)\s?½""")
        private val UNICODE_FRAC_RE = Regex("""(\d+)?\s?([½⅓⅔¼¾⅛])""")
        private val VI_RATIO_RANGE_RE = Regex("""(?<!\d)(\d{1,2}(?::\d\d|\s?h(?:\d\d)?))\s?[-\u2013\u2014]\s?(?=\d{1,2}(?::\d\d|\s?h))""")
        private val VI_SCORE_RE = Regex("""(?<!\p{L})([Tt][ỉỷ] số(?: là)?|[Tt]hắng|[Tt]hua|[Hh]òa)\s+(\d{1,2})\s?[-\u2013]\s?(?=\d{1,2}(?!\d))""")
        private val GENERIC_G_RE = Regex("""\b([2-6])G\b""")
        private val ALPHANUM_CODE_RE = Regex("""(?<![\p{L}\w§-])(?=[A-Z\d-]*[A-Z])(?=[A-Z\d-]*\d)[A-Z\d]+(?:-[A-Z\d]+)+(?![\p{L}\w-]|[.,]\d)""")
        private val CODE_PART_RE = Regex("""[A-Z]+|\d+""")
        private val YEAR_OR_SHORT_RE = Regex("""^(?:19|20)\d\d$|^[1-9]\d?$|^[1-9]\d*00$""")
        private val VERSION_RE = Regex("""(?<![\d.,])\d+(?:\.\d+){2,}(?![\d,]*\d)""")
        private val THOUSANDS_DOT_RE = Regex("""^\d{1,3}(?:\.\d{3})+$""")
        private val FULL_DOT_DATE_RE = Regex("""^\d{1,2}\.\d{1,2}\.\d{4}$""")
        private val HASH_NUM_RE = Regex("""#(\d+(?:-\d+)*)(?!\d)""")
        private val PHONE_GROUP_RE = Regex("""(?<![\d.,$€£:/-])\+?\d+(?: \d+)+(?![.,:/-]?\d|\s?%)""")
        private val NUMERAL_GEN_RE = Regex("""\b([Cc]hiến|[Gg]iai đoạn|[Vv]ùng|[Nn]hóm|[Mm]ục) ([IVX]+)(?![\p{L}\d])""")
        private val VI_DATE_FULL_RE = Regex("""(ngày\s+)?\b(\d{1,2})([/.-])(\d{1,2})\3(\d{4})\b""", RegexOption.IGNORE_CASE)
        private val VI_DATE_ISO_RE = Regex("""(ngày\s+)?\b(\d{4})-(\d{1,2})-(\d{1,2})\b""", RegexOption.IGNORE_CASE)
        private val VI_MONTH_YEAR_RE = Regex("""(tháng\s+|quý\s+)?(?<![\d/])(\d{1,2})/(\d{4})\b""", RegexOption.IGNORE_CASE)
        private val VI_DATE_SHORT_RE = Regex("""((?:ngày|mùng|hôm nay|hôm qua|ngày mai|sáng|trưa|chiều|tối|đêm|lễ|từ|đến|trước|sau|chủ nhật),?\s+|\()?(?<![\d/.,])(\d{1,2})/(\d{1,2})(?![\d/])""", RegexOption.IGNORE_CASE)
        private val TIME_COLON_RE = Regex("""\b(\d{1,2}):(\d{2})(?::(\d{2}))?\b""")
        private val VI_TIME_H_RE = Regex("""\b(\d{1,2})\s?[hg](\d{2})(?:\s?(?:p|ph|phút))?(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private val DOTTED_ACRONYM_RE = Regex("""(?<![\p{L}.])(?:\p{Lu}\.){2,}\p{Lu}?(?!\p{L})""")
        private val DASHED_PHONE_RE = Regex("""(?<![\d.,])\d+(?:-\d+){2,}(?![.,]?\d)""")
        private val CURRENCY_PREFIX_RE = Regex("""([$€£])\s?($NUM_PAT)(\s?(?:nghìn|ngàn|triệu|tỷ|tỉ))?""")
        private val HEIGHT_RE = Regex("""\b(\d)m(\d{1,2})\b(?!\s?[²2])""")
        private val VI_PHONE_RE = Regex("""(?<![\d.])(0\d{2,3})[ .-](\d{3})[ .-](\d{3,4})(?!\.?\d)""")
        private val MINUS_EQ_RE = Regex("""(\d)\s[-\u2212]\s(?=\d[\d.,]*\s?=)""")
        private val VI_RANGE_RE = Regex("""(\d(?:[\d.,]*\d)?\s?(?:%|h|k|km|kg|g|m|cm|đ|tr|triệu|tỷ)?)\s?[-\u2013\u2014]\s?(?=\d)""")
        private val NEGATIVE_NUM_RE = Regex("""(^|[\s(])[-\u2212](?=\d)""")
        private val PLUS_PHONE_RE = Regex("""\+(?=\d{8})""")
        private val VI_UNIT_NUM_RE = Regex("""($NUM_PAT)(\s?)(${UNIT.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})(?![\p{L}\d²³])""", RegexOption.IGNORE_CASE)
        private val VI_ROMAN_AFTER_KW_RE = Regex("""(?<!\p{L})($VI_ROMAN_KW)\s+([IVXL]+)(?!\p{L})""")
        private val LETTER_DIGIT_BOUNDARY_RE = Regex("""(?<=\p{L})(?=\d)|(?<=\d)(?=\p{L})""")
        private val VI_NUM_RE = Regex(NUM_PAT)
        private val SLASH_BETWEEN_LETTERS_RE = Regex("""(?<=\p{L})/(?=\p{L})""")
        private val TIMES_X_RE = Regex("""[ \t]x[ \t](?=(?:một|hai|ba|bốn|năm|sáu|bảy|tám|chín|mười)\b)""")
        private val STAR_UNDERSCORE_RE = Regex("""\*+|_+""")
        private val SYMBOL_REPLACE_RE = Regex("""[&+=@~≈≥≤><×÷²#%±]""")
        private val EN_SYMBOL_REPLACE_RE = Regex("""[&+=@~≈><×÷#%/±≥≤²³]""")
        private val SPACED_DASH_RE = Regex("""\s[-\u2013\u2014]+\s""")
        private val LONE_APOS_RE = Regex("""(?<!\p{L})'|'(?!\p{L})""")
        private val ELLIPSIS_RE = Regex("""\u2026|\.{2,}""")
        private val BRACKET_PUNCT_RE = Regex("""[()\[\]{}]""")
        private val KEEP_VI_CHARS_RE = Regex("""[^\p{L}\p{M}\s,.?!;:§']""")
        private val SHOUT_RE = Regex("""\p{Lu}{2,}\s+\p{Lu}{2,}""")
        private val CAPS_WORD_RE = Regex("""(?<![\p{L}§])\p{Lu}{2,}(?!\p{L})""")
        private val CAPS_WORD_EN_RE = Regex("""(?<![\p{L}§'])\p{Lu}{2,}(?![\p{L}'])""")
        private val LONE_CONSONANT_RE = Regex("""(?<![\p{L}§'])[bcdfghjklmnpqrstvwxzđ](?![\p{L}'])""")
        private val LONE_EN_CONSONANT_RE = Regex("""(?<![\p{L}§'])[b-hj-z](?![\p{L}'])""")

        private val REF_NO_RE = Regex("""\b[Rr]ef\.\s?no\b\.?""")
        private val NO_NUM_RE = Regex("""\b([Nn])o(s?)\.\s?(?=\d)""")
        private val EG_RE = Regex("""\be\.g\.,?""", RegexOption.IGNORE_CASE)
        private val IE_RE = Regex("""\bi\.e\.,?""", RegexOption.IGNORE_CASE)
        private val ETC_RE = Regex("""\betc\b\.?""", RegexOption.IGNORE_CASE)
        private val SHORT_RE = Regex("""\b(rm|approx|dept|ave|blvd|rd|ln|govt)\.(?=\s+[\p{Ll}\d])""", RegexOption.IGNORE_CASE)
        private val SHORT_MID_RE = Regex("""\b(max|min|est|ref|vol|tel|ext|fig|incl|avg|qty|misc|etc|vs|fl|inc|ltd|corp)\.(?=\s+[\p{Ll}\d])""", RegexOption.IGNORE_CASE)
        private val EN_NAME_RE = Regex("""\b(Mt|Ft|Rev|Gov|Sen|Gen|Pres)\.\s+(?=[A-Z][a-z])""")
        private val EN_DAY_RE = Regex("""\b(Mon|Tue|Tues|Wed|Thu|Thur|Thurs|Fri)\.(\s+[\p{Ll}\d]|,|\s*$)""")
        private val EN_MONTH_RE = Regex("""\b(Jan|Feb|Mar|Apr|Aug|Sept?|Oct|Nov|Dec)\b\.?\s+(?=\d)""")
        private val EN_AMPM_RE = Regex("""(?<=\d)\s?([ap])(\.?)m\b(\.?)""", RegexOption.IGNORE_CASE)
        private val EN_TITLE_RE = Regex("""\b(Mrs?|Ms|Dr|Prof|Capt|Lt|Sgt|St|vs|Jr|Sr)\b\.?""")
        private val EN_DATE_ISO_RE = Regex("""\b(\d{4})-(\d{2})-(\d{2})\b""")
        private val EN_TIME_RE = Regex("""\b(\d{1,2}):(\d{2})(?::(\d{2}))?(?!\d)(\s?§[ap]m)?""")
        private val EN_ORDINAL_RE = Regex("""\b(\d+)(?:st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)
        private val EN_CURRENCY_RE = Regex("""([$€£])\s?($EN_NUM_PAT)(?:\s?(thousand|million|billion|trillion|k|m|bn|b)\b)?""", RegexOption.IGNORE_CASE)
        private val HALF_RE = Regex("""\b1/2\b""")
        private val QUARTER_RE = Regex("""\b1/4\b""")
        private val THREE_QUARTER_RE = Regex("""\b3/4\b""")
        private val EN_RANGE_RE = Regex("""(\d)\s?[-\u2013\u2014]\s?(?=\d)""")
        private val EN_UNIT_NUM_RE = Regex("""(?<![\d.,])($EN_NUM_PAT)\s?(${EN_UNIT.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private val EN_YEAR_RE = Regex("""(?<![\d.,])(1[1-9]\d\d|20\d\d)(?!\d|[.,]\d)""")
        private val EN_NUM_RE = Regex(EN_NUM_PAT)

        private val THOUSANDS_VI_RE = Regex("""^\d+(\.\d{3})+(,\d+)?$""")
        private val LEADING_ZERO_RE = Regex("""^0\d""")
        private val THOUSANDS_EN_RE = Regex("""^\d+(,\d{3}){2,}$""")
        private val THOUSAND_SIMPLE_RE = Regex("""^[1-9]\d*,000$""")
        private val DECIMAL_RE = Regex("""^(\d+)([.,])(\d+)$""")
        private val MULTI_SPACE_RE = Regex("""\s+""")
        private val SPACE_BEFORE_PUNCT_RE = Regex("""\s+([,.?!;:])""")
        private val SPACE_AFTER_PUNCT_RE = Regex("""([,.?!;:])(?=[^\s,.?!;:])""")
        private val DUP_PUNCT_RE = Regex("""([,.?!;:])(?:\s*[,.?!;:])+""")
        private val TRIM_PUNCT_RE = Regex("""^[\s,.?!;:]+|[\s,;]+$""")
        private val LAST_WORD_RE = Regex("""\w+$""")

        private fun roman(s: String): Int {
            var total = 0
            for (i in s.indices) {
                val v = ROMAN[s[i]] ?: 0
                val next = ROMAN[s.getOrNull(i + 1)] ?: 0
                total += if (v < next) -v else v
            }
            return total
        }

        private fun okDate(d: Int, m: Int): Boolean = d in 1..31 && m in 1..12

        private fun digitsVi(s: String): String = s.map { DIGIT[it - '0'] }.joinToString(" ")

        private fun below1000Vi(n: Int, full: Boolean): String {
            val h = n / 100
            val t = (n / 10) % 10
            val u = n % 10
            val out = mutableListOf<String>()
            if (h > 0 || full) {
                out += DIGIT[h]
                out += "trăm"
            }
            when {
                t > 1 -> {
                    out += DIGIT[t]
                    out += "mươi"
                }
                t == 1 -> out += "mười"
                u > 0 && (h > 0 || full) -> out += "lẻ"
            }
            if (u > 0) {
                out += when {
                    u == 1 && t > 1 -> "mốt"
                    u == 5 && t > 0 -> "lăm"
                    else -> DIGIT[u]
                }
            }
            return out.joinToString(" ")
        }

        fun integerVi(s: String): String {
            if (s.length > 15) return digitsVi(s)
            var n = s.toLongOrNull() ?: return digitsVi(s)
            if (n == 0L) return DIGIT[0]
            val names = arrayOf("", "nghìn", "triệu", "tỷ", "nghìn tỷ")
            val groups = mutableListOf<Int>()
            while (n > 0L) {
                groups += (n % 1000L).toInt()
                n /= 1000L
            }
            val out = mutableListOf<String>()
            for (i in groups.indices.reversed()) {
                if (groups[i] > 0) {
                    out += below1000Vi(groups[i], i < groups.lastIndex)
                    if (names[i].isNotEmpty()) out += names[i]
                }
            }
            return out.joinToString(" ")
        }

        private fun plainVi(s: String): String =
            if ((s.length > 1 && s[0] == '0') || (s.length > 6 && !s.endsWith("000"))) digitsVi(s) else integerVi(s)

        private fun numberVi(s: String): String {
            if (THOUSANDS_VI_RE.matches(s) && !LEADING_ZERO_RE.containsMatchIn(s)) {
                val parts = s.split(',')
                val intPart = integerVi(parts[0].replace(".", ""))
                return if (parts.size > 1) "$intPart phẩy ${digitsVi(parts[1])}" else intPart
            }
            if (THOUSANDS_EN_RE.matches(s) || THOUSAND_SIMPLE_RE.matches(s)) {
                return integerVi(s.replace(",", ""))
            }
            DECIMAL_RE.matchEntire(s)?.let { m ->
                val sep = if (m.groupValues[2] == ",") "phẩy" else "chấm"
                return "${plainVi(m.groupValues[1])} $sep ${digitsVi(m.groupValues[3])}"
            }
            return if ('.' in s) digitsVi(s.replace(".", "")) else plainVi(s)
        }

        private fun enDigits(s: String): String = s.map { EN_ONES[it - '0'] }.joinToString(" ")

        fun enInteger(s: String): String {
            if (s.length > 15) return enDigits(s)
            var n = s.toLongOrNull() ?: return enDigits(s)
            if (n == 0L) return "zero"
            val names = arrayOf("", "thousand", "million", "billion", "trillion")
            val groups = mutableListOf<Int>()
            while (n > 0L) {
                groups += (n % 1000L).toInt()
                n /= 1000L
            }
            val out = mutableListOf<String>()
            for (i in groups.indices.reversed()) {
                val g = groups[i]
                if (g == 0) continue
                val h = g / 100
                val r = g % 100
                if (h > 0) {
                    out += EN_ONES[h]
                    out += "hundred"
                }
                if (r >= 20) out += EN_TENS[r / 10]
                if (r > 0 && (r < 20 || r % 10 > 0)) out += EN_ONES[if (r < 20) r else r % 10]
                if (names[i].isNotEmpty()) out += names[i]
            }
            return out.joinToString(" ")
        }

        private fun enOrdinal(s: String): String =
            LAST_WORD_RE.replace(enInteger(s)) { m ->
                val w = m.value
                EN_ORD[w] ?: if (w.endsWith('y')) "${w.dropLast(1)}ieth" else "${w}th"
            }

        private fun enYear(s: String): String {
            val a = s.substring(0, 2).toInt()
            val b = s.substring(2).toInt()
            if (a == 20 && b < 10) return enInteger(s)
            val tail = when {
                b == 0 -> "hundred"
                b < 10 -> "oh ${EN_ONES[b]}"
                else -> enInteger(b.toString())
            }
            return "${enInteger(a.toString())} $tail"
        }

        private fun enPlural(w: String): String = when {
            w.endsWith("foot") -> w.removeSuffix("foot") + "feet"
            w.endsWith("hertz") || w.endsWith("percent") || w.endsWith("horsepower") -> w
            " per " in w -> w
            ' ' in w.removePrefix("degree ") -> "${w}s"
            else -> w.replaceFirst(" ", "s ").let { if (it == w) "${w}s" else it }
        }

        private fun enNumber(s: String): String {
            val parts = s.replace(",", "").split('.')
            val a = parts[0]
            val intPart = if ((a.length > 1 && a[0] == '0') || (a.length > 6 && s == a)) enDigits(a) else enInteger(a)
            return if (parts.size > 1) "$intPart point ${enDigits(parts[1])}" else intPart
        }

        private fun tidyPunctuation(input: String): String {
            var s = MULTI_SPACE_RE.replace(input, " ")
            s = SPACE_BEFORE_PUNCT_RE.replace(s, "$1")
            s = SPACE_AFTER_PUNCT_RE.replace(s, "$1 ")
            s = DUP_PUNCT_RE.replace(s) { m ->
                val x = m.value
                when {
                    '?' in x -> "?"
                    '!' in x -> "!"
                    '.' in x -> "."
                    ';' in x -> ";"
                    ':' in x -> ":"
                    else -> ","
                }
            }
            return TRIM_PUNCT_RE.replace(s, "")
        }
    }
}
