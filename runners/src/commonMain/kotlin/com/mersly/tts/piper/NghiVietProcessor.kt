package com.mersly.tts.piper

/**
 * Vietnamese text preprocessor ported from `nghimestudio/nghitts` and `nghimestudio/vietnormalizer`.
 * Handles text cleaning, address numbers, year/date/percentage ranges, dates, times, ordinals,
 * thousand separators, currency, percentages, phone numbers, decimals, measurement units,
 * Roman numerals, and standalone numbers.
 */
object NghiVietProcessor {

    private val digits = mapOf(
        '0' to "không", '1' to "một", '2' to "hai", '3' to "ba", '4' to "bốn",
        '5' to "năm", '6' to "sáu", '7' to "bảy", '8' to "tám", '9' to "chín"
    )

    private val teens = mapOf(
        10 to "mười", 11 to "mười một", 12 to "mười hai", 13 to "mười ba",
        14 to "mười bốn", 15 to "mười lăm", 16 to "mười sáu", 17 to "mười bảy",
        18 to "mười tám", 19 to "mười chín"
    )

    private val tensWords = mapOf(
        2 to "hai mươi", 3 to "ba mươi", 4 to "bốn mươi", 5 to "năm mươi",
        6 to "sáu mươi", 7 to "bảy mươi", 8 to "tám mươi", 9 to "chín mươi"
    )

    private val ordinalMap = mapOf(
        "1" to "nhất", "2" to "hai", "3" to "ba", "4" to "tư", "5" to "năm",
        "6" to "sáu", "7" to "bảy", "8" to "tám", "9" to "chín", "10" to "mười"
    )

