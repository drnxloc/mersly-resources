package com.mersly.tts.mersly

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViIpaPhonemizerTest {
    @Test
    fun `handles uu ui iu uai semivowel codas without leaking raw Vietnamese vowels`() {
        val actual = ViIpaPhonemizer.toIpa("lưu cứu gửi túi líu", region = "bac", skipNormalize = true)
        assertEquals("lˈiw kˈiɜw ɣˈy4j t̪ˈuɜj lˈiɜw", actual)
        val rawVowels = setOf('ư', 'ă', 'â', 'ê', 'ô', 'ơ')
        assertTrue(actual.none { it in rawVowels }, "Unexpected raw vowel in: $actual")
    }

    @Test
    fun `maps c coda to k after o and o-hat and to c elsewhere`() {
        assertEquals(
            "ɗˈɔ6k kˈoɜk bˈaːɜc kˈuɜc tʃˈyəɜc ɗˈyə6c",
            ViIpaPhonemizer.toIpa("đọc cốc bác cúc trước được", region = "bac", skipNormalize = true)
        )
    }

    @Test
    fun `keeps i glide in gie clusters across bac and nam regions`() {
        assertEquals("zˈiɛɜt̪ zˈiɛɜŋ", ViIpaPhonemizer.toIpa("giết giếng", region = "bac", skipNormalize = true))
        assertEquals("jˈiɛɜt̪ jˈiɛɜŋ", ViIpaPhonemizer.toIpa("giết giếng", region = "nam", skipNormalize = true))
        assertEquals("zˈi2", ViIpaPhonemizer.toIpa("gì", region = "bac", skipNormalize = true))
        assertEquals("zˈaː", ViIpaPhonemizer.toIpa("gia", region = "bac", skipNormalize = true))
        assertEquals("ɹˈəm ɹˈaːn", ViIpaPhonemizer.toIpa("râm ran", region = "bac", skipNormalize = true))
    }

    @Test
    fun `matches espeak vowel contrasts and tone-1 rules`() {
        assertEquals("kˈe-ɜc mˈe-6ɲ", ViIpaPhonemizer.toIpa("cách mạnh", region = "bac", skipNormalize = true))
        assertEquals("t̪ˈiəɜ t̪ˈiɛ2n", ViIpaPhonemizer.toIpa("tía tiền", region = "bac", skipNormalize = true))
        assertEquals("bˈəɪ ɗˈə1w kˈə2w", ViIpaPhonemizer.toIpa("bây đâu cầu", region = "bac", skipNormalize = true))
        assertEquals("t̪ˈoj sˈin tʃˈaː2w", ViIpaPhonemizer.toIpa("tôi xin chào", region = "bac", skipNormalize = true))
    }

    @Test
    fun `encodeIds prefers 2-char diphthong keys when present and falls back to single chars`() {
        val ukMap = mapOf(
            "^" to listOf(1),
            "$" to listOf(2),
            "_" to listOf(0),
            " " to listOf(3),
            "a" to listOf(14),
            "ɪ" to listOf(74),
            "e" to listOf(18),
            "aɪ" to listOf(161),
            "eɪ" to listOf(164)
        )
        assertContentEquals(
            longArrayOf(1, 0, 161, 0, 3, 0, 164, 0, 2),
            ViIpaPhonemizer.encodeIds("aɪ eɪ", ukMap)
        )

        val usMap = ukMap - setOf("aɪ", "eɪ")
        assertContentEquals(
            longArrayOf(1, 0, 14, 0, 74, 0, 3, 0, 18, 0, 74, 0, 2),
            ViIpaPhonemizer.encodeIds("aɪ eɪ", usMap)
        )
    }
}
