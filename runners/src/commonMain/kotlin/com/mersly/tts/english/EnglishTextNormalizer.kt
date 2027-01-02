package com.mersly.tts.english

/**
 * Pure-Kotlin English text normalizer for audiobook and novel listening.
 * Expands abbreviations, context-gated Roman numerals, times, currency, percentages, units,
 * ordinals, decades, years, fractions, ranges, decimals, negative numbers, and integers into
 * spoken English words before phonemization.
 */
object EnglishTextNormalizer {
    private val ONES = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )

    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )

    private val DECADE_NAMES = mapOf(
        0 to "hundreds",
        10 to "tens",
        20 to "twenties",
        30 to "thirties",
        40 to "forties",
        50 to "fifties",
        60 to "sixties",
        70 to "seventies",
        80 to "eighties",
        90 to "nineties"
    )

    private val SCALES = arrayOf(
        1_000_000_000_000L to "trillion",
        1_000_000_000L to "billion",
        1_000_000L to "million",
        1_000L to "thousand"
    )

    private val ABBREVIATION_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\bMr\.""") to "Mister",
        Regex("""\bMrs\.""") to "Missus",
        Regex("""\bMs\.""") to "Miz",
        Regex("""\bDr\.""") to "Doctor",
        Regex("""\bProf\.""") to "Professor",
        Regex("""\bSt\.(?=\s+[A-Z])""") to "Saint",
        Regex("""\bJr\.""") to "Junior",
        Regex("""\bSr\.""") to "Senior",
        Regex("""\bCapt\.""") to "Captain",
        Regex("""\bGen\.""") to "General",
        Regex("""\bLt\.""") to "Lieutenant",
        Regex("""\bSgt\.""") to "Sergeant",
        Regex("""\bRev\.""") to "Reverend",
        Regex("""\betc\.""", RegexOption.IGNORE_CASE) to "et cetera",
        Regex("""\be\.g\.""", RegexOption.IGNORE_CASE) to "for example",
        Regex("""\bi\.e\.""", RegexOption.IGNORE_CASE) to "that is",
        Regex("""\bvs\.""", RegexOption.IGNORE_CASE) to "versus",
        Regex("""\bCh\.(?=\s*\d)""", RegexOption.IGNORE_CASE) to "Chapter",
        Regex("""\bVol\.(?=\s*\d)""", RegexOption.IGNORE_CASE) to "Volume",
        Regex("""\bNo\.(?=\s*\d)""", RegexOption.IGNORE_CASE) to "Number"
    )

    private val ROMAN_CONTEXT_RE = Regex(
        """\b(Chapter|Part|Book|Volume|Act|Scene|Section|Episode|World\s+War|Henry|Louis|Charles|Edward|George|Elizabeth|King|Queen|Pope)\s+(XXXIX|XXXVIII|XXXVII|XXXVI|XXXV|XXXIV|XXXIII|XXXII|XXXI|XXX|XXIX|XXVIII|XXVII|XXVI|XXV|XXIV|XXIII|XXII|XXI|XX|XIX|XVIII|XVII|XVI|XV|XIV|XIII|XII|XI|X|IX|VIII|VII|VI|V|IV|III|II|I)\b"""
    )

    private val TIME_RE = Regex(
        """\b(\d{1,2}):(\d{2})(?:\s*(a\.m\.|p\.m\.|(?:am|pm)\b))?""",
        RegexOption.IGNORE_CASE
    )

    private val CURRENCY_RE = Regex(
        """([\$£€¥])\s*(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?(?:\s*(trillion|billion|million|thousand|[KMBT]))?(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE
    )

    private val PERCENT_RE = Regex("""(\d+(?:\.\d+)?)\s*%""")

    private val UNIT_RE = Regex(
        """\b(\d+(?:\.\d+)?)\s*(°F|°C|°|mph|kph|km|kg|cm|mm|mg|ml|ms|m)(?![A-Za-z])"""
    )

    private val ORDINAL_RE = Regex("""\b(\d+)(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)

    private val FOUR_DIGIT_DECADE_RE = Regex("""\b(1\d|20)(\d0)s\b""")
    private val SHORT_DECADE_RE = Regex("""(?<![A-Za-z0-9])'?(\d0)s\b""")

    private val CONTEXT_YEAR_RE = Regex(
        """\b(in|by|since|from|until|circa|year|during|after|before|around|of)\s+((?:1[1-9]|20)\d{2})\b""",
        RegexOption.IGNORE_CASE
    )

    private val STANDALONE_YEAR_RE = Regex("""(?<![\d,])((?:19|20)\d{2})(?![\d,])""")

    private val COMMON_FRACTION_RE = Regex("""(?<![\d/])(1/2|1/3|2/3|1/4|3/4)(?![\d/])""")

    private val RANGE_RE = Regex("""(?<![A-Za-z0-9])(\d+)\s*-\s*(\d+)(?![A-Za-z0-9])""")

    private val DECIMAL_RE = Regex("""(?<![A-Za-z0-9])(\d+)\.(\d+)(?![A-Za-z0-9])""")

    private val NEGATIVE_RE = Regex("""(?<![A-Za-z0-9)])-(\d{1,3}(?:,\d{3})+|\d+)\b""")

    private val INTEGER_RE = Regex("""\b(\d{1,3}(?:,\d{3})+|\d+)\b""")

    private val STANDALONE_AMP_RE = Regex("""\s+&\s+""")
    private val MULTI_SPACE_RE = Regex("""\s+""")
    private val SPACE_BEFORE_PUNCT_RE = Regex("""\s+([,.!?;:])""")

    /** Normalizes English prose [text] into spoken word forms suitable for [MisakiEnglishPhonemizer]. */
    fun normalize(text: String, preservePausePunct: Boolean = false): String {
        if (text.isBlank()) return ""
        var s = text
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace('\u201C', '"')
            .replace('\u201D', '"')
        s = if (preservePausePunct) {
            s.replace("...", "…")
                .replace('\u2013', '\u2014')
        } else {
            s.replace("\u2026", "...")
                .replace("\u2014", ", ")
                .replace("\u2013", ", ")
        }

        s = STANDALONE_AMP_RE.replace(s, " and ")

        for ((pattern, replacement) in ABBREVIATION_RULES) {
            s = pattern.replace(s, replacement)
        }

        s = ROMAN_CONTEXT_RE.replace(s) { m ->
            val value = parseRoman(m.groupValues[2])
            if (value != null) "${m.groupValues[1]} ${integerToWords(value.toLong())}" else m.value
        }

        s = TIME_RE.replace(s) { m -> formatTime(m.groupValues[1], m.groupValues[2], m.groupValues[3]) }

        s = CURRENCY_RE.replace(s) { m ->
            formatCurrency(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
        }

        s = PERCENT_RE.replace(s) { m -> "${decimalOrIntToWords(m.groupValues[1])} percent" }

        s = UNIT_RE.replace(s) { m ->
            val num = m.groupValues[1]
            val unit = m.groupValues[2]
            val isSingular = num == "1" || num == "1.0"
            "${decimalOrIntToWords(num)} ${expandUnit(unit, isSingular)}"
        }

        s = ORDINAL_RE.replace(s) { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return@replace m.value
            ordinalToWords(value)
        }

        s = FOUR_DIGIT_DECADE_RE.replace(s) { m ->
            val century = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val decade = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            val centuryWord = if (century == 20 && decade == 0) "two thousands" else "${integerToWords(century.toLong())} ${DECADE_NAMES[decade] ?: "hundreds"}"
            centuryWord
        }

        s = SHORT_DECADE_RE.replace(s) { m ->
            val decade = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            DECADE_NAMES[decade] ?: m.value
        }

        s = CONTEXT_YEAR_RE.replace(s) { m ->
            val year = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            "${m.groupValues[1]} ${yearToWords(year)}"
        }

        s = STANDALONE_YEAR_RE.replace(s) { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            yearToWords(year)
        }

        s = COMMON_FRACTION_RE.replace(s) { m ->
            when (m.groupValues[1]) {
                "1/2" -> "one half"
                "1/3" -> "one third"
                "2/3" -> "two thirds"
                "1/4" -> "one quarter"
                "3/4" -> "three quarters"
                else -> m.value
            }
        }

        s = RANGE_RE.replace(s) { m ->
            val a = m.groupValues[1].toLongOrNull() ?: return@replace m.value
            val b = m.groupValues[2].toLongOrNull() ?: return@replace m.value
            "${integerToWords(a)} to ${integerToWords(b)}"
        }

        s = DECIMAL_RE.replace(s) { m ->
            val whole = m.groupValues[1].toLongOrNull() ?: return@replace m.value
            val frac = m.groupValues[2]
            "${integerToWords(whole)} point ${digitsToWords(frac)}"
        }

        s = NEGATIVE_RE.replace(s) { m ->
            val clean = m.groupValues[1].replace(",", "")
            val value = clean.toLongOrNull() ?: return@replace m.value
            "minus ${integerToWords(value)}"
        }

        s = INTEGER_RE.replace(s) { m ->
            val clean = m.groupValues[1].replace(",", "")
            val value = clean.toLongOrNull() ?: return@replace m.value
            integerToWords(value)
        }

        s = SPACE_BEFORE_PUNCT_RE.replace(s, "$1")
        return MULTI_SPACE_RE.replace(s, " ").trim()
    }

    private fun formatTime(hourRaw: String, minuteRaw: String, periodRaw: String): String {
        val hour = hourRaw.toIntOrNull() ?: return "$hourRaw:$minuteRaw"
        val minute = minuteRaw.toIntOrNull() ?: return "$hourRaw:$minuteRaw"
        val period = periodRaw.lowercase().replace(".", "")
        val hourWord = integerToWords(hour.toLong())
        val minutePart = when {
            minute == 0 && period.isEmpty() -> "o'clock"
            minute == 0 -> ""
            minute < 10 -> "oh ${integerToWords(minute.toLong())}"
            else -> integerToWords(minute.toLong())
        }
        val periodPart = when (period) {
            "am" -> "a m"
            "pm" -> "p m"
            else -> ""
        }
        return listOf(hourWord, minutePart, periodPart).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun formatCurrency(symbol: String, wholeRaw: String, fracRaw: String, suffixRaw: String): String {
        val cleanWhole = wholeRaw.replace(",", "")
        val wholeVal = cleanWhole.toLongOrNull() ?: return "$symbol$wholeRaw"
        val suffix = when (suffixRaw.lowercase()) {
            "k" -> "thousand"
            "m" -> "million"
            "b" -> "billion"
            "t" -> "trillion"
            "thousand", "million", "billion", "trillion" -> suffixRaw.lowercase()
            else -> ""
        }
        val isSingular = suffix.isEmpty() && wholeVal == 1L && fracRaw.isEmpty()
        val (unitSingular, unitPlural, subSingular, subPlural) = when (symbol) {
            "$" -> CurrencyUnit("dollar", "dollars", "cent", "cents")
            "£" -> CurrencyUnit("pound", "pounds", "penny", "pence")
            "€" -> CurrencyUnit("euro", "euros", "cent", "cents")
            "¥" -> CurrencyUnit("yen", "yen", "", "")
            else -> CurrencyUnit("dollar", "dollars", "cent", "cents")
        }
        val mainUnit = if (isSingular) unitSingular else unitPlural
        if (suffix.isNotEmpty()) {
            val numberWord = if (fracRaw.isNotEmpty()) {
                "${integerToWords(wholeVal)} point ${digitsToWords(fracRaw)}"
            } else {
                integerToWords(wholeVal)
            }
            return "$numberWord $suffix $mainUnit"
        }
        val base = "${integerToWords(wholeVal)} $mainUnit"
        if (fracRaw.isEmpty() || subSingular.isEmpty()) return base
        val cents = (if (fracRaw.length == 1) "${fracRaw}0" else fracRaw).toIntOrNull() ?: return base
        if (cents == 0) return base
        val subUnit = if (cents == 1) subSingular else subPlural
        return "$base and ${integerToWords(cents.toLong())} $subUnit"
    }

    private fun expandUnit(unit: String, singular: Boolean): String = when (unit) {
        "km" -> if (singular) "kilometer" else "kilometers"
        "kg" -> if (singular) "kilogram" else "kilograms"
        "cm" -> if (singular) "centimeter" else "centimeters"
        "mm" -> if (singular) "millimeter" else "millimeters"
        "mg" -> if (singular) "milligram" else "milligrams"
        "ml" -> if (singular) "milliliter" else "milliliters"
        "ms" -> if (singular) "millisecond" else "milliseconds"
        "m" -> if (singular) "meter" else "meters"
        "mph" -> "miles per hour"
        "kph" -> "kilometers per hour"
        "°F" -> if (singular) "degree Fahrenheit" else "degrees Fahrenheit"
        "°C" -> if (singular) "degree Celsius" else "degrees Celsius"
        "°" -> if (singular) "degree" else "degrees"
        else -> unit
    }

    private fun decimalOrIntToWords(raw: String): String {
        val parts = raw.split('.')
        val whole = parts[0].toLongOrNull() ?: return raw
        return if (parts.size == 2) {
            "${integerToWords(whole)} point ${digitsToWords(parts[1])}"
        } else {
            integerToWords(whole)
        }
    }

    internal fun yearToWords(year: Int): String = when {
        year == 2000 -> "two thousand"
        year in 2001..2009 -> "two thousand ${integerToWords((year - 2000).toLong())}"
        year % 100 == 0 -> "${integerToWords((year / 100).toLong())} hundred"
        year % 100 < 10 -> "${integerToWords((year / 100).toLong())} oh ${integerToWords((year % 100).toLong())}"
        else -> "${integerToWords((year / 100).toLong())} ${integerToWords((year % 100).toLong())}"
    }

    internal fun integerToWords(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) return "minus ${integerToWords(-n)}"
        val parts = mutableListOf<String>()
        var rem = n
        for ((scale, label) in SCALES) {
            if (rem >= scale) {
                parts.add("${integerToWords(rem / scale)} $label")
                rem %= scale
            }
        }
        if (rem >= 100L) {
            parts.add("${ONES[(rem / 100L).toInt()]} hundred")
            rem %= 100L
        }
        if (rem >= 20L) {
            parts.add(TENS[(rem / 10L).toInt()])
            rem %= 10L
        }
        if (rem > 0L) {
            parts.add(ONES[rem.toInt()])
        }
        return parts.joinToString(" ")
    }

    internal fun ordinalToWords(n: Long): String {
        if (n <= 0L) return integerToWords(n)
        val cardinal = integerToWords(n)
        val lastSpace = cardinal.lastIndexOf(' ')
        val prefix = if (lastSpace >= 0) cardinal.substring(0, lastSpace + 1) else ""
        val last = if (lastSpace >= 0) cardinal.substring(lastSpace + 1) else cardinal
        val ordinalLast = when (last) {
            "one" -> "first"
            "two" -> "second"
            "three" -> "third"
            "five" -> "fifth"
            "eight" -> "eighth"
            "nine" -> "ninth"
            "twelve" -> "twelfth"
            else -> if (last.endsWith('y')) last.dropLast(1) + "ieth" else last + "th"
        }
        return prefix + ordinalLast
    }

    private fun digitsToWords(digits: String): String =
        digits.map { ch ->
            if (ch.isDigit()) {
                val d = ch - '0'
                if (d == 0) "zero" else ONES[d]
            } else {
                ch.toString()
            }
        }.joinToString(" ")

    private fun parseRoman(roman: String): Int? {
        var total = 0
        var prev = 0
        for (i in roman.length - 1 downTo 0) {
            val v = when (roman[i]) {
                'I' -> 1
                'V' -> 5
                'X' -> 10
                else -> return null
            }
            if (v < prev) total -= v else {
                total += v
                prev = v
            }
        }
        return total.takeIf { it in 1..39 }
    }

    private data class CurrencyUnit(
        val singular: String,
        val plural: String,
        val subSingular: String,
        val subPlural: String
    )
}
