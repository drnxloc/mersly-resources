package com.mersly.tts

import com.mersly.tts.english.MisakiEnglishPhonemizer
import com.mersly.tts.kokoro.KokoroViPhonemizer
import com.mersly.tts.mersly.ViIpaPhonemizer
import kotlin.test.Test
import kotlin.test.assertTrue

class PunctuationPauseTest {
    @Test
    fun `ViIpaPhonemizer preserves pauses for ellipsis and dashes`() {
        val ipa = ViIpaPhonemizer.toIpa("Chờ đã... tôi \u2014 hoặc anh \u2013 đi ngay; dừng lại: nghe nhé.")
        assertTrue(',' in ipa, "Expected comma pause from ellipsis in '$ipa'")
        assertTrue(';' in ipa, "Expected semicolon pause from em-dash/semicolon in '$ipa'")
        assertTrue(':' in ipa, "Expected colon pause in '$ipa'")
        assertTrue('-' in ipa, "Expected hyphen pause from en-dash in '$ipa'")
    }

    @Test
    fun `KokoroViPhonemizer preserves ellipsis and dash pause tokens`() {
        val phon = KokoroViPhonemizer.toPhonemes("Chờ đã... anh - cô ấy \u2013 đi ngay; rồi: dừng.")
        assertTrue('…' in phon, "Expected ellipsis token in '$phon'")
        assertTrue('\u2014' in phon, "Expected em-dash pause token in '$phon'")
        assertTrue(';' in phon, "Expected semicolon pause token in '$phon'")
        assertTrue(':' in phon, "Expected colon pause token in '$phon'")
    }

    @Test
    fun `MisakiEnglishPhonemizer keeps ellipsis em-dash semicolon and colon`() {
        val phon = MisakiEnglishPhonemizer.parse("""{"wait":"wˈeɪt","now":"nˈaʊ","go":"ɡˈoʊ"}""")
            .toKokoroPhonemes("Wait... now \u2014 go; wait \u2013 now: go.")
        assertTrue('…' in phon, "Expected ellipsis token in '$phon'")
        assertTrue('\u2014' in phon, "Expected em-dash token in '$phon'")
        assertTrue(';' in phon, "Expected semicolon token in '$phon'")
        assertTrue(':' in phon, "Expected colon token in '$phon'")
    }
}
