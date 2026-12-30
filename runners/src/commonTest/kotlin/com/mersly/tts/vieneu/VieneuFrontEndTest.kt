package com.mersly.tts.vieneu

import com.mersly.tts.fixtures.VieneuVocabFixture
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VieneuFrontEndTest {
    private val frontEnd = VieneuFrontEnd(VieneuVocabFixture, FakeG2p())

    @Test
    fun `phonemes keep cues as emotion tokens like the reference`() {
        VieneuGolden.phonemes.forEachIndexed { index, (input, expected) ->
            assertEquals(expected, frontEnd.phonemize(input), "case $index: $input")
        }
    }

    @Test
    fun `phones are encoded like the reference`() {
        VieneuGolden.encoded.forEachIndexed { index, (input, expected) ->
            assertContentEquals(expected.toLongArray(), frontEnd.encodePhones(input), "case $index: $input")
        }
    }

    @Test
    fun `encoding wraps bos and eos and drops characters outside the vocabulary`() {
        val ids = frontEnd.encodePhones("日")
        assertContentEquals(longArrayOf(1, 2), ids)
    }

    @Test
    fun `an emotion token is one id`() {
        val ids = frontEnd.encodePhones("<|emotion_2|>")
        assertEquals(3, ids.size)
        assertEquals(VieneuVocabFixture.vocab.getValue("②").toLong(), ids[1])
    }

    @Test
    fun `text becomes chunk ids and gaps like the reference`() {
        VieneuGolden.ids.forEachIndexed { index, case ->
            val chunks = frontEnd.ids(case.text)
            assertEquals(case.ids.size, chunks.size, "chunk count of case $index: ${case.text}")
            case.ids.forEachIndexed { i, expected ->
                assertContentEquals(expected.toLongArray(), chunks[i].ids, "ids of chunk $i of case $index")
            }
            assertEquals(case.gaps, chunks.map { it.gapAfter }, "gaps of case $index")
        }
    }

    @Test
    fun `the last chunk has no gap`() {
        assertNull(frontEnd.ids("Xin chào các bạn. Hôm nay trời đẹp!").last().gapAfter)
    }

    @Test
    fun `the vocabulary is read from config json`() {
        val vocab = VieneuVocab.parse(
            """{"dim": 4, "vocab": {"<pad>": 0, "a": 3}, "bos_id": 1, "eos_id": 2, "emotion_tags": {"<|emotion_1|>": "a"}}"""
        )
        assertEquals(1, vocab.bos)
        assertEquals(2, vocab.eos)
        assertEquals(mapOf("<|emotion_1|>" to "a"), vocab.emotionTags)
        assertContentEquals(longArrayOf(1, 3, 3, 2), VieneuFrontEnd(vocab, FakeG2p()).encodePhones("a<|emotion_1|>"))
    }
}
