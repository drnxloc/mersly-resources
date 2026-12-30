package com.mersly.tts.supertonic

import com.mersly.tts.splitSpeechSentences

/**
 * Text normalization, chunking, and Unicode code-point encoding for Supertonic-architecture models
 * (both Supertonic 3 and KorvaTTS). Ported from upstream `text_processor.py`.
 */
object SupertonicTextProcessor {
    val AVAILABLE_LANGS: Set<String> = setOf(
        "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi",
        "hr", "hu", "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv",
        "tr", "uk", "vi", "na"
    )

    private val CHAR_REPLACEMENTS: Map<Char, String> = mapOf(
        '\u2013' to "-",
        '\u2011' to "-",
        '\u2014' to "-",
        '_' to " ",
        '\u201C' to "\"",
        '\u201D' to "\"",
        '\u2018' to "'",
        '\u2019' to "'",
        '\u00B4' to "'",
        '`' to "'",
        '[' to " ",
        ']' to " ",
        '|' to " ",
        '/' to " ",
        '#' to " ",
        '\u2192' to " ",
        '\u2190' to " "
    )

    private val STRIP_CHARS: Set<Char> = setOf('\u2665', '\u2606', '\u2661', '\u00A9', '\\')

    private val EXPR_REPLACEMENTS: List<Pair<String, String>> = listOf(
        "@" to " at ",
        "e.g.," to "for example, ",
        "i.e.," to "that is, "
    )

    private val TRAILING_PUNCT: Set<Char> = setOf(
        '.', '!', '?', ';', ':', ',', '\'', '"', ')', ']', '}',
        '\u2026', '\u3002', '\u300D', '\u300F', '\u3011', '\u3009', '\u300B', '\u203A', '\u00BB'
    )

    private val SPACE_BEFORE_PUNCT_RE = Regex("""\s+([,.!?;:'])""")
    private val MULTI_SPACE_RE = Regex("""\s+""")

    /** Maps an app language code or BCP-47 tag to a Supertonic language tag. */
    fun resolveLang(language: String?, fallback: String): String {
        if (language.isNullOrBlank()) return fallback
        val clean = language.trim().replace('_', '-').lowercase()
        val mapped = when {
            clean == "es-la" || clean == "es-mx" || clean == "es-419" -> "es"
            clean == "pt-br" -> "pt"
            else -> clean.substringBefore('-')
        }
        return if (mapped in AVAILABLE_LANGS) mapped else fallback
    }

    /** Cleans raw text using NFKD decomposition and wraps it in `<lang>...</lang>`. */
    fun normalizeText(text: String, lang: String, nfkd: (String) -> String): String {
        val tag = if (lang in AVAILABLE_LANGS) lang else "na"
        var s = stripEmojis(nfkd(text))
        val replaced = StringBuilder(s.length)
        for (ch in s) {
            if (ch in STRIP_CHARS) continue
            replaced.append(CHAR_REPLACEMENTS[ch] ?: ch)
        }
        s = replaced.toString()
        for ((src, dst) in EXPR_REPLACEMENTS) {
            s = s.replace(src, dst)
        }
        s = SPACE_BEFORE_PUNCT_RE.replace(s, "$1")
        for (dup in listOf("\"\"", "''", "``")) {
            val single = dup[0].toString()
            while (dup in s) {
                s = s.replace(dup, single)
            }
        }
        s = MULTI_SPACE_RE.replace(s, " ").trim()
        if (s.isNotEmpty() && s.last() !in TRAILING_PUNCT) {
            s += "."
        }
        return "<$tag>$s</$tag>"
    }

    /** Encodes a single normalized text into `(textIds, textMask)` of equal length. */
    fun encode(
        text: String,
        lang: String,
        indexer: IntArray,
        nfkd: (String) -> String
    ): Pair<LongArray, FloatArray> {
        val wrapped = normalizeText(text, lang, nfkd)
        val ids = ArrayList<Long>(wrapped.length)
        var i = 0
        while (i < wrapped.length) {
            val cp = codePointAt(wrapped, i)
            val charCount = if (cp > 0xFFFF) 2 else 1
            if (cp < indexer.size && indexer[cp] >= 0) {
                ids.add(indexer[cp].toLong())
            }
            i += charCount
        }
        val idArray = LongArray(ids.size) { ids[it] }
        val maskArray = FloatArray(ids.size) { 1.0f }
        return idArray to maskArray
    }

    /** Splits long text into sentence-aligned chunks no longer than [maxLen] characters. */
    fun chunkText(text: String, maxLen: Int = 300): List<String> {
        val limit = maxLen.coerceAtLeast(1)
        val sentences = splitSpeechSentences(text)
        if (sentences.isEmpty()) return emptyList()
        val chunks = mutableListOf<String>()
        var current = ""
        for (sentence in sentences) {
            for (piece in splitLongSentence(sentence, limit)) {
                val candidateLen = if (current.isEmpty()) piece.length else current.length + 1 + piece.length
                if (candidateLen <= limit) {
                    current = if (current.isEmpty()) piece else "$current $piece"
                } else {
                    if (current.isNotEmpty()) chunks.add(current)
                    current = piece
                }
            }
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }

    private fun splitLongSentence(sentence: String, maxLen: Int): List<String> {
        if (sentence.length <= maxLen) return listOf(sentence)
        val words = sentence.split(MULTI_SPACE_RE).filter { it.isNotEmpty() }
        val pieces = mutableListOf<String>()
        var current = ""
        for (word in words) {
            if (current.isNotEmpty() && current.length + 1 + word.length > maxLen) {
                pieces.add(current)
                current = word
            } else {
                current = if (current.isEmpty()) word else "$current $word"
            }
        }
        if (current.isNotEmpty()) pieces.add(current)
        val result = mutableListOf<String>()
        for (piece in pieces) {
            if (piece.length <= maxLen) {
                result.add(piece)
            } else {
                var start = 0
                while (start < piece.length) {
                    val end = minOf(start + maxLen, piece.length)
                    result.add(piece.substring(start, end))
                    start = end
                }
            }
        }
        return result
    }

    private fun stripEmojis(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = codePointAt(text, i)
            val charCount = if (cp > 0xFFFF) 2 else 1
            if (!isEmojiCodePoint(cp)) {
                out.append(text, i, i + charCount)
            }
            i += charCount
        }
        return out.toString()
    }

    private fun codePointAt(text: String, index: Int): Int {
        val first = text[index]
        if (first.isHighSurrogate() && index + 1 < text.length) {
            val second = text[index + 1]
            if (second.isLowSurrogate()) {
                return 0x10000 + ((first.code - 0xD800) shl 10) + (second.code - 0xDC00)
            }
        }
        return first.code
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F ||
            cp in 0x1F300..0x1F5FF ||
            cp in 0x1F680..0x1F6FF ||
            cp in 0x1F700..0x1F77F ||
            cp in 0x1F780..0x1F7FF ||
            cp in 0x1F800..0x1F8FF ||
            cp in 0x1F900..0x1F9FF ||
            cp in 0x1FA00..0x1FA6F ||
            cp in 0x1FA70..0x1FAFF ||
            cp in 0x2600..0x26FF ||
            cp in 0x2700..0x27BF ||
            cp in 0x1F1E6..0x1F1FF
}
