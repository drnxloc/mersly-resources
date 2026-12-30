package com.mersly.tts.vifasttts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViSyllableFrontendTest {
    private val frontend = ViSyllableFrontend()

    @Test
    fun `parses quoc with onset Q and nucleus UO`() {
        val parsed = assertNotNull(frontend.safeParseSyllable("quốc"))
        assertEquals("Q", parsed.onset)
        assertEquals("NONE", parsed.medial)
        assertEquals("UÔ", parsed.nucleus)
        assertEquals("C", parsed.coda)
        assertEquals("SAC", parsed.tone)
    }

    @Test
    fun `parses gi words with onset GI`() {
        val gi = assertNotNull(frontend.safeParseSyllable("gì"))
        assertEquals("GI", gi.onset)
        assertEquals("I", gi.nucleus)
        assertEquals("HUYEN", gi.tone)

        val gieng = assertNotNull(frontend.safeParseSyllable("giếng"))
        assertEquals("GI", gieng.onset)
        assertEquals("IÊ", gieng.nucleus)
        assertEquals("NG", gieng.coda)
        assertEquals("SAC", gieng.tone)
    }

    @Test
    fun `distinguishes ay short A from ai long A`() {
        val may = assertNotNull(frontend.safeParseSyllable("may"))
        assertEquals("Ă", may.nucleus)
        assertEquals("J", may.coda)

        val mai = assertNotNull(frontend.safeParseSyllable("mai"))
        assertEquals("A", mai.nucleus)
        assertEquals("J", mai.coda)
    }

    @Test
    fun `parses xoong with OO nucleus and rejects invalid stop coda tones`() {
        val xoong = assertNotNull(frontend.safeParseSyllable("xoong"))
        assertEquals("OO", xoong.nucleus)
        assertEquals("NG", xoong.coda)

        assertNull(frontend.safeParseSyllable("bàp"))
    }

    @Test
    fun `encodes sentence boundaries punctuation numbers and oov fallback safely`() {
        val rows = frontend.encode("Xin chào, 2025! xyz123.")
        assertTrue(rows.size >= 4)
        assertTrue(rows.all { it.size == 7 })
        // Comma sets phrase boundary (2) and comma punct (1) on preceding syllable "chào".
        assertEquals(2, rows[1][5])
        assertEquals(1, rows[1][6])
        // Last token gets sentence boundary (3) and period punct (2).
        assertEquals(3, rows.last()[5])
        assertEquals(2, rows.last()[6])
    }
}
