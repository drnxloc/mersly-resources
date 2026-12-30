package com.mersly.tts.vieneu

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * GPT-2 ByteLevel BPE tokenizer matching HuggingFace `tokenizers` (`ByteLevel` + `BPE` without adding BOS/EOS),
 * used by VieNeu-TTS v3 Turbo (`tokenizer.json`, 419 vocab, 119 merges, `<|unk|>`).
 */
class ByteLevelBpeTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val merges: Map<Long, Merge>,
    private val special: Map<String, Int>,
    private val unkId: Int
) {
    private class Merge(val rank: Int, val id: Int)

    /** Encodes [text] into token IDs (`add_special_tokens = false`). Special tokens like `<|emotion_0|>` are preserved. */
    fun encode(text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        for (segment in splitSpecial(text)) {
            val specialId = special[segment]
            if (specialId != null) {
                out.add(specialId)
            } else {
                for (piece in splitPieces(segment)) {
                    out.addAll(encodePiece(piece))
                }
            }
        }
        return out
    }

    private fun splitSpecial(text: String): List<String> {
        if (special.isEmpty()) return listOf(text)
        val out = mutableListOf<String>()
        var start = 0
        var i = text.indexOf('<')
        while (i >= 0) {
            val matched = special.keys.filter { text.startsWith(it, i) }.maxByOrNull { it.length }
            if (matched != null) {
                if (i > start) out.add(text.substring(start, i))
                out.add(matched)
                start = i + matched.length
            }
            i = text.indexOf('<', if (matched != null) start else i + 1)
        }
        if (start < text.length) out.add(text.substring(start))
        return out
    }

    /** Approximates the GPT-2/Qwen regex split in KMP without lookahead: letters/marks, digits, whitespace, punctuation. */
    private fun splitPieces(text: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c.isWhitespace() -> {
                    val start = i
                    while (i < n && text[i].isWhitespace()) i++
                    out.add(text.substring(start, i))
                }
                c.isDigit() -> {
                    out.add(text.substring(i, i + 1))
                    i++
                }
                isWordChar(c) -> {
                    val start = i
                    while (i < n && isWordChar(text[i])) i++
                    out.add(text.substring(start, i))
                }
                else -> {
                    val start = i
                    while (i < n && !text[i].isWhitespace() && !text[i].isDigit() && !isWordChar(text[i])) i++
                    out.add(text.substring(start, i))
                }
            }
        }
        return out
    }

    private fun encodePiece(piece: String): List<Int> {
        val utf8 = piece.encodeToByteArray()
        if (utf8.isEmpty()) return emptyList()
        val ids = MutableList(utf8.size) { idx ->
            val ch = BYTE_TO_CHAR[utf8[idx].toInt() and 0xFF].toString()
            vocab[ch] ?: unkId
        }
        while (ids.size >= 2) {
            var bestAt = -1
            var bestMerge: Merge? = null
            for (i in 0 until ids.lastIndex) {
                val m = merges[pair(ids[i], ids[i + 1])] ?: continue
                if (bestMerge == null || m.rank < bestMerge.rank) {
                    bestAt = i
                    bestMerge = m
                }
            }
            val chosen = bestMerge ?: break
            ids[bestAt] = chosen.id
            ids.removeAt(bestAt + 1)
        }
        return ids
    }

    private fun isWordChar(c: Char): Boolean = c.isLetter() || c.category in MARK_CATEGORIES

    companion object {
        private val MARK_CATEGORIES = setOf(
            CharCategory.NON_SPACING_MARK,
            CharCategory.COMBINING_SPACING_MARK,
            CharCategory.MODIFIER_LETTER
        )

        /** Standard GPT-2 bytes_to_unicode() table mapping every byte 0..255 to a printable Unicode code point. */
        private val BYTE_TO_CHAR: CharArray = run {
            val bs = mutableListOf<Int>()
            for (b in '!'.code..'~'.code) bs += b
            for (b in '¡'.code..'¬'.code) bs += b
            for (b in '®'.code..'ÿ'.code) bs += b
            val cs = bs.toMutableList()
            var n = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs += b
                    cs += 256 + n
                    n++
                }
            }
            CharArray(256).also { arr ->
                for (i in bs.indices) arr[bs[i]] = cs[i].toChar()
            }
        }

        private fun pair(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

        fun parse(json: String, fallbackUnkId: Int = 0): ByteLevelBpeTokenizer {
            val root = Json.parseToJsonElement(json).jsonObject
            val model = root.getValue("model").jsonObject
            require(model.getValue("type").jsonPrimitive.content == "BPE") { "not a BPE tokenizer" }
            val vocab = model.getValue("vocab").jsonObject.mapValues { it.value.jsonPrimitive.int }
            val unkToken = model["unk_token"]?.jsonPrimitive?.content
            val unkId = unkToken?.let { vocab[it] } ?: vocab["<|unk|>"] ?: vocab["<unk>"] ?: fallbackUnkId
            val special = root["added_tokens"]?.jsonArray.orEmpty()
                .map { it.jsonObject }
                .associate { it.getValue("content").jsonPrimitive.content to it.getValue("id").jsonPrimitive.int }
            val merges = mutableMapOf<Long, Merge>()
            model["merges"]?.jsonArray.orEmpty().forEachIndexed { rank, entry ->
                val (left, right) = mergePair(entry)
                val a = vocab[left]
                val b = vocab[right]
                val merged = vocab[left + right]
                if (a != null && b != null && merged != null) {
                    merges.getOrPut(pair(a, b)) { Merge(rank, merged) }
                }
            }
            return ByteLevelBpeTokenizer(vocab, merges, special, unkId)
        }

        private fun mergePair(entry: JsonElement): Pair<String, String> =
            if (entry is JsonArray) {
                entry[0].jsonPrimitive.content to entry[1].jsonPrimitive.content
            } else {
                entry.jsonPrimitive.content.substringBefore(' ') to entry.jsonPrimitive.content.substringAfter(' ')
            }
    }
}
