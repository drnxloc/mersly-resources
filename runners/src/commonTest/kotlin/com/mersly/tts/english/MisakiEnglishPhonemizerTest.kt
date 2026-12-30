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
          "wind": {"NN": "wˈɪnd", "VB": "wˈInd", "DEFAULT": "wˈɪnd"},
          "cat": "kˈæt",
          "walk": "wˈɔk",
          "church": "ʧˈɜɹʧ",
          "stop": "stˈɑp",
          "run": "ɹˈʌn",
          "carry": "kˈæɹi",
          "quiet": "kwˈIət",
          "dark": "dˈɑɹk",
          "i": "ˈI",
          "have": "hˈæv",
          "to": "tˈu",
          "the": "ðə",
          "up": "ˈʌp",
          "chapter": "ʧˈæptəɹ",
          "twelve": "twˈɛlv",
          "fifty": "fˈɪfti",
          "dollars": "dˈɑləɹz"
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

    @Test
    fun `normalizes numbers and currency inside toKokoroPhonemes and toEspeakIpa`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        assertEquals("ʧˈæptəɹ twˈɛlv, fˈɪfti dˈɑləɹz", phon.toKokoroPhonemes("Chapter 12, $50"))
        assertEquals("tʃˈæptəɹ twˈɛlv, fˈɪfti dˈɑləɹz", phon.toEspeakIpa("Chapter 12, $50"))
    }

    @Test
    fun `distinguishes shouted words from initialisms`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        assertEquals("stˈɑp!", phon.toKokoroPhonemes("STOP!"))
        assertEquals("ˈɛf bˈi ˈI", phon.toKokoroPhonemes("FBI"))
        assertEquals("ˈA ˈI", phon.toKokoroPhonemes("AI"))
    }

    @Test
    fun `disambiguates contextual heteronyms read and wind`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        assertEquals("ˈI hˈæv ɹˈɛd", phon.toKokoroPhonemes("I have read"))
        assertEquals("tˈu ɹˈid", phon.toKokoroPhonemes("to read"))
        assertEquals("ðə wˈɪnd", phon.toKokoroPhonemes("the wind"))
        assertEquals("tˈu wˈInd ˈʌp", phon.toKokoroPhonemes("to wind up"))
    }

    @Test
    fun `handles doubled consonants, ied, and common derivational suffixes`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        assertEquals("ɹˈʌnɪŋ stˈɑpt", phon.toKokoroPhonemes("running stopped"))
        assertEquals("kˈæɹid kwˈIətli dˈɑɹknəs", phon.toKokoroPhonemes("carried quietly darkness"))
    }

    @Test
    fun `produces stressed cluster-aware IPA for OOV fantasy names`() {
        val phon = MisakiEnglishPhonemizer.parse(lexicon)
        val shadowvale = phon.toKokoroPhonemes("Shadowvale")
        val kaelthorne = phon.toKokoroPhonemes("Kaelthorne")
        val nightfall = phon.toKokoroPhonemes("Nightfall")

        assertTrue(shadowvale.startsWith("ʃ"), "Expected 'sh' digraph in $shadowvale")
        assertTrue(shadowvale.contains("ˈ"), "Expected stress mark in $shadowvale")
        assertTrue(kaelthorne.contains("θ"), "Expected 'th' digraph in $kaelthorne")
        assertTrue(nightfall.contains("I"), "Expected 'igh' diphthong in $nightfall")
        assertTrue(nightfall.endsWith("l"), "Expected collapsed 'll' in $nightfall")
    }
}
