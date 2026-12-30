package com.mersly.tts.supertonic

import com.mersly.tts.defaultTextNormalizer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupertonicTextProcessorTest {
    private val nfkd: (String) -> String = defaultTextNormalizer()::nfkd

    @Test
    fun `normalizes text with nfkd strips emojis cleans punctuation and wraps language tag`() {
        val out = SupertonicTextProcessor.normalizeText("Xin chào 😀 ,   bạn khỏe không", "vi", nfkd)
        assertTrue(out.startsWith("<vi>"))
        assertTrue(out.endsWith("</vi>"))
        assertFalse(out.contains("😀"))
        assertFalse(out.contains(" ,"))
        assertTrue(out.endsWith(".</vi>"))
        assertEquals(nfkd("Xin chào, bạn khỏe không."), out.removePrefix("<vi>").removeSuffix("</vi>"))
    }

    @Test
    fun `replaces smart quotes dashes and expression tokens`() {
        val out = SupertonicTextProcessor.normalizeText("hello@example.com — “ok”!", "en", nfkd)
        assertEquals("<en>hello at example.com - \"ok\"!</en>", out)
    }

    @Test
    fun `resolves bcp47 tags and falls back for unknown languages`() {
        assertEquals("vi", SupertonicTextProcessor.resolveLang("vi-VN", "na"))
        assertEquals("es", SupertonicTextProcessor.resolveLang("es-la", "na"))
        assertEquals("pt", SupertonicTextProcessor.resolveLang("pt-br", "na"))
        assertEquals("na", SupertonicTextProcessor.resolveLang("xx-ZZ", "na"))
        assertEquals("vi", SupertonicTextProcessor.resolveLang(null, "vi"))
    }

    @Test
    fun `encodes characters through indexer and skips unknown entries`() {
        val indexer = IntArray(256) { -1 }
        indexer['<'.code] = 1
        indexer['>'.code] = 2
        indexer['/'.code] = 3
        indexer['v'.code] = 4
        indexer['i'.code] = 5
        indexer['a'.code] = 10
        indexer['.'.code] = 11
        val (ids, mask) = SupertonicTextProcessor.encode("a♥", "vi", indexer, nfkd)
        assertContentEquals(longArrayOf(1, 4, 5, 2, 10, 11, 1, 3, 4, 5, 2), ids)
        assertEquals(ids.size, mask.size)
        assertTrue(mask.all { it == 1.0f })
    }

    @Test
    fun `chunks long sentences without exceeding max length`() {
        val long = List(20) { "word$it" }.joinToString(" ")
        val chunks = SupertonicTextProcessor.chunkText(long, maxLen = 30)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 30 })
    }
}
