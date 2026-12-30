package com.mersly.tts.zerotts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The BPE text encoder of ZeroTTS (`tokenizer.json`, 8192 vocabulary, 7925 merges, no dropout). The pipeline is the
 * one the file describes and `tokenizer.py` of zeroweight-ai/ZeroTTS (commit 319c3e07, lines 48-109) runs: NFC and
 * whitespace collapse, then pre-tokenisation (every whitespace run, every punctuation character, and every digit is
 * its own piece), then byte-pair merging inside each piece. The output is `[bos] + body[:512] + [eot]`. Characters
 * outside the Basic Multilingual Plane are never punctuation or digits here, which is correct for text in
 * Vietnamese and English.
 */
class BpeTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val merges: Map<Long, Merge>,
    private val special: Map<String, Int>,
    private val nfc: (String) -> String
) {
    private class Merge(val rank: Int, val id: Int)

    private val unk = vocab.getValue(UNK_TOKEN)
    private val whitespaceRun = Regex("[${ViNormalizer.SPACE}]+")

    /** `[bos] + ids + [eot]`, the body cut to [maxLength]. */
    fun ids(text: String, maxLength: Int = MAX_LENGTH): List<Int> =
        listOf(BOS) + body(text).take(maxLength) + EOT

    fun body(text: String): List<Int> {
        val normalized = whitespaceRun.replace(nfc(text), " ")
        val ids = mutableListOf<Int>()
        for (segment in splitSpecial(normalized)) {
            val token = special[segment]
            if (token != null) ids.add(token) else pieces(segment).forEach { ids.addAll(encodePiece(it)) }
        }
        return ids
    }

    // Added tokens (`<bos>`, `<pad>`, ...) written in the text stand for their own ids.
    private fun splitSpecial(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        var i = text.indexOf('<')
        while (i >= 0) {
            val name = special.keys.filter { text.startsWith(it, i) }.maxByOrNull { it.length }
            if (name != null) {
                if (i > start) out.add(text.substring(start, i))
                out.add(name)
                start = i + name.length
            }
            i = text.indexOf('<', if (name != null) start else i + 1)
        }
        if (start < text.length) out.add(text.substring(start))
        return out
    }

    private fun pieces(text: String): List<String> {
        val out = mutableListOf<String>()
        val run = StringBuilder()
        for (c in text) {
            if (c == ' ' || isPunctuation(c) || isNumeric(c)) {
                if (run.isNotEmpty()) out.add(run.toString()).also { run.clear() }
                out.add(c.toString())
            } else {
                run.append(c)
            }
        }
        if (run.isNotEmpty()) out.add(run.toString())
        return out
    }

    private fun encodePiece(piece: String): List<Int> {
        val ids = symbols(piece).map { vocab[it] ?: unk }.toMutableList()
        while (true) {
            var bestRank = Int.MAX_VALUE
            var bestAt = -1
            for (i in 0 until ids.size - 1) {
                val merge = merges[pair(ids[i], ids[i + 1])] ?: continue
                if (merge.rank < bestRank) {
                    bestRank = merge.rank
                    bestAt = i
                }
            }
            if (bestAt < 0) return ids
            ids[bestAt] = merges.getValue(pair(ids[bestAt], ids[bestAt + 1])).id
            ids.removeAt(bestAt + 1)
        }
    }

    // One symbol per Unicode scalar: a surrogate pair stays together.
    private fun symbols(piece: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < piece.length) {
            val width = if (piece[i].isHighSurrogate() && i + 1 < piece.length) 2 else 1
            out.add(piece.substring(i, i + width))
            i += width
        }
        return out
    }

    private fun isNumeric(c: Char): Boolean = c.category.let {
        it == CharCategory.DECIMAL_DIGIT_NUMBER || it == CharCategory.LETTER_NUMBER || it == CharCategory.OTHER_NUMBER
    }

    private fun isPunctuation(c: Char): Boolean = isAsciiPunctuation(c.code) || c.category in PUNCTUATION

    companion object {
        private const val UNK_TOKEN = "<unk>"
        private const val BOS = 1
        private const val EOT = 2
        private const val MAX_LENGTH = 512
        private val PUNCTUATION = setOf(
            CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION,
            CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION,
            CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION
        )

        private fun isAsciiPunctuation(code: Int): Boolean =
            code in 33..47 || code in 58..64 || code in 91..96 || code in 123..126

        private fun pair(a: Int, b: Int): Long = (a.toLong() shl 32) or b.toLong()

        /** Reads `tokenizer.json`; the reserved ids 0-7 must be where the exported graphs expect them. */
        fun parse(json: String, nfc: (String) -> String): BpeTokenizer {
            val root = Json.parseToJsonElement(json).jsonObject
            val model = root.getValue("model").jsonObject
            require(model.getValue("type").jsonPrimitive.content == "BPE") { "not a BPE tokenizer" }
            val vocab = model.getValue("vocab").jsonObject.mapValues { it.value.jsonPrimitive.int }
            val special = root.getValue("added_tokens").jsonArray
                .map { it.jsonObject }
                .associate { it.getValue("content").jsonPrimitive.content to it.getValue("id").jsonPrimitive.int }
            require(special["<bos>"] == BOS && special["<eot>"] == EOT) { "unexpected special token ids" }
            val merges = mutableMapOf<Long, Merge>()
            model.getValue("merges").jsonArray.forEachIndexed { rank, entry ->
                val (left, right) = mergePair(entry)
                val a = vocab[left]
                val b = vocab[right]
                val merged = vocab[left + right]
                if (a != null && b != null && merged != null) merges.getOrPut(pair(a, b)) { Merge(rank, merged) }
            }
            return BpeTokenizer(vocab, merges, special, nfc)
        }

        // A merge is `["t", "h"]` in current files and `"t h"` in older ones.
        private fun mergePair(entry: JsonElement): Pair<String, String> =
            if (entry is JsonArray) {
                entry[0].jsonPrimitive.content to entry[1].jsonPrimitive.content
            } else {
                entry.jsonPrimitive.content.substringBefore(' ') to entry.jsonPrimitive.content.substringAfter(' ')
            }
    }
}
