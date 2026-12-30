package com.mersly.tts.vieneu

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VieneuChunkerTest {
    private val g2p = FakeG2p()

    @Test
    fun `sentences are split like the reference`() {
        VieneuGolden.sentences.forEachIndexed { index, (input, expected) ->
            assertEquals(expected, VieneuChunker.splitIntoSentences(input), "case $index: $input")
        }
    }

    @Test
    fun `a question inside a quote does not end the sentence`() {
        val text = "Có phải anh nói: \"Rồi sao nữa? Mình phải làm đến bao giờ?\", đúng không anh?"
        assertEquals(listOf(text), VieneuChunker.splitIntoSentences(text))
    }

    @Test
    fun `sentences are packed like the reference`() {
        VieneuGolden.packs.forEachIndexed { index, case ->
            assertEquals(case.chunks, VieneuChunker.packSentencesIntoChunks(case.sentences, case.maxChars), "case $index")
        }
    }

    @Test
    fun `packing never passes the limit except by the tail slack`() {
        val sentences = List(30) { "Đây là câu số $it với vài từ, và một mệnh đề nữa để dài ra hơn." }
        val chunks = VieneuChunker.packSentencesIntoChunks(sentences, 140)
        assertTrue(chunks.all { it.length <= 140 + 15 }, chunks.map { it.length }.toString())
    }

    @Test
    fun `text is chunked with gaps like the reference`() {
        VieneuGolden.chunks.forEachIndexed { index, case ->
            val result = VieneuChunker.normalizeToChunks(case.text, g2p, case.maxChars)
            assertEquals(case.chunks, result.chunks, "chunks of case $index (${case.maxChars}): ${case.text}")
            assertEquals(case.gaps, result.gaps, "gaps of case $index (${case.maxChars}): ${case.text}")
        }
    }

    @Test
    fun `a newline makes a para gap and a sentence end a sentence gap`() {
        val long = "Câu một rất dài để nó đứng riêng thành một chunk đầy đủ và không bị gộp."
        val result = VieneuChunker.normalizeToChunks("$long\n$long", g2p)
        assertEquals(2, result.chunks.size)
        assertEquals(listOf(VieneuChunker.GAP_PARA), result.gaps)
    }

    @Test
    fun `gaps are classified on the last punctuation`() {
        assertEquals(VieneuChunker.GAP_SENTENCE, VieneuChunker.classifyGap("xin chào."))
        assertEquals(VieneuChunker.GAP_SENTENCE, VieneuChunker.classifyGap("xin chào?  "))
        assertEquals(VieneuChunker.GAP_MINOR, VieneuChunker.classifyGap("xin chào,"))
        assertEquals(VieneuChunker.GAP_MINOR, VieneuChunker.classifyGap("xin chào"))
        assertEquals(VieneuChunker.GAP_MINOR, VieneuChunker.classifyGap(""))
    }

    @Test
    fun `a short chunk merges into the shorter neighbour and keeps the other gaps`() {
        val chunks = mutableListOf("a" + "b".repeat(30), "ngắn", "c" + "d".repeat(40))
        val gaps = mutableListOf(VieneuChunker.GAP_SENTENCE, VieneuChunker.GAP_SENTENCE)
        VieneuChunker.mergeShortChunks(chunks, gaps, 20)
        assertEquals(listOf("a" + "b".repeat(30) + " ngắn", "c" + "d".repeat(40)), chunks)
        assertEquals(listOf(VieneuChunker.GAP_SENTENCE), gaps)
    }

    @Test
    fun `a short chunk across a paragraph break prefers the other side`() {
        val chunks = mutableListOf("a" + "b".repeat(30), "ngắn", "c" + "d".repeat(40))
        val gaps = mutableListOf(VieneuChunker.GAP_SENTENCE, VieneuChunker.GAP_PARA)
        VieneuChunker.mergeShortChunks(chunks, gaps, 20)
        assertEquals(listOf("a" + "b".repeat(30) + " ngắn", "c" + "d".repeat(40)), chunks)
        assertEquals(listOf(VieneuChunker.GAP_PARA), gaps)
    }

    @Test
    fun `a lone short chunk stays`() {
        val chunks = mutableListOf("ngắn")
        VieneuChunker.mergeShortChunks(chunks, mutableListOf(), 20)
        assertEquals(listOf("ngắn"), chunks)
    }

    @Test
    fun `cue tags map to emotion tokens`() {
        assertEquals("<|emotion_1|>", VieneuChunker.emotionTagToken("[cười]"))
        assertEquals("<|emotion_1|>", VieneuChunker.emotionTagToken("[ Chuckle ]"))
        assertEquals("<|emotion_2|>", VieneuChunker.emotionTagToken("[thở dài]"))
        assertEquals("<|emotion_3|>", VieneuChunker.emotionTagToken("[hang giong]"))
        assertEquals("<|emotion_2|>", VieneuChunker.emotionTagToken("<|emotion_2|>"))
        assertNull(VieneuChunker.emotionTagToken("[Hệ thống]"))
    }

    @Test
    fun `an unknown bracket is spoken as text and a cue becomes a token`() {
        val result = VieneuChunker.normalizeToChunks("Anh cười [cười] rồi nói tiếp. Máy báo [Hệ thống] đã sẵn sàng!", g2p)
        assertEquals(1, result.chunks.size)
        assertTrue("<|emotion_1|>" in result.chunks[0], result.chunks[0])
        // An unknown bracket is not a cue: it stays in the text and the library speaks it.
        assertTrue("[Hệ thống]" in result.chunks[0], result.chunks[0])
    }

    @Test
    fun `splitting on cues alternates text and cue`() {
        assertEquals(listOf("a ", "[cười]", " b ", "<|emotion_2|>", ""), VieneuChunker.splitEmotionParts("a [cười] b <|emotion_2|>"))
        assertEquals(listOf("[] x [y"), VieneuChunker.splitEmotionParts("[] x [y"))
        assertEquals(listOf("", "[a]", "", "[b]", ""), VieneuChunker.splitEmotionParts("[a][b]"))
    }

    @Test
    fun `a library error stops the chunker with its message`() {
        val failing = object : G2pEngine {
            override fun normalize(text: String, puncNorm: Boolean): String? = null
            override fun phonemize(text: String, puncNorm: Boolean): String? = null
            override fun puncNorm(text: String): String? = null
            override fun lastError(): String = "dictionary corrupt"
            override fun close() = Unit
        }
        val error = runCatching { VieneuChunker.normalizeToChunks("Xin chào.", failing) }.exceptionOrNull()
        assertTrue(error?.message?.contains("dictionary corrupt") == true, error?.message)
    }
}
