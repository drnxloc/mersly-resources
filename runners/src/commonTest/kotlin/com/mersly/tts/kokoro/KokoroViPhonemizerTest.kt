package com.mersly.tts.kokoro

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class KokoroViPhonemizerTest {
    private val kokoroVocab: Set<Char> = setOf(
        ';', ':', ',', '.', '!', '?', '—', '…', '"', '(', ')', '“', '”', ' ',
        '\u0303', 'ʣ', 'ʥ', 'ʦ', 'ʨ', 'ᵝ', '\uAB67', 'A', 'I', 'O', 'Q', 'S', 'T', 'W', 'Y', 'ᵊ',
        'a', 'b', 'c', 'd', 'e', 'f', 'h', 'i', 'j', 'k', 'l', 'm', 'n', 'o', 'p', 'q', 'r', 's', 't', 'u', 'v', 'w', 'x', 'y', 'z',
        'ɑ', 'ɐ', 'ɒ', 'æ', 'β', 'ɔ', 'ɕ', 'ç', 'ɖ', 'ð', 'ʤ', 'ə', 'ɚ', 'ɛ', 'ɜ', 'ɟ', 'ɡ', 'ɥ', 'ɨ', 'ɪ', 'ʝ',
        'ɯ', 'ɰ', 'ŋ', 'ɳ', 'ɲ', 'ɴ', 'ø', 'ɸ', 'θ', 'œ', 'ɹ', 'ɾ', 'ɻ', 'ʁ', 'ɽ', 'ʂ', 'ʃ', 'ʈ', 'ʧ',
        'ʊ', 'ʋ', 'ʌ', 'ɣ', 'ɤ', 'χ', 'ʎ', 'ʒ', 'ʔ', 'ˈ', 'ˌ', 'ː', 'ʰ', 'ʲ', '↓', '→', '↗', '↘', 'ᵻ'
    )

    @Test
    fun `encodes all six Vietnamese tones using Kokoro tone symbols`() {
        assertEquals("mˈaː mˈaː↘ mˈaː↗ mˈaː↓ mˈaːʔ↗ mˈaːʔ↓", KokoroViPhonemizer.toPhonemes("ma mà má mả mã mạ"))
        assertEquals("bˈaː bˈaː↘ bˈaː↗ bˈaː↓ bˈaːʔ↗ bˈaːʔ↓", KokoroViPhonemizer.toPhonemes("ba bà bá bả bã bạ"))
    }

    @Test
    fun `preserves all vig2p minimal-pair onset and vowel contrasts`() {
        // t vs th
        assertEquals("tˈyə↘ŋ", KokoroViPhonemizer.toPhonemes("tường"))
        assertEquals("θˈyə↘ŋ", KokoroViPhonemizer.toPhonemes("thường"))
        assertEquals("tˈɛw θˈɛw", KokoroViPhonemizer.toPhonemes("teo theo"))
        assertNotEquals(KokoroViPhonemizer.toPhonemes("tường"), KokoroViPhonemizer.toPhonemes("thường"))

        // tr vs ch
        assertEquals("ʈʂˈyə↗c", KokoroViPhonemizer.toPhonemes("trước"))
        assertEquals("ʧˈyə↗c", KokoroViPhonemizer.toPhonemes("chước"))
        assertNotEquals(KokoroViPhonemizer.toPhonemes("trước"), KokoroViPhonemizer.toPhonemes("chước"))

        // s vs x
        assertEquals("ʂˈo↗", KokoroViPhonemizer.toPhonemes("số"))
        assertEquals("sˈo↗", KokoroViPhonemizer.toPhonemes("xố"))
        assertEquals("ʂˈiɲ sˈiɲ", KokoroViPhonemizer.toPhonemes("sinh xinh"))
        assertNotEquals(KokoroViPhonemizer.toPhonemes("số"), KokoroViPhonemizer.toPhonemes("xố"))

        // gi vs d vs r vs đ
        assertEquals("ʝˈaː↓j", KokoroViPhonemizer.toPhonemes("giải"))
        assertEquals("zˈaː↓j", KokoroViPhonemizer.toPhonemes("dải"))
        assertEquals("ʝˈi↘ zˈi↘", KokoroViPhonemizer.toPhonemes("gì dì"))
        assertEquals("ʝˈiɛ↗t ʝˈiɛ↗ŋ", KokoroViPhonemizer.toPhonemes("giết giếng"))
        assertEquals("ɹˈəm ɹˈaːn", KokoroViPhonemizer.toPhonemes("râm ran"))
        assertEquals("dˈɔʔ↓k dˈyəʔ↓c", KokoroViPhonemizer.toPhonemes("đọc được"))

        // anh/ach -> æ vs ênh/êch -> e
        assertEquals("kˈæ↗c kˈe↗c", KokoroViPhonemizer.toPhonemes("cách kếch"))
        assertEquals("mˈæʔ↓ɲ mˈeʔ↓ɲ", KokoroViPhonemizer.toPhonemes("mạnh mệnh"))
    }

    @Test
    fun `handles coda rules, diphthongs, triphthongs, glides, and special unmarked au`() {
        assertEquals("kˈɔ↗k kˈo↗k kˈu↗c", KokoroViPhonemizer.toPhonemes("cóc cốc cúc"))
        assertEquals("bˈaː↗c bˈaː↗t bˈaː↗p", KokoroViPhonemizer.toPhonemes("bác bát báp"))
        assertEquals("bˈəɪ ʝˈəɪ↗", KokoroViPhonemizer.toPhonemes("bây giấy"))
        assertEquals("bˈə→w dˈə→w kˈə↘w", KokoroViPhonemizer.toPhonemes("bâu đâu cầu"))
        assertEquals("lˈiw kˈi↗w lˈi↗w", KokoroViPhonemizer.toPhonemes("lưu cứu líu"))
        assertEquals("hˈyəw ɹˈyəʔ↓w", KokoroViPhonemizer.toPhonemes("hươu rượu"))
        assertEquals("kwˈaː↗ hwˈaʔ↓c xwˈiɛ↗t xwˈi↓w", KokoroViPhonemizer.toPhonemes("quá hoặc khuyết khuỷu"))
        assertEquals("ʝˈa↘w", KokoroViPhonemizer.toPhonemes("giàu"))
    }

    @Test
    fun `matches full vig2p golden sentences and emits only valid Kokoro vocab characters`() {
        val cases = listOf(
            "Xin chào, tôi thường đọc số trước. Tiếng ve râm ran." to
                "sˈin ʧˈaː↘w, tˈoj θˈyə↘ŋ dˈɔʔ↓k ʂˈo↗ ʈʂˈyə↗c. tˈiɛ↗ŋ vˈɛ ɹˈəm ɹˈaːn.",
            "Tường nhà khách đã được sơn lại." to
                "tˈyə↘ŋ ɲˈaː↘ xˈæ↗c dˈaːʔ↗ dˈyəʔ↓c ʂˈəːn lˈaːʔ↓j.",
            "Hôm nay trời đẹp quá, chúng ta cùng đi dạo nhé!" to
                "hˈom nˈaj ʈʂˈəː↘j dˈɛʔ↓p kwˈaː↗, ʧˈu↗ŋ tˈaː kˈu↘ŋ dˈi zˈaːʔ↓w ɲˈɛ↗!"
        )

        for ((input, expected) in cases) {
            val actual = KokoroViPhonemizer.toPhonemes(input)
            assertEquals(expected, actual, "Mismatch for: $input")
            val unknown = actual.filterNot { it in kokoroVocab }.toSet()
            assertTrue(unknown.isEmpty(), "Emitted unknown Kokoro vocab symbols $unknown for: $input")
        }
    }
}
