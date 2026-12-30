package com.mersly.tts.vieneu

import com.mersly.tts.isNonSentencePeriod

/**
 * Sentence splitting, chunk packing, gap classes and short-chunk merging for the VieNeu front-end. A port of the
 * Apache-2.0 `vieneu` 3.8.3 sources `vieneu_utils/core_utils.py` and `vieneu_utils/phonemize_text.py` (the line
 * ranges are in each function's comment). Only the text work is here; normalisation and phonemisation go through a
 * [G2pEngine]. Whitespace is Python's `str.isspace` and characters are compared one by one, so the JVM and
 * Kotlin/Native regex engines cannot differ.
 */
object VieneuChunker {
    const val MAX_CHARS = 140
    const val MIN_CHUNK_CHARS = 20

    const val GAP_PARA = "para"
    const val GAP_SENTENCE = "sentence"
    const val GAP_MINOR = "minor"

    private const val TAIL_SLACK = 15
    private val openToClose = mapOf(
        '(' to ')', '[' to ']', '{' to '}', '“' to '”', '‘' to '’', '«' to '»', '‹' to '›', '「' to '」', '『' to '』'
    )
    private val closers = openToClose.values.toSet()
    private const val SYMMETRIC_QUOTE = '"'
    private const val SENTENCE_END = ".!?…"
    private const val TRAILING_CLOSE_EXTRA = "\"'’”"
    private const val MINOR_PUNCT = ",;:-–—"
    private const val CONNECTOR_STRIP = "\"'“”‘’()[]«»…"
    private const val EMOTION_OPEN = "<|emotion_"
    private const val EN_OPEN = "<en>"
    private const val EN_CLOSE = "</en>"
    private val connectorWords = "và nhưng hoặc song rồi nên vì nếu khi để do bởi".split(' ').toSet()
    private val connectorPairs = setOf(
        "sau" to "khi", "trước" to "khi", "trong" to "khi", "mỗi" to "khi", "đến" to "khi", "tới" to "khi",
        "cho" to "nên", "cho" to "đến", "bởi" to "vì", "nếu" to "như", "tuy" to "nhiên", "thế" to "nhưng",
        "vì" to "vậy", "vì" to "thế", "do" to "đó", "sau" to "đó"
    )
    private val numberWords = (
        "không một mốt hai ba bốn tư năm lăm sáu bảy tám chín mười mươi trăm nghìn ngàn " +
            "triệu tỷ tỉ linh lẻ phẩy chấm"
        ).split(' ').toSet()
    private val emotionToken = Regex("<\\|emotion_[0-9]+\\|>")

    // Python's str.isspace; Kotlin's isWhitespace covers the Unicode space separators and the C0 separators.
    private fun isSpace(c: Char): Boolean = c.isWhitespace() || c == '\u0085'

    private fun strip(s: String): String = s.trim { isSpace(it) }

    /** `split_into_sentences` (core_utils.py:290-350): cuts at `.!?…` outside brackets and quotes. */
    fun splitIntoSentences(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val (sentences, balanced) = scanSentences(text, quoteAware = true)
        return if (balanced) sentences else scanSentences(text, quoteAware = false).first
    }

    // `_scan_sentences` (core_utils.py:290-338).
    private fun scanSentences(text: String, quoteAware: Boolean): Pair<List<String>, Boolean> {
        val sentences = mutableListOf<String>()
        val n = text.length
        var start = 0
        var i = 0
        var depth = 0
        var inQuote = false
        while (i < n) {
            val ch = text[i]
            when {
                quoteAware && ch == SYMMETRIC_QUOTE -> inQuote = !inQuote
                quoteAware && ch in openToClose -> depth++
                quoteAware && ch in closers -> if (depth > 0) depth--
                ch in SENTENCE_END && depth == 0 && !inQuote -> {
                    var j = i + 1
                    while (j < n && text[j] in SENTENCE_END) j++
                    while (j < n && (text[j] in closers || text[j] in TRAILING_CLOSE_EXTRA)) j++
                    // A boundary only before whitespace or the end, so "3.5 triệu" stays whole,
                    // and never inside English abbreviations/titles like "Mr. Smith" or "Ms. Lan".
                    val nonSentenceDot = ch == '.' && j == i + 1 && isNonSentencePeriod(text, i)
                    if (!nonSentenceDot && (j >= n || isSpace(text[j]))) {
                        sentences.add(text.substring(start, j))
                        start = j
                    }
                    i = j
                    continue
                }
            }
            i++
        }
        if (start < n) sentences.add(text.substring(start))
        val stripped = sentences.map { strip(it) }.filter { it.isNotEmpty() }
        return stripped to (depth == 0 && !inQuote)
    }

