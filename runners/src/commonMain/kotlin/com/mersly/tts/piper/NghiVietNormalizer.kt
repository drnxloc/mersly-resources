package com.mersly.tts.piper

/**
 * Full Vietnamese TTS normalizer ported from `nghimestudio/nghitts` and `nghimestudio/vietnormalizer`.
 *
 * Pipeline:
 * 1. [NghiVietProcessor.processVietnameseText] (cleanup, addresses, dates, times, ordinals, currency, units, numbers)
 * 2. Dotted acronyms (e.g. `tp.hcm`) and uppercase acronyms / alphanumeric codes (before lowercasing, so Vietnamese
 *    words like `ai` are never confused with uppercase `AI`)
 * 3. Lowercase normalization
 * 4. Single-pass O(N) non-Vietnamese loanword lookup (`non-vietnamese-words.csv`, bundled in `piper-vi.zip`) with
 *    rule-based transliteration fallback via [NghiVietTransliterator] for unmapped non-Vietnamese words
 */
class NghiVietNormalizer(
    private val nfc: (String) -> String = { it },
    private val acronymsCsvProvider: () -> String? = { null },
    private val nonVietnameseCsvProvider: () -> String? = { null },
    private val enableTransliteration: Boolean = true
) {
    private val acronymMap: Map<String, String> by lazy {
        val merged = LinkedHashMap(defaultAcronyms)
        acronymsCsvProvider()?.let { parseCsvMap(it, merged) }
        merged
    }

    private val dottedAcronyms: List<Pair<Regex, String>> by lazy {
        acronymMap.entries
            .filter { '.' in it.key }
            .sortedByDescending { it.key.length }
            .map { (k, v) ->
                Regex(
                    """(?<![\w\u00C0-\u1EFF])${Regex.escape(k)}(?![\w\u00C0-\u1EFF])""",
                    RegexOption.IGNORE_CASE
                ) to v
            }
    }

    private val nonVietnameseMap: Map<String, String> by lazy {
        val map = HashMap<String, String>(2048)
        nonVietnameseCsvProvider()?.let { parseCsvMap(it, map) }
        map
    }

    fun normalize(text: String): String {
        if (text.isBlank()) return ""
        var out = NghiVietProcessor.processVietnameseText(text, nfc)
        out = replaceDottedAcronyms(out)
        out = handleUppercaseCodes(out)
        out = out.lowercase()
        out = replaceAndTransliterate(out)
        return whitespacePattern.replace(out, " ").trim()
    }

    private fun replaceDottedAcronyms(text: String): String {
        var out = text
        for ((pattern, spoken) in dottedAcronyms) {
            out = pattern.replace(out, spoken)
        }
        return out
    }

    private fun handleUppercaseCodes(text: String): String =
        uppercaseCodePattern.replace(text) { match ->
            val code = match.groupValues[1]
            val lower = code.lowercase()
            val mappedAcronym = acronymMap[lower]
            val hasDigit = code.any { it.isDigit() }
            val shouldSpell = hasDigit || (
                code.length <= MAX_SPELL_CODE_LEN &&
                    lower !in nonVietnameseMap &&
                    !NghiVietTransliterator.isVietnameseWord(lower)
                )
            when {
                mappedAcronym != null -> mappedAcronym
                shouldSpell -> spellOutCode(code)
                else -> code
            }
        }

    private fun spellOutCode(code: String): String {
        val parts = mutableListOf<String>()
        var i = 0
        while (i < code.length) {
            if (code[i].isDigit()) {
                var j = i
                while (j < code.length && code[j].isDigit()) j++
                parts.add(NghiVietProcessor.numberToWords(code.substring(i, j)))
                i = j
            } else {
                letterNames[code[i].uppercaseChar()]?.let(parts::add)
                i++
            }
        }
        return parts.joinToString(" ")
    }

    private fun replaceAndTransliterate(text: String): String {
        val dict = nonVietnameseMap
        return tokenWithHyphenPattern.replace(text) { match ->
            val token = match.value
            val exact = dict[token]
            when {
                exact != null -> exact
                '-' in token -> token.split('-')
                    .filter(String::isNotEmpty)
                    .joinToString("-") { part -> dict[part] ?: maybeTransliterate(part) }
                else -> maybeTransliterate(token)
            }
        }
    }

    private fun maybeTransliterate(word: String): String {
        val skip = !enableTransliteration ||
            word.length <= 1 ||
            word in transliterationSkipWords ||
            word.any { !it.isAsciiLetter() } ||
            NghiVietTransliterator.isVietnameseWord(word)
        return if (skip) word else NghiVietTransliterator.transliterateWord(word)
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    companion object {
        private const val MAX_SPELL_CODE_LEN = 5

        private val uppercaseCodePattern = Regex("""(?<![\w\u00C0-\u1EFF])([A-Z][A-Z0-9]+)(?![\w\u00C0-\u1EFF])""")
        private val tokenWithHyphenPattern = Regex("""[\w\u00C0-\u1EFF]+(?:-[\w\u00C0-\u1EFF]+)*""")
        private val whitespacePattern = Regex("""\s+""")

        private val transliterationSkipWords = setOf("mc")

        private val letterNames = mapOf(
            'A' to "a", 'B' to "bê", 'C' to "xê", 'D' to "đê", 'E' to "ê",
            'F' to "ép", 'G' to "giê", 'H' to "hát", 'I' to "i", 'J' to "giây",
            'K' to "ca", 'L' to "e-lờ", 'M' to "em", 'N' to "en", 'O' to "o",
            'P' to "pê", 'Q' to "cu", 'R' to "e-rờ", 'S' to "ét", 'T' to "tê",
            'U' to "u", 'V' to "vê", 'W' to "vê kép", 'X' to "ích", 'Y' to "i",
            'Z' to "dét"
        )

        /** Built-in union of `nghitts/public/acronyms.csv` and `vietnormalizer/data/acronyms.csv`. */
        val defaultAcronyms = linkedMapOf(
            "tp.hcm" to "thành phố hồ chí minh",
            "vksnd" to "viện kiểm sát nhân dân",
            "ubnd" to "ủy ban nhân dân",
            "tnhh" to "trách nhiệm hữu hạn",
            "tand" to "tòa án nhân dân",
            "nasa" to "na-sa",
            "clb" to "câu lạc bộ",
            "fbi" to "ép-bi-ai",
            "mc" to "em-si",
            "tv" to "ti vi",
            "ai" to "ây ai",
            "ml" to "em meo"
        )

        fun parseCsvMap(csvText: String, target: MutableMap<String, String>) {
            var isFirst = true
            csvText.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { line ->
                    val skipHeader = isFirst && isHeaderLine(line)
                    isFirst = false
                    val comma = if (skipHeader) -1 else line.indexOf(',')
                    if (comma in 1 until line.lastIndex) {
                        val key = line.substring(0, comma).trim().trim('"').lowercase()
                        val value = line.substring(comma + 1).trim().trim('"')
                        if (key.isNotEmpty() && value.isNotEmpty()) {
                            target[key] = value
                        }
                    }
                }
        }

        private fun isHeaderLine(line: String): Boolean {
            val lower = line.lowercase()
            return lower.startsWith("acronym,") ||
                lower.startsWith("original,") ||
                lower.startsWith("word,")
        }
    }
}
