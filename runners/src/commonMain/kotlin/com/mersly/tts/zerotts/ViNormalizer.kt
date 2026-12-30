package com.mersly.tts.zerotts

/**
 * Rewrites the written forms the model was never trained to voice (digits, dates, clock times, versions, fractions,
 * acronyms) into spoken Vietnamese. A port of `normalize_vi_text` in `text_norm/vi_normalizer.py` of
 * zeroweight-ai/ZeroTTS at commit 319c3e07 (lines 307-606; adapted from soe-vinorm, MIT). The Python scanner is one
 * ordered alternation; here each alternative is its own [Regex] and the leftmost match wins, a tie going to the
 * earlier alternative, which is the same rule. Python's `\w`, `\s`, `\d` and `\b` are spelled out so the JVM and
 * Kotlin/Native engines agree.
 *
 * [abbreviations] is the table of `abbreviations.txt` (see [parseAbbreviations]); [nfc] is the platform's Unicode
 * NFC normalisation.
 */
class ViNormalizer(
    private val abbreviations: Map<String, List<String>>,
    private val nfc: (String) -> String
) {
    private class Scan(val name: String, val regex: Regex)

    private val scans = listOf(
        // A class never starts with ":": Android's ICU regex reads "[:" as a POSIX class and rejects the pattern.
        Scan("time3", Regex("(?<![0-9:])([01]?[0-9]|2[0-3])[hg:]([0-5]?[0-9])[mp:]([0-5]?[0-9])(?![0-9:])")),
        Scan(
            "date",
            Regex(
                "(?<![0-9/.\\-])(0?[1-9]|[12][0-9]|3[01])([/.\\-])(0?[1-9]|1[0-2])\\2([12][0-9]{3})" +
                    "(?![0-9/\\-])(?!\\.[0-9])"
            )
        ),
        Scan(
            "monthYear",
            Regex(
                "(?<![0-9/.\\-])(0?[1-9]|1[0-2])[/\\-](1[0-9]{3}|20[0-9]{2}|21[0-9]{2})(?![0-9/\\-])(?!\\.[0-9])"
            )
        ),
        Scan(
            "dayMonth",
            Regex(
                "(?<![$WORD])($DATE_CUES)([$SPACE]+)(0?[1-9]|[12][0-9]|3[01])[/\\-](0?[1-9]|1[0-2])" +
                    "(?![0-9/\\-])(?!\\.[0-9])",
                RegexOption.IGNORE_CASE
            )
        ),
        Scan("clock", Regex("(?<![0-9:])([01]?[0-9]|2[0-3]):([0-5][0-9])(?![0-9:])")),
        Scan("clockH", Regex("(?<![0-9:])([01]?[0-9]|2[0-3])[hg]([0-5][0-9])(?![0-9hg])")),
        Scan("hour", Regex("(?<![0-9:])([01]?[0-9]|2[0-3])[hg](?![$WORD])")),
        Scan("version", Regex("(?<![$WORD.])([vV])([0-9]+(?:\\.[0-9]+)+)(?![$WORD]|\\.[0-9]|,[0-9])")),
        Scan("dotted", Regex("(?<![$WORD.,])([0-9]+(?:\\.[0-9]+){2,})(?![$WORD]|\\.[0-9]|,[0-9])")),
        Scan("fraction", Regex("(?<![$WORD/.,])([0-9]+)[$SPACE]*/[$SPACE]*([0-9]+)(?![$WORD/,])(?!\\.[0-9])")),
        Scan("degree", Regex("(?<![$WORD.,])(-?[0-9][0-9.,]*)[$SPACE]*°[$SPACE]*([CF])?(?![$LOWER])")),
        Scan("percent", Regex("(?<![$WORD.,])([-+]?[0-9][0-9.,]*?)[$SPACE]*%(?![$WORD])")),
        Scan(
            "number",
            Regex(
                "(?<![$WORD.,])([-+]?[0-9][0-9.,]*(?:[$SPACE]*[*^+][$SPACE]*[-+]?[0-9][0-9.,]*" +
                    "|[$SPACE]+[-/][$SPACE]+[-+]?[0-9][0-9.,]*|[*^][$SPACE]*[-+]?[0-9][0-9.,]*)*)(?![.,]?[0-9])"
            )
        ),
        Scan("prefix", Regex("(?<![$WORD.])(TP|TX|TT|KP|[QPH])\\.(?=[$SPACE]+[$UPPER])")),
        Scan("pair", Regex("(?<![$WORD/])([$UPPER]{1,6}/[$UPPER]{1,6})(?![$WORD/])")),
        Scan("code", Regex("(?<![$WORD\\-])([$UPPER]{1,4})-?([0-9]{1,6})(?![$WORD\\-])")),
        Scan(
            "abbreviation",
            Regex("(?<![$WORD.])([$UPPER][${UPPER}0-9]+(?:\\.[$UPPER][${UPPER}0-9]*)*)(?![${LOWER}0-9])")
        ),
        Scan("at", Regex("@"))
    )

    private val protectedText = Regex(
        "(?:(?:https?|ftp)://[^$SPACE]+|www\\.[^$SPACE]+|[$WORD.+\\-]+@[$WORD\\-]+(?:\\.[$WORD\\-]+)+" +
            "|$BOUNDARY[$WORD\\-]+(?:\\.[$WORD\\-]+)*\\.(?:com|net|org|vn|io|edu|gov|info|dev|ai)$BOUNDARY" +
            "(?:/[^$SPACE]*)?)",
        RegexOption.IGNORE_CASE
    )
    private val dateCueBefore = Regex("$BOUNDARY(?:$DATE_CUES)$BOUNDARY", RegexOption.IGNORE_CASE)
    private val thousands = Regex("^[0-9]{1,3}(?:\\.[0-9]{3})+$")
    private val monthBefore = Regex("tháng[$SPACE]*$")
    private val spaces = Regex("[ \\t]{2,}")
    private val signedInteger = Regex("[-+]?[0-9]+")

    /** The spoken form of [text]; text with no supported form comes back unchanged apart from NFC. */
    fun normalize(text: String): String {
        if (text.isBlank()) return text
        val composed = nfc(text)
        val out = StringBuilder()
        var last = 0
        for (found in protectedText.findAll(composed)) {
            out.append(scan(splitCamelCase(composed.substring(last, found.range.first))))
            out.append(found.value)
            last = found.range.last + 1
        }
        out.append(scan(splitCamelCase(composed.substring(last))))
        return spaces.replace(out, " ")
    }

    private fun scan(text: String): String {
        val out = StringBuilder()
        var pos = 0
        val cache = arrayOfNulls<MatchResult>(scans.size)
        val exhausted = BooleanArray(scans.size)
        while (pos <= text.length) {
            var best = -1
            for (i in scans.indices) {
                if (exhausted[i]) continue
                val cached = cache[i]
                if (cached == null || cached.range.first < pos) cache[i] = scans[i].regex.find(text, pos)
                val found = cache[i]
                if (found == null) {
                    exhausted[i] = true
                } else if (best < 0 || found.range.first < cache[best]!!.range.first) {
                    best = i
                }
            }
            val match = if (best < 0) null else cache[best]
            if (match == null) break
            out.append(text, pos, match.range.first)
            out.append(replacement(match, scans[best].name, text))
            pos = match.range.last + 1
        }
        if (pos < text.length) out.append(text, pos, text.length)
        return out.toString()
    }

    // Keeps the spoken form a separate word: a written form can sit flush against a letter ("1.250.000đ", "5G").
    private fun replacement(match: MatchResult, name: String, text: String): String {
        var expanded = expandMatch(match, name, text)
        if (expanded == match.value) return expanded
        val before = text.getOrNull(match.range.first - 1)
        val after = text.getOrNull(match.range.last + 1)
        if (before != null && before.isLetterOrDigit() && expanded.firstOrNull()?.isWhitespace() != true) {
            expanded = " $expanded"
        }
        if (after != null && after.isLetterOrDigit() && expanded.lastOrNull()?.isWhitespace() != true) {
            expanded = "$expanded "
        }
        return expanded
    }

    private fun group(match: MatchResult, index: Int): String? = match.groups[index]?.value

    private fun expandMatch(match: MatchResult, name: String, text: String): String {
        val g = { index: Int -> group(match, index) }
        return when (name) {
            "time3" -> speakTime(g(1)!!, g(2), g(3))
            "date" -> "${num(g(1)!!)} tháng ${month(g(3)!!)} năm ${num(g(4)!!)}"
            "monthYear" -> monthYear(match, text)
            "dayMonth" -> dayMonth(match, text)
            "clock", "clockH" -> speakTime(g(1)!!, g(2))
            "hour" -> speakTime(g(1)!!)
            "version" -> g(1) + " " + g(2)!!.split('.').joinToString(" chấm ") { num(it) }
            "dotted" -> dotted(g(1)!!)
            "fraction" -> "${num(g(1)!!)} trên ${num(g(2)!!)}"
            "percent" -> VietnameseNumbers.expand(g(1)!!.trimEnd('.', ',')) + " phần trăm"
            "number" -> number(match, text)
            "prefix" -> expandAbbreviation(g(1)!!) ?: g(1)!!
            "pair" -> g(1)!!
            "code" -> "${g(1)!!.uppercase()} ${g(2)!!.toList().joinToString(" ")}"
            "degree" -> degree(g(1)!!, g(2))
            "abbreviation" -> abbreviation(match, text)
            else -> "a còng"
        }
    }

    private fun num(value: String) = VietnameseNumbers.expand(value)

    // The fourth month is "tháng tư", never "tháng bốn".
    private fun month(value: String) = if (value.trimStart('0') == "4") "tư" else num(value)

    // A whole hour drops its minutes unless the text also spelled out seconds.
    private fun speakTime(h: String, m: String? = null, s: String? = null): String {
        var out = "${num(h)} giờ"
        if (m != null && (s != null || m.trim('0').isNotEmpty())) out += " ${num(m)} phút"
        if (s != null) out += " ${num(s)} giây"
        return out
    }

    private fun monthYear(match: MatchResult, text: String): String {
        val before = text.substring(maxOf(0, match.range.first - 8), match.range.first).lowercase()
        val lead = if (monthBefore.containsMatchIn(before)) "" else "tháng "
        return "$lead${month(group(match, 1)!!)} năm ${num(group(match, 2)!!)}"
    }

    private fun dayMonth(match: MatchResult, text: String): String {
        val cue = group(match, 1)!!
        if (cue.lowercase() == "và" || cue.lowercase() == "hoặc") {
            // Only a coordinating cue: a genuine date cue must be nearby, else "3 và 4/5" is arithmetic.
            val before = text.substring(maxOf(0, match.range.first - 40), match.range.first).lowercase()
            if (!dateCueBefore.containsMatchIn(before)) return match.value
        }
        return "$cue${group(match, 2)}${num(group(match, 3)!!)} tháng ${month(group(match, 4)!!)}"
    }

    private fun dotted(raw: String): String =
        if (thousands.matches(raw)) num(raw) else raw.split('.').joinToString(" chấm ") { num(it) }

    private fun degree(value: String, unit: String?): String {
        val word = when (unit) {
            "C" -> " xê"
            "F" -> " ép"
            else -> ""
        }
        return "${num(value)} độ$word"
    }

    private fun number(match: MatchResult, text: String): String {
        var raw = group(match, 1)!!
        // Trailing sign or operator junk the alternative may have swallowed ("5." at the end of a sentence).
        var trailStart = raw.length
        while (trailStart > 0 && isTrailing(raw[trailStart - 1])) trailStart--
        var suffix = ""
        if (trailStart < raw.length && raw.substring(trailStart).trim(' ').trimEnd('.', ',').isEmpty()) {
            suffix = raw.substring(trailStart)
            raw = raw.substring(0, trailStart)
        }
        val next = text.substring(match.range.last + 1, minOf(text.length, match.range.last + 3))
        return when {
            raw.isEmpty() -> match.value
            // A long separator-less digit run is an identifier, not a quantity.
            signedInteger.matches(raw) && raw.trimStart('-', '+').length > MAX_QUANTITY_DIGITS -> match.value
            // digit-letter-digit ("1m65", "3G4") is a compound written form, not a quantity beside a unit.
            next.length >= 2 && next[0].isLetter() && next[1].isDigit() -> match.value
            else -> num(raw) + suffix
        }
    }

    private fun isTrailing(c: Char): Boolean = c == '.' || c == ',' || c.isWhitespace()

    private fun abbreviation(match: MatchResult, text: String): String {
        val token = group(match, 1)!!
        val roman = ROMAN[token]?.takeIf { isOrdinal(text, match.range.first) }
        val expansion = expandAbbreviation(token)
        return when {
            roman != null -> roman
            expansion != null && isGloss(text, match.range.first, expansion) -> token.uppercase()
            else -> expansion ?: token
        }
    }

    // A roman numeral after an ordinal cue ("quý III") is a number, not an acronym.
    private fun isOrdinal(text: String, start: Int): Boolean {
        val before = text.substring(maxOf(0, start - 12), start).lowercase().trimEnd { it.isWhitespace() }
        return ROMAN_CUES.any { before.endsWith(it) }
    }

    // The acronym parenthesised right after its own expansion is a gloss: keep it as written.
    private fun isGloss(text: String, start: Int, expansion: String): Boolean {
        val before = text.substring(maxOf(0, start - expansion.length - 4), start)
        return before.trimEnd().endsWith("(") && expansion.lowercase() in before.lowercase()
    }

    // The dictionary reading of an uppercase acronym: as written, dots and dashes stripped, or every dotted part.
    private fun expandAbbreviation(token: String): String? {
        val whole = listOf(token, token.replace(".", "").replace("-", "")).firstNotNullOfOrNull { abbreviations[it] }
        val parts = token.split('.', '-').filter { it.isNotEmpty() }
        val joined = parts.takeIf { it.size > 1 && it.all { part -> part.length >= 2 && part in abbreviations } }
            ?.joinToString(" ") { abbreviations.getValue(it)[0] }
        return whole?.get(0) ?: joined
    }

    // A word glued to an acronym is read slurred; split at the case boundary ("ChatGPT" -> "Chat GPT").
    private fun splitCamelCase(text: String): String {
        val out = StringBuilder()
        var start = 0
        while (start < text.length) {
            val space = text[start].isWhitespace()
            var end = start
            while (end < text.length && text[end].isWhitespace() == space) end++
            val token = text.substring(start, end)
            out.append(if (space) token else splitToken(token))
            start = end
        }
        return out.toString()
    }

    private fun splitToken(token: String): String {
        if (!(token.any { it.isUpperCase() } && token.any { it.isLowerCase() })) return token
        val out = StringBuilder()
        var lowerRun = 0
        for ((i, c) in token.withIndex()) {
            if (c.isUpperCase() && i > 0) {
                var run = 0
                while (i + run < token.length && token[i + run].isUpperCase()) run++
                val next = token.getOrNull(i + 1)
                if (lowerRun >= 2 && run >= 2) {
                    out.append(' ')
                } else if (token[i - 1].isUpperCase() && next != null && next.isLowerCase()) {
                    out.append(' ')
                }
            }
            lowerRun = if (c.isLowerCase()) lowerRun + 1 else 0
            out.append(c)
        }
        return out.toString()
    }

    companion object {
        // Python's `\w`: letters, numbers, and the underscore.
        const val WORD = "\\p{L}\\p{N}_"
        const val SPACE = "\\s\u00A0\u0085\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000"
        const val BOUNDARY = "(?:(?<![$WORD])(?=[$WORD])|(?<=[$WORD])(?![$WORD]))"
        const val UPPER = "A-ZÀÁÂÃÈÉÊÌÍÒÓÔÕÙÚÝĂĐĨŨƠƯẠ-Ỹ"
        const val LOWER = "a-zàáâãèéêìíòóôõùúýăđĩũơưạ-ỹ"
        const val DATE_CUES = "ngày|mùng|mồng|hôm|sáng|trưa|chiều|tối|đêm|từ|đến|và|hoặc"
        const val MAX_QUANTITY_DIGITS = 8

        private val ROMAN = mapOf(
            "I" to "một", "II" to "hai", "III" to "ba", "IV" to "bốn", "V" to "năm",
            "VI" to "sáu", "VII" to "bảy", "VIII" to "tám", "IX" to "chín", "X" to "mười"
        )
        private val ROMAN_CUES = listOf("quý", "thứ", "khóa", "kỳ", "đợt", "loại", "chương", "phần", "thế kỷ")

        /** Parses `abbreviations.txt`: one `ABBR:reading[,reading...]` per line, `#` comments. */
        fun parseAbbreviations(text: String): Map<String, List<String>> {
            val table = mutableMapOf<String, MutableList<String>>()
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || ':' !in line) continue
                val abbr = line.substringBefore(':')
                table.getOrPut(abbr) { mutableListOf() }.addAll(line.substringAfter(':').split(','))
            }
            return table
        }
    }
}