    private val romanValues = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100)

    private val unitMap = linkedMapOf(
        // Speed & compound units first (longest match)
        "km/h" to "ki-lô-mét trên giờ",
        "mm/h" to "mi-li-mét trên giờ",
        "cm/s" to "xăng-ti-mét trên giây",
        "inch" to "in",
        "kmh" to "ki-lô-mét trên giờ",
        "m/s" to "mét trên giây",
        "km²" to "ki-lô-mét vuông",
        "km2" to "ki-lô-mét vuông",
        "cm²" to "xăng-ti-mét vuông",
        "cm2" to "xăng-ti-mét vuông",
        "cm³" to "xăng-ti-mét khối",
        "cm3" to "xăng-ti-mét khối",
        "km³" to "ki-lô-mét khối",
        "km3" to "ki-lô-mét khối",
        "dam" to "đề-ca-mét",
        "sec" to "giây",
        "min" to "phút",
        "hrs" to "giờ",
        "tấn" to "tấn",
        "yến" to "yến",
        "lạng" to "lạng",
        "lít" to "lít",
        "°Re" to "độ Re",
        "°Ro" to "độ Ro",
        "cm" to "xăng-ti-mét",
        "mm" to "mi-li-mét",
        "km" to "ki-lô-mét",
        "dm" to "đề-xi-mét",
        "hm" to "héc-tô-mét",
        "kg" to "ki-lô-gam",
        "mg" to "mi-li-gam",
        "ml" to "mi-li-lít",
        "m²" to "mét vuông",
        "m2" to "mét vuông",
        "m³" to "mét khối",
        "m3" to "mét khối",
        "ha" to "héc-ta",
        "hr" to "giờ",
        "ms" to "mét trên giây",
        "°C" to "độ xê",
        "°F" to "độ ép",
        "°K" to "độ ca",
        "°R" to "độ rờ",
        "°N" to "độ en",
        "°D" to "độ đê",
        "m" to "mét",
        "g" to "gam",
        "t" to "tấn",
        "l" to "lít",
        "s" to "giây",
        "h" to "giờ"
    )

    private val unitPatterns: List<Pair<String, Regex>> = unitMap.keys
        .sortedByDescending { it.length }
        .map { unit ->
            val escaped = Regex.escape(unit)
            val pattern = if (unit.length == 1) {
                Regex("""(\d+)\s*$escaped(?!\s*[a-zA-Zà-ỹ])(?=\s*[^a-zA-Zà-ỹ]|$)""", RegexOption.IGNORE_CASE)
            } else {
                Regex("""(\d+)\s*$escaped(?=\s|[^\w]|$)""", RegexOption.IGNORE_CASE)
            }
            unit to pattern
        }

    // URL / email / punctuation / cleanup patterns
    private val urlHttpPattern = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val urlWwwPattern = Regex("""www\.\S+""", RegexOption.IGNORE_CASE)
    private val emailPattern = Regex("""\S+@\S+\.\S+""")
    private val doubleQuotesPattern = Regex("""[“”„‟]""")
    private val singleQuotesPattern = Regex("""[‘’‚‛]""")
    private val dashVariantsPattern = Regex("""[–—−]""")
    private val multiDotsPattern = Regex("""\.{3,}""")
    private val repeatedPunctPattern = Regex("""([!?.]){2,}""")
    private val stripSymbolsPattern = Regex("""[\\()¯"]""")
    private val spaceEmDashPattern = Regex("""\s—""")
    private val loneUnderscorePattern = Regex("""\b_\b""")
    private val nonLatinKeepPattern = Regex("""[^\u0000-\u024F\u1E00-\u1EFF]""")
    private val whitespacePattern = Regex("""\s+""")

    // Address number patterns
    private val addressKeywordPattern = Regex(
        """(số|nhà|đường|hẻm|ngõ|ngách|kiệt|phố)\s+(\d+(?:/\d+)+)""",
        RegexOption.IGNORE_CASE
    )
    private val address3PartPattern = Regex("""(?<![\w\u00C0-\u1EFF])(\d+)/(\d+)/(\d{1,3})(?![\w\u00C0-\u1EFF])""")
    private val addressBigNumPattern = Regex("""(?<![\w\u00C0-\u1EFF])(\d{3,})/(\d+)(?![\w\u00C0-\u1EFF])""")

    // Year range & percentage patterns
    private val yearRangePattern = Regex("""(\d{4})\s*[-–—]\s*(\d{4})""")
    private val percentageRangePattern = Regex("""(\d+)\s*[-–—]\s*(\d+)\s*%""")
    private val percentageDecimalPattern = Regex("""(\d+),(\d+)\s*%""")
    private val percentagePattern = Regex("""(\d+)\s*%""")

    // Date patterns
    private val dateNgayRangePattern = Regex(
        """ngày\s+(\d{1,2})\s*[-–—]\s*(\d{1,2})\s*[/-]\s*(\d{1,2})(?:\s*[/-]\s*(\d{4}))?"""
    )
    private val dateRangePattern = Regex(
        """(\d{1,2})\s*[-–—]\s*(\d{1,2})\s*[/-]\s*(\d{1,2})(?:\s*[/-]\s*(\d{4}))?"""
    )
    private val monthRangePattern = Regex("""(\d{1,2})\s*[-–—]\s*(\d{1,2})\s*[/-]\s*(\d{4})""")
    private val dateSinhPattern = Regex("""(Sinh|sinh)\s+ngày\s+(\d{1,2})[/-](\d{1,2})[/-](\d{4})""")
    private val dateFullPattern = Regex("""(\d{1,2})[/-](\d{1,2})[/-](\d{4})""")
    private val dateMonthYearPattern = Regex("""(?:tháng\s+)?(\d{1,2})\s*[/-]\s*(\d{4})(?![/-]\d)""")
    private val dateDayMonthPattern = Regex("""(\d{1,2})\s*[/-]\s*(\d{1,2})(?![/-]\d)(?!\d+\s*%)""")
    private val dateXThangYPattern = Regex("""(\d+)\s*tháng\s*(\d+)""")
    private val dateThangXPattern = Regex("""tháng\s*(\d+)""")
    private val dateNgayXPattern = Regex("""ngày\s*(\d+)""")

    // Time patterns
    private val timeHmsPattern = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))?""")
    private val timeHhmmPattern = Regex("""(\d{1,2})h(\d{2})(?![a-zà-ỹ])""", RegexOption.IGNORE_CASE)
    private val timeHPattern = Regex("""(\d{1,2})h(?![a-zà-ỹ\d])""", RegexOption.IGNORE_CASE)
    private val timeGioPhutPattern = Regex("""(\d+)\s*giờ\s*(\d+)\s*phút""")
    private val timeGioPattern = Regex("""(\d+)\s*giờ(?!\s*\d)""")

    // Ordinals, numbers, currency, phones, Roman numerals
    private val ordinalPattern = Regex("""(thứ|lần|bước|phần|chương|tập|số)\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val thousandSepPattern = Regex("""(\d{1,3}(?:\.\d{3})+)(?=\s|$|[^\d.,])""")
    private val currencyVndPattern1 = Regex(
        """(\d+(?:,\d+)?)\s*(?:đồng|VND|vnđ)(?![\w\u00C0-\u1EFF])""",
        RegexOption.IGNORE_CASE
    )
    private val currencyVndPattern2 = Regex("""(\d+(?:,\d+)?)đ(?![a-zà-ỹ])""", RegexOption.IGNORE_CASE)
    private val currencyUsdPattern1 = Regex("""\$\s*(\d+(?:,\d+)?)""")
    private val currencyUsdPattern2 = Regex("""(\d+(?:,\d+)?)\s*(?:USD|\$)""", RegexOption.IGNORE_CASE)
    private val phoneVnPattern = Regex("""0\d{9,10}""")
    private val phoneIntlPattern = Regex("""\+84\d{9,10}""")
    private val decimalPattern = Regex("""(\d+),(\d+)(?=\s|$|[^\d,])""")
    private val romanNumeralPattern = Regex("""(?<![\w\u00C0-\u1EFF])([IVXLC]{2,})(?![\w\u00C0-\u1EFF])""")
    private val standaloneNumberPattern = Regex("""(?<![\w\u00C0-\u1EFF])\d+(?![\w\u00C0-\u1EFF])""")
    private val leadingZerosPattern = Regex("""^0+""")

    fun processVietnameseText(text: String, nfc: (String) -> String = { it }): String {
        if (text.isBlank()) return ""
        var out = nfc(text)
        out = removeSpecialChars(out)
        out = normalizePunctuation(out)
        out = cleanTextForTts(out)
        out = convertAddressNumber(out)
        out = convertYearRange(out)
        out = convertPercentageRanges(out)
        out = convertDate(out)
        out = convertTime(out)
        out = convertOrdinal(out)
        out = removeThousandSeparators(out)
        out = convertCurrency(out)
        out = convertPercentage(out)
        out = convertPhoneNumber(out)
        out = convertDecimal(out)
        out = convertMeasurementUnits(out)
        out = convertRomanNumerals(out)
        out = convertStandaloneNumbers(out)
        return whitespacePattern.replace(out, " ").trim()
    }

    fun numberToWords(raw: String): String {
        val trimmed = raw.trim()
        val stripped = leadingZerosPattern.replace(trimmed, "").ifEmpty { "0" }
        val num = if (trimmed.startsWith("-")) null else stripped.toLongOrNull()
        return when {
            trimmed.startsWith("-") -> "âm " + numberToWords(trimmed.drop(1))
            num == null -> spellDigits(stripped)
            num == 0L -> "không"
            num < 10L -> digits[num.toString()[0]] ?: stripped
            num < 20L -> teens[num.toInt()] ?: stripped
            num < 100L -> formatTens(num.toInt())
            num < 1000L -> formatHundreds(num.toInt())
            num < 1_000_000L -> formatScale(num, 1_000L, "nghìn")
            num < 1_000_000_000L -> formatScale(num, 1_000_000L, "triệu")
            num < 1_000_000_000_000L -> formatScale(num, 1_000_000_000L, "tỷ")
            else -> spellDigits(stripped)
        }
    }

    private fun formatTens(num: Int): String {
        val ten = tensWords[num / 10].orEmpty()
        return when (val unit = num % 10) {
            0 -> ten
            1 -> "$ten mốt"
            4 -> "$ten tư"
            5 -> "$ten lăm"
            else -> "$ten ${digits[unit.digitToChar()]}"
        }
    }

    private fun formatHundreds(num: Int): String {
        val prefix = "${digits[(num / 100).digitToChar()]} trăm"
        val rem = num % 100
        return when {
            rem == 0 -> prefix
            rem < 10 -> "$prefix lẻ ${digits[rem.digitToChar()]}"
            else -> "$prefix ${numberToWords(rem.toString())}"
        }
    }

    private fun formatScale(num: Long, divisor: Long, label: String): String {
        val prefix = "${numberToWords((num / divisor).toString())} $label"
        val rem = num % divisor
        return when {
            rem == 0L -> prefix
            rem < 10L -> "$prefix không trăm lẻ ${digits[rem.toInt().digitToChar()]}"
            rem < 100L -> "$prefix không trăm ${numberToWords(rem.toString())}"
            else -> "$prefix ${numberToWords(rem.toString())}"
        }
    }

    private fun spellDigits(str: String): String =
        str.mapNotNull { ch -> digits[ch] }.joinToString(" ")

    private fun removeSpecialChars(text: String): String {
        var out = urlHttpPattern.replace(text, "")
        out = urlWwwPattern.replace(out, "")
        out = emailPattern.replace(out, "")
        return out
            .replace("&", " và ")
            .replace("@", " a còng ")
            .replace("#", " thăng ")
            .replace("*", "")
            .replace("_", " ")
            .replace("~", "")
            .replace("`", "")
            .replace("^", "")
    }

    private fun normalizePunctuation(text: String): String {
        var out = doubleQuotesPattern.replace(text, "\"")
        out = singleQuotesPattern.replace(out, "'")
        out = spaceEmDashPattern.replace(out, ".")
        out = dashVariantsPattern.replace(out, "-")
        out = out.replace("…", "...")
        out = multiDotsPattern.replace(out, "...")
        out = repeatedPunctPattern.replace(out, "$1")
        return out
    }

    private fun cleanTextForTts(text: String): String {
        var out = stripEmojis(text)
        out = stripSymbolsPattern.replace(out, "")
        out = loneUnderscorePattern.replace(out, " ")
        out = nonLatinKeepPattern.replace(out, "")
        return out.trim()
    }

    private fun stripEmojis(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                val cp = ((ch.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) + 0x10000
                if (!isEmojiCodePoint(cp)) {
                    sb.append(ch).append(text[i + 1])
                }
                i += 2
            } else {
                if (!isEmojiCodePoint(ch.code)) sb.append(ch)
                i += 1
            }
        }
        return sb.toString()
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F ||
            cp in 0x1F300..0x1F5FF ||
            cp in 0x1F680..0x1F6FF ||
            cp in 0x1F1E0..0x1F1FF ||
            cp in 0x2600..0x26FF ||
            cp in 0x2700..0x27BF ||
            cp in 0x1F900..0x1F9FF ||
            cp in 0x1F018..0x1F270 ||
            cp in 0x238C..0x2454 ||
            cp in 0x20D0..0x20FF ||
            cp == 0xFE0F ||
            cp == 0x200D

    private fun convertAddressNumber(text: String): String {
        var out = addressKeywordPattern.replace(text) { m ->
            "${m.groupValues[1]} ${readAddressParts(m.groupValues[2])}"
        }
        out = address3PartPattern.replace(out) { m ->
            readAddressParts("${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}")
        }
        out = addressBigNumPattern.replace(out) { m ->
            readAddressParts("${m.groupValues[1]}/${m.groupValues[2]}")
        }
        return out
    }

    private fun readAddressParts(parts: String): String =
        parts.split('/').joinToString(" trên ") { numberToWords(it) }

    private fun convertYearRange(text: String): String =
        yearRangePattern.replace(text) { m ->
            "${numberToWords(m.groupValues[1])} đến ${numberToWords(m.groupValues[2])}"
        }

    private fun convertPercentageRanges(text: String): String =
        percentageRangePattern.replace(text) { m ->
            "${numberToWords(m.groupValues[1])} đến ${numberToWords(m.groupValues[2])} phần trăm"
        }

    private fun convertDate(text: String): String {
        var out = replaceDateRanges(text)
        out = dateSinhPattern.replace(out) { m ->
            val prefix = m.groupValues[1]
            val d = m.groupValues[2]
            val mo = m.groupValues[3]
            val y = m.groupValues[4]
            if (isValidDate(d, mo, y)) {
                "$prefix ngày ${numberToWords(d)} tháng ${numberToWords(mo)} năm ${numberToWords(y)}"
            } else {
                m.value
            }
        }
        out = dateFullPattern.replace(out) { m ->
            val (d, mo, y) = Triple(m.groupValues[1], m.groupValues[2], m.groupValues[3])
            if (isValidDate(d, mo, y)) {
                "ngày ${numberToWords(d)} tháng ${numberToWords(mo)} năm ${numberToWords(y)}"
            } else {
                m.value
            }
        }
        out = dateMonthYearPattern.replace(out) { m ->
            val mo = m.groupValues[1]
            val y = m.groupValues[2]
            if (isValidMonth(mo) && (y.toIntOrNull() ?: 0) in 1000..9999) {
                "tháng ${numberToWords(mo)} năm ${numberToWords(y)}"
            } else {
                m.value
            }
        }
        out = dateDayMonthPattern.replace(out) { m ->
            val d = m.groupValues[1]
            val mo = m.groupValues[2]
            if (isValidDate(d, mo)) "${numberToWords(d)} tháng ${numberToWords(mo)}" else m.value
        }
        out = dateXThangYPattern.replace(out) { m ->
            val d = m.groupValues[1]
            val mo = m.groupValues[2]
            if (isValidDate(d, mo)) "ngày ${numberToWords(d)} tháng ${numberToWords(mo)}" else m.value
        }
        out = dateThangXPattern.replace(out) { m ->
            val mo = m.groupValues[1]
            if (isValidMonth(mo)) "tháng ${numberToWords(mo)}" else m.value
        }
        out = dateNgayXPattern.replace(out) { m ->
            val d = m.groupValues[1]
            if ((d.toIntOrNull() ?: 0) in 1..31) "ngày ${numberToWords(d)}" else m.value
        }
        return out
    }

    private fun replaceDateRanges(text: String): String {
        var out = dateNgayRangePattern.replace(text) { m ->
            formatDayRange(m, prefix = "ngày ")
        }
        out = dateRangePattern.replace(out) { m ->
            formatDayRange(m, prefix = "")
        }
        out = monthRangePattern.replace(out) { m ->
            val mo1 = m.groupValues[1]
            val mo2 = m.groupValues[2]
            val y = m.groupValues[3]
            if (isValidMonth(mo1) && isValidMonth(mo2) && (y.toIntOrNull() ?: 0) in 1000..9999) {
                "tháng ${numberToWords(mo1)} đến tháng ${numberToWords(mo2)} năm ${numberToWords(y)}"
            } else {
                m.value
            }
        }
        return out
    }

    private fun formatDayRange(m: MatchResult, prefix: String): String {
        val d1 = m.groupValues[1]
        val d2 = m.groupValues[2]
        val mo = m.groupValues[3]
        val y = m.groupValues[4].takeIf { it.isNotEmpty() }
        return if (isValidDate(d1, mo, y) && isValidDate(d2, mo, y)) {
            val base = "$prefix${numberToWords(d1)} đến ${numberToWords(d2)} tháng ${numberToWords(mo)}"
            if (y != null) "$base năm ${numberToWords(y)}" else base
        } else {
            m.value
        }
    }

    private fun isValidDate(day: String, month: String, year: String? = null): Boolean {
        val d = day.toIntOrNull()
        val m = month.toIntOrNull()
        val validYear = year == null || (year.toIntOrNull() ?: 0) in 1000..9999
        return d != null && m != null && d in 1..31 && m in 1..12 && validYear
    }

    private fun isValidMonth(month: String): Boolean = (month.toIntOrNull() ?: 0) in 1..12

    private fun convertTime(text: String): String {
        var out = timeHmsPattern.replace(text) { m ->
            val h = m.groupValues[1]
            val min = m.groupValues[2]
            val sec = m.groupValues[3]
            buildString {
                append(numberToWords(h)).append(" giờ")
                if (min.isNotEmpty()) append(' ').append(numberToWords(min)).append(" phút")
                if (sec.isNotEmpty()) append(' ').append(numberToWords(sec)).append(" giây")
            }
        }
        out = timeHhmmPattern.replace(out) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: -1
            val min = m.groupValues[2].toIntOrNull() ?: -1
            if (h in 0..23 && min in 0..59) {
                "${numberToWords(m.groupValues[1])} giờ ${numberToWords(m.groupValues[2])}"
            } else {
                m.value
            }
        }
        out = timeHPattern.replace(out) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: -1
            if (h in 0..23) "${numberToWords(m.groupValues[1])} giờ" else m.value
        }
        out = timeGioPhutPattern.replace(out) { m ->
            "${numberToWords(m.groupValues[1])} giờ ${numberToWords(m.groupValues[2])} phút"
        }
        out = timeGioPattern.replace(out) { m -> "${numberToWords(m.groupValues[1])} giờ" }
        return out
    }

    private fun convertOrdinal(text: String): String =
        ordinalPattern.replace(text) { m ->
            val prefix = m.groupValues[1]
            val num = m.groupValues[2]
            "$prefix ${ordinalMap[num] ?: numberToWords(num)}"
        }

    private fun removeThousandSeparators(text: String): String =
        thousandSepPattern.replace(text) { m -> m.value.replace(".", "") }

    private fun convertCurrency(text: String): String {
        var out = currencyVndPattern1.replace(text) { m ->
            "${numberToWords(m.groupValues[1].replace(",", ""))} đồng"
        }
        out = currencyVndPattern2.replace(out) { m ->
            "${numberToWords(m.groupValues[1].replace(",", ""))} đồng"
        }
        out = currencyUsdPattern1.replace(out) { m ->
            "${numberToWords(m.groupValues[1].replace(",", ""))} đô la"
        }
        out = currencyUsdPattern2.replace(out) { m ->
            "${numberToWords(m.groupValues[1].replace(",", ""))} đô la"
        }
        return out
    }

    private fun convertPercentage(text: String): String {
        var out = percentageRangePattern.replace(text) { m ->
            "${numberToWords(m.groupValues[1])} đến ${numberToWords(m.groupValues[2])} phần trăm"
        }
        out = percentageDecimalPattern.replace(out) { m ->
            val dec = leadingZerosPattern.replace(m.groupValues[2], "").ifEmpty { "0" }
            "${numberToWords(m.groupValues[1])} phẩy ${numberToWords(dec)} phần trăm"
        }
        out = percentagePattern.replace(out) { m -> "${numberToWords(m.groupValues[1])} phần trăm" }
        return out
    }

    private fun convertPhoneNumber(text: String): String {
        var out = phoneVnPattern.replace(text) { m -> spellDigits(m.value) }
        out = phoneIntlPattern.replace(out) { m -> spellDigits(m.value) }
        return out
    }

    private fun convertDecimal(text: String): String =
        decimalPattern.replace(text) { m ->
            val dec = leadingZerosPattern.replace(m.groupValues[2], "").ifEmpty { "0" }
            "${numberToWords(m.groupValues[1])} phẩy ${numberToWords(dec)}"
        }

    private fun convertMeasurementUnits(text: String): String {
        var out = text
        for ((unit, pattern) in unitPatterns) {
            val spoken = unitMap[unit] ?: continue
            out = pattern.replace(out) { m -> "${m.groupValues[1]} $spoken" }
        }
        return out
    }

    private fun convertRomanNumerals(text: String): String =
        romanNumeralPattern.replace(text) { m ->
            val roman = m.groupValues[1]
            val value = romanToInt(roman)
            if (value in 1..99 && intToRoman(value) == roman) numberToWords(value.toString()) else m.value
        }

    private fun romanToInt(s: String): Int {
        var total = 0
        var prev = 0
        for (i in s.lastIndex downTo 0) {
            val value = romanValues[s[i]] ?: return -1
            if (value < prev) total -= value else total += value
            prev = value
        }
        return total
    }

    private fun intToRoman(value: Int): String {
        val pairs = arrayOf(
            90 to "XC", 50 to "L", 40 to "XL", 10 to "X",
            9 to "IX", 5 to "V", 4 to "IV", 1 to "I"
        )
        var rem = value
        return buildString {
            for ((num, sym) in pairs) {
                while (rem >= num) {
                    append(sym)
                    rem -= num
                }
            }
        }
    }

    private fun convertStandaloneNumbers(text: String): String =
        standaloneNumberPattern.replace(text) { m -> numberToWords(m.value) }
}
