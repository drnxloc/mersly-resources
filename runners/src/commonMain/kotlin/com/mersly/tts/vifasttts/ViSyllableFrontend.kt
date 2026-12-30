package com.mersly.tts.vifasttts

import com.mersly.tts.TextNormalizer
import com.mersly.tts.defaultTextNormalizer
import com.mersly.tts.zerotts.ViNormalizer

/**
 * Pure-Kotlin port of the ViFastTts Vietnamese syllable frontend (`vocab_version: "vi-q25-v1"`).
 * Encodes text into `[onset, medial, nucleus, coda, tone, boundary, punctuation]` int64 ID tuples.
 */
class ViSyllableFrontend(
    private val normalizer: TextNormalizer = defaultTextNormalizer()
) {
    private val viNormalizer = ViNormalizer(emptyMap(), normalizer::nfc)

    /** Parses [text] into a list of 7-element ID arrays matching `vi-q25-v1`. */
    fun encode(text: String): List<IntArray> {
        val cleaned = preprocessText(text)
        if (cleaned.isEmpty()) return emptyList()
        val output = mutableListOf<SyllableEntry>()
        var pendingPunct = ""

        for (match in TOKEN_RE.findAll(cleaned)) {
            val token = match.value
            if (isPunctToken(token)) {
                if (output.isNotEmpty()) {
                    val last = output.last()
                    last.punctuation += token
                    if (token in SENTENCE_PUNCT) {
                        last.boundary = BOUNDARY_SENTENCE
                    } else if (token in PHRASE_PUNCT && last.boundary < BOUNDARY_PHRASE) {
                        last.boundary = BOUNDARY_PHRASE
                    }
                } else {
                    pendingPunct += token
                }
                continue
            }
            val parsed = safeParseSyllable(token) ?: FALLBACK_SYLLABLE
            val entry = SyllableEntry(
                onset = parsed.onset,
                medial = parsed.medial,
                nucleus = parsed.nucleus,
                coda = parsed.coda,
                tone = parsed.tone,
                boundary = BOUNDARY_WORD,
                punctuation = pendingPunct
            )
            pendingPunct = ""
            output.add(entry)
        }
        return output.map { entry ->
            intArrayOf(
                ONSET_IDS.getValue(entry.onset),
                MEDIAL_IDS.getValue(entry.medial),
                NUCLEUS_IDS.getValue(entry.nucleus),
                CODA_IDS.getValue(entry.coda),
                TONE_IDS.getValue(entry.tone),
                entry.boundary,
                encodePunctuation(entry.punctuation)
            )
        }
    }

    /** Parses a single Vietnamese syllable into abstract components, or returns `null` if invalid. */
    fun safeParseSyllable(raw: String): AbstractSyllable? {
        val normalized = normalizer.nfc(raw.lowercase())
        val core = stripEdgePunctuation(normalized)
        if (core.isEmpty()) return null
        val (noTone, tone) = extractTone(core) ?: return null
        val (onsetSpelling, remainder, quMedial) = matchOnset(noTone)
        var (codaSpelling, vowelPart) = matchConsonantCoda(remainder)
        if (codaSpelling.isEmpty()) {
            val direct = parseVowelOrNull(vowelPart, quMedial)
            if (direct == null) {
                val (semiCoda, base) = trySemivowelCoda(vowelPart)
                codaSpelling = semiCoda
                vowelPart = base
            }
        }
        val (_, nucleusSpelling, medialAbstract, rawNucleusAbstract) =
            parseVowelOrNull(vowelPart, quMedial) ?: return null
        val nucleusAbstract = if ((codaSpelling == "y" || codaSpelling == "u") && nucleusSpelling == "a") {
            "Ă"
        } else {
            rawNucleusAbstract
        }
        val abstractOnset = when {
            onsetSpelling == "q" || onsetSpelling == "qu" -> "Q"
            onsetSpelling == "g" && noTone.startsWith("gi") -> ONSET_ABSTRACT.getValue("gi")
            else -> ONSET_ABSTRACT[onsetSpelling] ?: return null
        }
        val codaAbstract = CODA_ABSTRACT[codaSpelling] ?: return null
        val compat = MEDIAL_NUCLEUS_COMPATIBILITY[medialAbstract] ?: return null
        if (nucleusAbstract !in compat) return null
        if (codaAbstract in STOP_CODAS && tone != "SAC" && tone != "NANG") return null
        return AbstractSyllable(abstractOnset, medialAbstract, nucleusAbstract, codaAbstract, tone)
    }

    private fun preprocessText(text: String): String {
        var s = normalizer.nfc(text)
        s = s.replace('\u2013', ' ').replace('\u2014', ' ')
        s = s.replace(MATH_PLUS_RE, " cộng ")
        s = s.replace(MATH_MUL_RE, " nhân ")
        s = s.replace(MATH_DIV_RE, " chia ")
        s = s.replace(MATH_EQ_RE, " bằng ")
        s = s.replace(AMP_RE, " và ")
        s = viNormalizer.normalize(s)
        return MULTI_SPACE_RE.replace(s, " ").trim()
    }

    private fun extractTone(syllable: String): Pair<String, String>? {
        val decomposed = normalizer.nfkd(syllable)
        val out = StringBuilder(decomposed.length)
        var tone = "NGANG"
        var seenCount = 0
        var lastTone: String? = null
        for (ch in decomposed) {
            val mapped = TONE_MARKS[ch]
            if (mapped != null) {
                if (mapped != lastTone) {
                    seenCount++
                    lastTone = mapped
                }
                tone = mapped
            } else {
                out.append(ch)
            }
        }
        if (seenCount > 1) return null
        return normalizer.nfc(out.toString()) to tone
    }

    private fun matchOnset(word: String): Triple<String, String, Boolean> {
        if (word.startsWith("gi") && (word.length == 2 || word[2] == 'ê' || word[2] !in VOWEL_LETTERS)) {
            return Triple("g", word.substring(1), false)
        }
        if (word.startsWith("qu")) {
            return if (word.length > 2 && word[2] == 'ô') {
                Triple("q", word.substring(1), false)
            } else {
                Triple("qu", word.substring(2), true)
            }
        }
        for (onset in ONSET_SPELLINGS) {
            if (word.startsWith(onset)) {
                return Triple(onset, word.substring(onset.length), false)
            }
        }
        return Triple("", word, false)
    }

    private fun matchConsonantCoda(remainder: String): Pair<String, String> {
        for (coda in CONSONANT_CODAS) {
            if (remainder.endsWith(coda) && remainder.length > coda.length) {
                return coda to remainder.substring(0, remainder.length - coda.length)
            }
        }
        return "" to remainder
    }

    private fun parseVowelOrNull(vowel: String, quMedial: Boolean): VowelParse? {
        if (quMedial) {
            val nucleus = NUCLEUS_ABSTRACT[vowel] ?: return null
            return VowelParse("u", vowel, "W", nucleus)
        }
        val special = SPECIAL_VOWELS[vowel]
        if (special != null) {
            val nucleus = NUCLEUS_ABSTRACT[special.second] ?: return null
            return VowelParse(special.first, special.second, "W", nucleus)
        }
        val nucleus = NUCLEUS_ABSTRACT[vowel] ?: return null
        return VowelParse(null, vowel, "NONE", nucleus)
    }

    private fun trySemivowelCoda(vowelPart: String): Pair<String, String> {
        if (vowelPart.length < 2) return "" to vowelPart
        val last = vowelPart.last()
        val base = vowelPart.substring(0, vowelPart.length - 1)
        if (last in "iyuo" && (base in NUCLEUS_ABSTRACT || base in SPECIAL_VOWELS)) {
            return last.toString() to base
        }
        return "" to vowelPart
    }

    private fun stripEdgePunctuation(raw: String): String {
        var start = 0
        var end = raw.length
        while (start < end && !isWordChar(raw[start])) start++
        while (end > start && !isWordChar(raw[end - 1])) end--
        return raw.substring(start, end)
    }

    private fun encodePunctuation(p: String): Int = when {
        p.isEmpty() -> PUNCT_NONE
        '?' in p -> PUNCT_QUESTION
        '!' in p -> PUNCT_EXCLAMATION
        ',' in p -> PUNCT_COMMA
        '.' in p -> PUNCT_PERIOD
        else -> PUNCT_OTHER
    }

    private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'

    private fun isPunctToken(token: String): Boolean = token.length == 1 && !token[0].isLetterOrDigit() && token[0] != '_'

    data class AbstractSyllable(
        val onset: String,
        val medial: String,
        val nucleus: String,
        val coda: String,
        val tone: String
    )

    private data class VowelParse(
        val medialSpelling: String?,
        val nucleusSpelling: String,
        val medialAbstract: String,
        val nucleusAbstract: String
    )

    private class SyllableEntry(
        val onset: String,
        val medial: String,
        val nucleus: String,
        val coda: String,
        val tone: String,
        var boundary: Int,
        var punctuation: String
    )

    companion object {
        const val VOCAB_VERSION = "vi-q25-v1"
        const val VOCAB_HASH = "1a33a9622a13443f296ee3c1f6fe5190bd0d72845ec61a1756a3d10784f1785a"

        private const val BOUNDARY_NONE = 0
        private const val BOUNDARY_WORD = 1
        private const val BOUNDARY_PHRASE = 2
        private const val BOUNDARY_SENTENCE = 3

        private const val PUNCT_NONE = 0
        private const val PUNCT_COMMA = 1
        private const val PUNCT_PERIOD = 2
        private const val PUNCT_QUESTION = 3
        private const val PUNCT_EXCLAMATION = 4
        private const val PUNCT_OTHER = 5

        private val SENTENCE_PUNCT = setOf(".", "!", "?")
        private val PHRASE_PUNCT = setOf(",", ";", ":")

        private val FALLBACK_SYLLABLE = AbstractSyllable("NONE", "NONE", "A", "NONE", "NGANG")
        private val TOKEN_RE = Regex("""[\p{L}\p{N}_]+|[^\p{L}\p{N}_\s]""")
        private val MULTI_SPACE_RE = Regex("""\s+""")
        private val MATH_PLUS_RE = Regex("""(?<=\d)\s*\+\s*(?=\d)""")
        private val MATH_MUL_RE = Regex("""(?<=\d)\s*[x×]\s*(?=\d)""")
        private val MATH_DIV_RE = Regex("""(?<=\d)\s*÷\s*(?=\d)""")
        private val MATH_EQ_RE = Regex("""(?<=[\p{L}\p{N}])\s*(?<![=<>!])=(?!=)\s*(?=[\p{L}\p{N}])""")
        private val AMP_RE = Regex("""(?<=[\p{L}\p{N}])\s*&\s*(?=[\p{L}\p{N}])""")

        private val VOWEL_LETTERS = setOf('a', 'ă', 'â', 'e', 'ê', 'i', 'o', 'ô', 'ơ', 'u', 'ư', 'y')

        private val TONE_MARKS = mapOf(
            '\u0301' to "SAC",
            '\u0300' to "HUYEN",
            '\u0309' to "HOI",
            '\u0303' to "NGA",
            '\u0323' to "NANG"
        )

        private val ONSET_SPELLINGS = listOf(
            "ngh", "ng", "gh", "gi", "kh", "nh", "ph", "th", "tr", "ch", "qu",
            "b", "c", "d", "đ", "g", "h", "k", "l", "m", "n", "p", "r", "s", "t", "v", "x"
        )

        private val ONSET_ABSTRACT = mapOf(
            "" to "NONE", "b" to "B", "m" to "M", "ph" to "PH", "v" to "V", "t" to "T",
            "th" to "TH", "đ" to "Đ", "n" to "N", "d" to "D", "gi" to "GI", "r" to "R",
            "x" to "X", "s" to "S", "ch" to "CH", "tr" to "TR", "nh" to "NH", "l" to "L",
            "c" to "K", "k" to "K", "qu" to "Q", "kh" to "KH", "ng" to "NG",
            "ngh" to "NG", "g" to "G", "gh" to "G", "h" to "H", "p" to "P"
        )

        private val CONSONANT_CODAS = listOf("nh", "ng", "ch", "m", "n", "p", "t", "c")

        private val CODA_ABSTRACT = mapOf(
            "" to "NONE", "m" to "M", "n" to "N", "ng" to "NG", "nh" to "NH",
            "p" to "P", "t" to "T", "c" to "C", "ch" to "CH", "i" to "J", "y" to "J",
            "u" to "W", "o" to "W"
        )

        private val NUCLEUS_ABSTRACT = mapOf(
            "a" to "A", "ă" to "Ă", "â" to "Â", "e" to "E", "ê" to "Ê", "i" to "I", "y" to "I",
            "o" to "O", "ô" to "Ô", "ơ" to "Ơ", "u" to "U", "ư" to "Ư",
            "oo" to "OO",
            "iê" to "IÊ", "yê" to "IÊ", "ia" to "IÊ", "ya" to "IÊ",
            "uô" to "UÔ", "ua" to "UÔ", "ươ" to "ƯƠ", "ưa" to "ƯƠ"
        )

        private val SPECIAL_VOWELS = mapOf(
            "oa" to ("o" to "a"),
            "oă" to ("o" to "ă"),
            "oe" to ("o" to "e"),
            "uâ" to ("u" to "â"),
            "uê" to ("u" to "ê"),
            "uy" to ("u" to "y"),
            "uya" to ("u" to "ya"),
            "uyê" to ("u" to "yê"),
            "uơ" to ("u" to "ơ")
        )

        private val STOP_CODAS = setOf("P", "T", "C", "CH")

        private val MEDIAL_NUCLEUS_COMPATIBILITY = mapOf(
            "NONE" to NUCLEUS_ABSTRACT.values.toSet(),
            "W" to setOf("A", "Ă", "Â", "E", "Ê", "I", "Ơ", "IÊ")
        )

        val ONSET_IDS: Map<String, Int> = indexMap(
            "NONE", "B", "M", "PH", "V", "T", "TH", "Đ", "N", "D", "GI", "R", "X", "S",
            "CH", "TR", "NH", "L", "K", "KH", "NG", "G", "H", "P", "Q"
        )

        val MEDIAL_IDS: Map<String, Int> = indexMap("NONE", "W")

        val NUCLEUS_IDS: Map<String, Int> = indexMap(
            "A", "Ă", "Â", "E", "Ê", "I", "O", "Ô", "Ơ", "U", "Ư", "IÊ", "UÔ", "ƯƠ", "OO"
        )

        val CODA_IDS: Map<String, Int> = indexMap(
            "NONE", "M", "N", "NG", "NH", "P", "T", "C", "CH", "J", "W"
        )

        val TONE_IDS: Map<String, Int> = indexMap("NGANG", "HUYEN", "SAC", "HOI", "NGA", "NANG")

        private fun indexMap(vararg values: String): Map<String, Int> =
            values.withIndex().associate { (i, v) -> v to i }
    }
}