    /** `_tokenize_keep_en` (core_utils.py:20-22): words, with a whole `<en>...</en>` span as one token. */
    private fun tokenizeKeepEn(s: String): List<String> {
        val tokens = mutableListOf<String>()
        var i = 0
        while (i < s.length) {
            if (isSpace(s[i])) {
                i++
                continue
            }
            val close = if (s.startsWith(EN_OPEN, i, ignoreCase = true)) {
                s.indexOf(EN_CLOSE, i + EN_OPEN.length, ignoreCase = true)
            } else {
                -1
            }
            val end = if (close >= 0) {
                close + EN_CLOSE.length
            } else {
                var j = i
                while (j < s.length && !isSpace(s[j])) j++
                j
            }
            tokens.add(s.substring(i, end))
            i = end
        }
        return tokens
    }

    // `RE_MINOR_PUNCT.split` (core_utils.py:25): cuts at a whitespace run that follows `, ; : - – —`.
    private fun splitMinor(s: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < s.length) {
            if (i > 0 && isSpace(s[i]) && s[i - 1] in MINOR_PUNCT) {
                var j = i
                while (j < s.length && isSpace(s[j])) j++
                parts.add(s.substring(start, i))
                start = j
                i = j
            } else {
                i++
            }
        }
        parts.add(s.substring(start))
        return parts
    }

    private fun connectorKey(token: String): String = token.trim { it in CONNECTOR_STRIP }.lowercase()

    private fun tailSlack(maxChars: Int): Int = minOf(TAIL_SLACK, maxChars / 8)

    // `_fits` (core_utils.py:411-416): whether addLen more characters fit, with the tail slack.
    private fun fits(curLen: Int, addLen: Int, maxChars: Int): Boolean {
        val total = if (curLen > 0) curLen + 1 + addLen else addLen
        val slack = tailSlack(maxChars)
        return total <= maxChars || (addLen <= slack && total <= maxChars + slack)
    }

    private fun isNumberWord(token: String): Boolean {
        val key = connectorKey(token)
        return key in numberWords || (key.isNotEmpty() && key.all { it.isDigit() })
    }

    private fun spanLen(words: List<String>, start: Int, end: Int): Int =
        if (end <= start) 0 else (start until end).sumOf { words[it].length } + (end - start - 1)

    private class CutCandidates(
        var bestNatural: Pair<Double, Int>? = null,
        var bestPlain: Pair<Double, Int>? = null
    )

    // `_balanced_cut` (core_utils.py:437-473): the cut nearest to `target`, preferring a connector word.
    private fun balancedCut(words: List<String>, start: Int, target: Double, maxChars: Int, minLeft: Int): Int {
        val candidates = CutCandidates()
        var endCap = start + 1
        for (j in start + 1 until words.size) {
            val left = spanLen(words, start, j)
            if (left > maxChars) break
            endCap = j
            evaluateCutCandidate(words, j, left, target, minLeft, candidates)
        }
        return candidates.bestNatural?.second
            ?: candidates.bestPlain?.second
            ?: trimConnectorPairEnd(words, start, endCap)
    }

    private fun evaluateCutCandidate(
        words: List<String>,
        j: Int,
        left: Int,
        target: Double,
        minLeft: Int,
        candidates: CutCandidates
    ) {
        val key = connectorKey(words[j])
        val prev = connectorKey(words[j - 1])
        val next = if (j + 1 < words.size) connectorKey(words[j + 1]) else ""
        if ((prev to key) in connectorPairs) return
        val distance = kotlin.math.abs(left - target)
        val natural = (key in connectorWords || (key to next) in connectorPairs) && prev !in connectorWords
        if (natural && left >= minLeft && isCloser(distance, candidates.bestNatural)) {
            candidates.bestNatural = distance to j
        }
        val splitsNumber = isNumberWord(words[j - 1]) && isNumberWord(words[j])
        if (!splitsNumber && isCloser(distance, candidates.bestPlain)) {
            candidates.bestPlain = distance to j
        }
    }

    private fun isCloser(distance: Double, current: Pair<Double, Int>?): Boolean =
        current == null || distance < current.first

    private fun trimConnectorPairEnd(words: List<String>, start: Int, endCap: Int): Int {
        var end = endCap
        while (end > start + 1 && (connectorKey(words[end - 1]) to connectorKey(words[end])) in connectorPairs) {
            end--
        }
        return end
    }

    // `_split_long_part` (core_utils.py:476-519): cuts a long part by words into even pieces.
    private fun splitLongPart(part: String, maxChars: Int): List<String> {
        val words = tokenizeKeepEn(part)
        val minLeft = maxChars / 3
        val pieces = mutableListOf<String>()
        var start = 0
        while (start < words.size) {
            val rest = spanLen(words, start, words.size)
            if (rest <= maxChars) {
                pieces.add(words.subList(start, words.size).joinToString(" "))
                break
            }
            var full = start + 1
            while (full < words.size && spanLen(words, start, full + 1) <= maxChars) full++
            if (fits(spanLen(words, start, full), spanLen(words, full, words.size), maxChars)) {
                pieces.add(words.subList(start, words.size).joinToString(" "))
                break
            }
            val pieceCount = (rest + maxChars - 1) / maxChars
            val end = balancedCut(words, start, rest.toDouble() / pieceCount, maxChars, minLeft)
            pieces.add(words.subList(start, end).joinToString(" "))
            start = end
        }
        return pieces
    }

    /** `pack_sentences_into_chunks` (core_utils.py:522-566): greedy packing of sentences into chunks of [maxChars]. */
    fun packSentencesIntoChunks(sentences: List<String>, maxChars: Int): List<String> {
        val chunks = mutableListOf<String>()
        var buffer = ""
        for (raw in sentences) {
            val sentence = strip(raw)
            if (sentence.isEmpty()) continue
            if (sentence.length > maxChars) {
                if (buffer.isNotEmpty()) {
                    chunks.add(buffer)
                    buffer = ""
                }
                for (rawPart in splitMinor(sentence)) {
                    val part = strip(rawPart)
                    if (part.isEmpty()) continue
                    if (fits(buffer.length, part.length, maxChars)) {
                        buffer = if (buffer.isNotEmpty()) "$buffer $part" else part
                    } else {
                        if (buffer.isNotEmpty()) chunks.add(buffer)
                        buffer = part
                        if (buffer.length > maxChars) {
                            val pieces = splitLongPart(buffer, maxChars)
                            chunks.addAll(pieces.dropLast(1))
                            buffer = pieces.lastOrNull().orEmpty()
                        }
                    }
                }
            } else if (buffer.isNotEmpty() && !fits(buffer.length, sentence.length, maxChars)) {
                chunks.add(buffer)
                buffer = sentence
            } else {
                buffer = if (buffer.isNotEmpty()) "$buffer $sentence" else sentence
            }
        }
        if (buffer.isNotEmpty()) chunks.add(buffer)
        return chunks.map { strip(it) }.filter { it.isNotEmpty() }
    }

    /** `_classify_gap` (core_utils.py:569-575): the boundary after [chunk] is a sentence end or a minor pause. */
    fun classifyGap(chunk: String): String {
        val c = chunk.trimEnd { isSpace(it) }
        return if (c.isNotEmpty() && c.last() in ".!?") GAP_SENTENCE else GAP_MINOR
    }

    // `_effective_len` (phonemize_text.py:301-303): readable length, without emotion tokens.
    private fun effectiveLength(chunk: String): Int = strip(emotionToken.replace(chunk, "")).length

    /**
     * `_merge_short_chunks` (phonemize_text.py:306-340): merges a chunk shorter than [minChars] into a neighbour,
     * preferring a boundary that is not a paragraph break, then the longer neighbour, then the right one.
     */
    fun mergeShortChunks(chunks: MutableList<String>, gaps: MutableList<String>, minChars: Int) {
        while (chunks.size > 1) {
            val short = chunks.indices.filter { effectiveLength(chunks[it]) < minChars }
            if (short.isEmpty()) break
            val i = short.minByOrNull { effectiveLength(chunks[it]) }!!
            // Each side is ranked by (not a paragraph break, longer neighbour); a tie keeps the right side.
            val right = if (i < chunks.size - 1) Pair(gaps[i] != GAP_PARA, -chunks[i + 1].length) else null
            val left = if (i > 0) Pair(gaps[i - 1] != GAP_PARA, -chunks[i - 1].length) else null
            val takeRight = when {
                right == null -> false
                left == null -> true
                right.first != left.first -> right.first
                else -> right.second >= left.second
            }
            if (takeRight) {
                chunks[i] = chunks[i] + " " + chunks.removeAt(i + 1)
                gaps.removeAt(i)
            } else {
                chunks[i - 1] = chunks[i - 1] + " " + chunks.removeAt(i)
                gaps.removeAt(i - 1)
            }
        }
    }

    /** `_emotion_tag_token` (phonemize_text.py:44-55): `[cười]` and its aliases to `<|emotion_k|>`, else null. */
    fun emotionTagToken(tag: String): String? {
        val t = strip(tag)
        if (t.startsWith("<|")) return t
        val inner = strip(t.substring(1, t.length - 1)).lowercase()
        val k = when (inner) {
            "chuckle", "cười", "cuoi" -> 1
            "sigh", "thở dài", "tho dai" -> 2
            "clear throat", "hắng giọng", "hang giong" -> 3
            else -> return null
        }
        return "$EMOTION_OPEN$k|>"
    }

    /**
     * `_EMOTION_SPLIT_RE.split` (phonemize_text.py:36): alternating text and cue pieces, text first; the odd
     * entries are a `[bracketed tag]` or an `<|emotion_k|>` token.
     */
    fun splitEmotionParts(text: String): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val end = cueEnd(text, i)
            if (end > i) {
                parts.add(text.substring(start, i))
                parts.add(text.substring(i, end))
                start = end
                i = end
            } else {
                i++
            }
        }
        parts.add(text.substring(start))
        return parts
    }

    // The end of the cue that starts at [i], or [i] when none does: `\[[^\]]+\]` or `<\|emotion_\d+\|>`.
    private fun cueEnd(text: String, i: Int): Int {
        if (text[i] == '[') {
            val close = text.indexOf(']', i + 1)
            return if (close > i + 1) close + 1 else i
        }
        if (text.startsWith(EMOTION_OPEN, i)) {
            var j = i + EMOTION_OPEN.length
            val digits = j
            while (j < text.length && text[j] in '0'..'9') j++
            if (j > digits && text.startsWith("|>", j)) return j + 2
        }
        return i
    }

    private fun hasCue(text: String): Boolean = '[' in text || EMOTION_OPEN in text

    // `_normalize_sentence_keep_cues` (phonemize_text.py:213-225): normalises a sentence, keeping cues as tokens.
    private fun normalizeKeepingCues(sentence: String, g2p: G2pEngine): String {
        if (!hasCue(sentence)) return g2p.mustNormalize(sentence)
        val parts = mutableListOf<String>()
        splitEmotionParts(sentence).forEachIndexed { index, part ->
            if (index % 2 == 1) {
                parts.add(emotionTagToken(part) ?: part)
            } else if (strip(part).isNotEmpty()) {
                parts.add(g2p.mustNormalize(part))
            }
        }
        return parts.filter { it.isNotEmpty() }.joinToString(" ")
    }

    // `_normalized_sentences_by_para` (phonemize_text.py:227-260): split sentences first, then normalise each.
    private fun normalizedSentencesByParagraph(text: String, keepCues: Boolean, g2p: G2pEngine): List<List<String>> {
        val result = mutableListOf<List<String>>()
        for (paragraph in text.split('\r', '\n')) {
            if (strip(paragraph).isEmpty()) continue
            val sentences = splitIntoSentences(paragraph)
            if (sentences.isEmpty()) continue
            result.add(sentences.map { if (keepCues) normalizeKeepingCues(it, g2p) else g2p.mustNormalize(it) })
        }
        return result
    }

    /** Chunks of text and the boundary after each (one fewer than chunks), as `normalize_to_chunks_v3_with_gaps`. */
    class Chunks(val chunks: List<String>, val gaps: List<String>)

    /**
     * `normalize_to_chunks_v3_with_gaps` (phonemize_text.py:354-392): normalised text chunks of at most [maxChars]
     * (up to the tail slack), each with its final punctuation fixed, merged when shorter than [minChunkChars].
     */
    fun normalizeToChunks(
        text: String,
        g2p: G2pEngine,
        maxChars: Int = MAX_CHARS,
        minChunkChars: Int = MIN_CHUNK_CHARS
    ): Chunks {
        if (text.isEmpty()) return Chunks(emptyList(), emptyList())
        val chunks = mutableListOf<String>()
        val gaps = mutableListOf<String>()
        for (sentences in normalizedSentencesByParagraph(text, hasCue(text), g2p)) {
            val paragraphChunks = packSentencesIntoChunks(sentences, maxChars)
            if (paragraphChunks.isEmpty()) continue
            if (chunks.isNotEmpty()) gaps.add(GAP_PARA)
            paragraphChunks.forEachIndexed { index, chunk ->
                if (index > 0) gaps.add(GAP_SENTENCE)
                chunks.add(chunk)
            }
        }
        for (index in chunks.indices) chunks[index] = g2p.mustPuncNorm(chunks[index])
        // Sentence and minor gaps are classified again on the punctuation-fixed chunks; paragraph gaps stay.
        for (index in gaps.indices) if (gaps[index] != GAP_PARA) gaps[index] = classifyGap(chunks[index])
        mergeShortChunks(chunks, gaps, minChunkChars)
        return Chunks(chunks, gaps)
    }

    /** Whether [text] has an inline cue that switches on the cue path. */
    fun containsCue(text: String): Boolean = hasCue(text)
}
