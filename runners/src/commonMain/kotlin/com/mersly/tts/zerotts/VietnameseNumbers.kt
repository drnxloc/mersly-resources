package com.mersly.tts.zerotts

/**
 * Vietnamese number words. A port of the number part of `text_norm/vi_normalizer.py` in zeroweight-ai/ZeroTTS
 * (commit 319c3e07, adapted from soe-vinorm, MIT; lines 71-220): chunks of three digits, the mười/lăm/mốt/tư sandhi,
 * the decimal comma, and small arithmetic expressions.
 */
object VietnameseNumbers {
    private val digits = mapOf(
        '0' to "không", '1' to "một", '2' to "hai", '3' to "ba", '4' to "bốn",
        '5' to "năm", '6' to "sáu", '7' to "bảy", '8' to "tám", '9' to "chín", ',' to "phẩy"
    )
    private val unitSingle = listOf("", "mươi", "trăm")
    private val unitTriple = listOf("", "nghìn", "triệu", "tỷ", "nghìn tỷ", "triệu tỷ", "tỷ tỷ")
    private val operatorWords = mapOf('+' to "cộng", '-' to "trừ", '*' to "nhân", '/' to "chia", '^' to "mũ")
    private val numberRun = Regex("[-+]?[0-9.,]+")
    private val numberWithSpaces = Regex("\\s*([-+]?[0-9.,]+)\\s*")

    /** A number with more three-digit chunks than the scale table holds is read digit by digit. */
    private class NumberTooLarge : Exception()

    private fun applySandhi(text: String): String = text
        .replace("mười năm", "mười lăm")
        .replace("mươi năm", "mươi lăm")
        .replace("mươi bốn", "mươi tư")
        .replace("mươi một", "mươi mốt")
        .replace("linh bốn", "linh tư")

    /** Reads a run of characters one symbol at a time ("2024" -> "hai không hai bốn"). */
    fun expandDigit(text: String): String =
        text.replace(" ", "").map { digits[it] ?: it.toString() }.joinToString(" ")

    private fun splitChunks(number: String): List<String> {
        val chunks = mutableListOf<String>()
        var end = number.length
        while (end >= 3) {
            chunks.add(0, number.substring(end - 3, end))
            end -= 3
        }
        if (end > 0) chunks.add(0, number.substring(0, end))
        return chunks
    }

    private fun digitWord(c: Char): String = digits.getValue(c)

    private fun speakChunk(chunk: String, scaleIndex: Int): String {
        if (chunk == "000") return ""
        var result = ""
        var pos = chunk.length - 1
        while (pos >= 0) {
            val last = pos == chunk.length - 1
            val tens = pos == chunk.length - 2
            when {
                last && chunk[pos] == '0' && chunk.length > 1 -> Unit
                tens && (chunk[pos] == '1' || chunk[pos] == '0') -> result = speakTens(chunk, pos, result)
                else -> result = digitWord(chunk[pos]) + " " + unitSingle[chunk.length - pos - 1] +
                    (if (result.isNotEmpty()) " $result" else "")
            }
            pos--
        }
        if (scaleIndex >= unitTriple.size) throw NumberTooLarge()
        return listOf(result.trim(), unitTriple[scaleIndex]).joinToString(" ").trim()
    }

    // The tens place of a chunk: 1 reads "mười", 0 reads "linh" (and nothing at all in a leading position).
    private fun speakTens(chunk: String, pos: Int, result: String): String {
        val unit = chunk[pos + 1]
        return when {
            pos == 0 && chunk[pos] == '0' -> result
            chunk[pos] == '1' -> if (unit != '0') "mười ${digitWord(unit)}" else "mười"
            else -> if (unit != '0') "linh " + digitWord(unit) else ""
        }
    }

    /** Speaks an integer, a decimal, or a small arithmetic expression. */
    fun expand(input: String): String {
        var number = input
        return try {
            expandChecked(input) { number = it }
        } catch (_: NumberTooLarge) {
            expandDigit(number)
        } catch (_: IndexOutOfBoundsException) {
            expandDigit(number)
        }
    }

    private fun expandChecked(input: String, remember: (String) -> Unit): String {
        var number = input
        var sign = ""
        val first = number[0]
        if (first == '-' || first == '+') {
            sign = if (first == '+') "cộng" else "trừ"
            number = number.substring(1)
        }
        while (number.length > 1 && number[0] == '0' && number[1] in '0'..'9') number = number.substring(1)
        number = number.trim()
        remember(number)

        val matches = numberRun.findAll(number).map { it.value }.toList()
        if (matches.size > 1 || (matches.isNotEmpty() && matches[0] != number)) return expandExpression(number)

        number = number.filter { it in '0'..'9' || it == '.' || it == ',' }
        remember(number)
        val decimalPart: String
        val commas = number.count { it == ',' }
        val dots = number.count { it == '.' }
        if (commas == 1) {
            number = number.replace(".", "")
            decimalPart = "phẩy " + expandDigit(number.substringAfterLast(','))
            number = number.split(',').dropLast(1).joinToString("")
        } else if (dots == 1 && number.length - number.indexOf('.') <= 3) {
            number = number.replace(",", "")
            decimalPart = "chấm " + expandDigit(number.substringAfterLast('.'))
            number = number.split('.').dropLast(1).joinToString("")
        } else {
            number = number.replace(".", "")
            decimalPart = ""
        }
        remember(number)

        val chunks = splitChunks(number)
        val parts = chunks.mapIndexedNotNull { i, chunk -> speakChunk(chunk, chunks.size - i - 1).ifEmpty { null } }
        return "$sign ${applySandhi(parts.joinToString(" "))} $decimalPart".trim()
    }

    // More than one number in the string: speak each, then turn the operators between them into words.
    private fun expandExpression(number: String): String {
        val spoken = numberWithSpaces.replace(number) { " ${expand(it.groupValues[1])} " }.trim()
        return spoken.map { operatorWords[it] ?: it.toString() }.joinToString("")
    }
}
