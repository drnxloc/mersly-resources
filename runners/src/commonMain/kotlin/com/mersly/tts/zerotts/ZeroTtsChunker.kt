package com.mersly.tts.zerotts

import com.mersly.tts.splitSpeechSentences
import com.mersly.tts.zerotts.ViNormalizer.Companion.SPACE

/**
 * Punctuation normalisation, sentence chunking and per-chunk punctuation clean-up. A port of `chunking.py` in
 * zeroweight-ai/ZeroTTS at commit 319c3e07 (lines 20-237). Chunks are sized by estimated duration: 15 seconds at 15
 * characters per second is 225 characters.
 */
object ZeroTtsChunker {
    private const val CHARS_PER_SECOND = 15.0
    private const val MAX_CHUNK_SECONDS = 15.0
    private val commaBreak = Regex("(?<=,)[$SPACE]+")
    private val paragraph = Regex("\n[$SPACE]*\n")
    private val newline = Regex("([^\n]?)[ \\t]*(?:\r?\n[ \\t]*)+")
    private val whitespace = Regex("[$SPACE]+")
    private val repeatComma = Regex("[$SPACE]*(?:,[$SPACE]*)+")
    private const val EXISTING_PUNCT = ".!?…,;:—–-\"')]}"
    private const val END_PUNCT = ".!?"
    private const val KEPT_MARKS = "-/.,:?@!\"'%"

    /** `;` becomes `,`; a newline becomes `. ` unless the line already ends in punctuation. */
    fun normalizePunctuation(text: String): String {
        if (text.isEmpty()) return text
        val semicolons = text.replace(';', ',')
        return newline.replace(semicolons) { match ->
            val previous = match.groupValues[1]
            when {
                previous.isEmpty() -> ""
                previous[0] in EXISTING_PUNCT -> "$previous "
                else -> "$previous. "
            }
        }.trim()
    }

    /** Splits [text] into speakable chunks: sentences, then commas, then words, then raw characters. */
    fun chunk(text: String): List<String> {
        val maxChars = maxOf(1, (MAX_CHUNK_SECONDS * CHARS_PER_SECOND).toInt())
        val atoms = splitSentences(text).flatMap { atomize(it, maxChars) }
        return pack(atoms, maxChars)
    }

    private fun splitSentences(text: String): List<String> =
        text.trim().takeIf { it.isNotEmpty() }
            ?.let { paragraph.split(it) }.orEmpty()
            .map { it.trim() }.filter { it.isNotEmpty() }
            .flatMap { para -> splitSpeechSentences(para) }

    // Greedily joins pieces (each at most maxChars) with a space, filling each chunk without passing maxChars.
    private fun pack(pieces: List<String>, maxChars: Int): List<String> {
        val chunks = mutableListOf<String>()
        var current = mutableListOf<String>()
        var currentLength = 0
        for (piece in pieces) {
            var pieceLength = piece.length + if (current.isNotEmpty()) 1 else 0
            if (current.isNotEmpty() && currentLength + pieceLength > maxChars) {
                chunks.add(current.joinToString(" "))
                current = mutableListOf()
                currentLength = 0
                pieceLength = piece.length
            }
            current.add(piece)
            currentLength += pieceLength
        }
        if (current.isNotEmpty()) chunks.add(current.joinToString(" "))
        return chunks
    }

    private fun splitByChars(text: String, maxChars: Int): List<String> = text.chunked(maxChars)

    private fun splitByWords(text: String, maxChars: Int): List<String> {
        val words = whitespace.split(text).filter { it.isNotEmpty() }
        return pack(words, maxChars).flatMap { if (it.length <= maxChars) listOf(it) else splitByChars(it, maxChars) }
    }

    // Breaks text down until every piece fits, preferring the least disruptive split: comma, word, character.
    private fun atomize(raw: String, maxChars: Int): List<String> {
        val text = raw.trim()
        val commaParts = commaBreak.split(text).map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            text.isEmpty() -> emptyList()
            text.length <= maxChars -> listOf(text)
            commaParts.size > 1 -> commaParts.flatMap { atomize(it, maxChars) }
            ' ' in text -> splitByWords(text, maxChars)
            else -> splitByChars(text, maxChars)
        }
    }

    /**
     * Downgrades every mid-segment mark except `- / . : ? ! " ' %` to a comma pause, keeps a final `.`, `!` or `?`,
     * and turns any other ending (comma, dash, stray symbol, nothing) into a single `.`.
     */
    fun cleanSegment(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return text
        var coreEnd = text.length
        while (coreEnd > 0 && !isWordChar(text[coreEnd - 1])) coreEnd--
        val trailing = text.substring(coreEnd).trimEnd()
        val endPunct = trailing.lastOrNull()?.takeIf { it in END_PUNCT } ?: '.'
        val core = repeatComma.replace(foldMarks(text.substring(0, coreEnd)), ", ").trim(' ', ',')
        return if (core.isEmpty()) "" else core + endPunct
    }

    // Every character that is not a word character, whitespace, or one of KEPT_MARKS becomes a comma. A character
    // class would do, but the Kotlin/Native regex engine mishandles a negated class this long.
    private fun foldMarks(text: String): String =
        text.map { if (isWordChar(it) || it.isWhitespace() || it in KEPT_MARKS) it else ',' }.joinToString("")

    // Python's `\w`: a letter, a number, or the underscore.
    private fun isWordChar(c: Char): Boolean = c == '_' || c.isLetterOrDigit() ||
        c.category.let { it == CharCategory.LETTER_NUMBER || it == CharCategory.OTHER_NUMBER }
}
