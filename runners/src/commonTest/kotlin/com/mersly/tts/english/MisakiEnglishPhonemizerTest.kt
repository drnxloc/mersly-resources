package com.mersly.tts.english

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MisakiEnglishPhonemizerTest {
    private val lexicon = """
        {
          "hello": "həlˈO",
          "world": "wˈɜɹld",
          "read": {"ADJ": "ɹˈɛd", "DEFAULT": "ɹˈid"},
          "cat": "kˈæt",
          "walk": "wˈɔk",
          "church": "ʧˈɜɹʧ"
        }
    """.trimIndent()

    @Test
    fun `looks up plain and POS-map entries and preserves punctuation for Kokoro`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        assertEquals("həlˈO, wˈɜɹld!", phon.toKokoroPhonemes("Hello, world!"))
        assertEquals("ɹˈid", phon.toKokoroPhonemes("read"))
    }

    @Test
    fun `handles regular inflections and expands Misaki shorthands for Piper`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        assertEquals("kˈæts wˈɔkt", phon.toKokoroPhonemes("cats walked"))
        assertEquals("həlˈoʊ tʃˈɜɹtʃ", phon.toEspeakIpa("hello church"))
        assertTrue(phon.toKokoroPhonemes("blorptown").isNotEmpty())
    }
}
