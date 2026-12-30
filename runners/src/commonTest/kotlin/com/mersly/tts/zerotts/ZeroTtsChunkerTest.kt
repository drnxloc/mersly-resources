package com.mersly.tts.zerotts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ZeroTtsChunkerTest {
    @Test
    fun `punctuation is normalised like the reference`() {
        ZeroTtsGolden.punctuation.forEachIndexed { index, (input, expected) ->
            assertEquals(expected, ZeroTtsChunker.normalizePunctuation(input), "case $index")
        }
    }

    @Test
    fun `text is chunked like the reference`() {
        ZeroTtsGolden.chunks.forEachIndexed { index, (input, expected) ->
            val chunks = ZeroTtsChunker.chunk(ZeroTtsChunker.normalizePunctuation(input))
            assertEquals(expected, chunks, "case $index")
        }
    }

    @Test
    fun `no chunk passes the 225 character budget`() {
        val text = "Siêu" + "dài".repeat(200) + " " + "từ ".repeat(300)
        assertTrue(ZeroTtsChunker.chunk(text).all { it.length <= 225 })
    }

    @Test
    fun `a segment is cleaned like the reference`() {
        ZeroTtsGolden.cleaned.forEachIndexed { index, (input, expected) ->
            assertEquals(expected, ZeroTtsChunker.cleanSegment(input), "case $index: $input")
        }
    }
}
