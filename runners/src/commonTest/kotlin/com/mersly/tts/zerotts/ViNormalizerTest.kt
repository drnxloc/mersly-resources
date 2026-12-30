package com.mersly.tts.zerotts

import kotlin.test.Test
import kotlin.test.assertEquals

class ViNormalizerTest {
    private val normalizer = ViNormalizer(ViNormalizer.parseAbbreviations(ZeroTtsGolden.abbreviations)) { it }

    @Test
    fun `every golden input is rewritten like the reference`() {
        ZeroTtsGolden.normalizer.forEachIndexed { index, (input, expected) ->
            assertEquals(expected, normalizer.normalize(input), "case $index: $input")
        }
    }

    @Test
    fun `numbers use the Vietnamese sandhi`() {
        assertEquals("mười lăm", VietnameseNumbers.expand("15"))
        assertEquals("hai mươi mốt", VietnameseNumbers.expand("21"))
        assertEquals("một trăm linh tư", VietnameseNumbers.expand("104"))
        assertEquals("mười hai phẩy năm", VietnameseNumbers.expand("12,5"))
    }

    @Test
    fun `a number too large for the scale table is read digit by digit`() {
        val number = "1234567890123456789012"
        assertEquals(VietnameseNumbers.expandDigit(number), VietnameseNumbers.expand(number))
        assertEquals("một hai", VietnameseNumbers.expandDigit("12"))
    }

    @Test
    fun `the abbreviation table keeps every reading of an acronym in file order`() {
        val table = ViNormalizer.parseAbbreviations("# comment\nBCS:ban cán sự,bao cao su\nno colon\n\nQ:quận")
        assertEquals(listOf("ban cán sự", "bao cao su"), table["BCS"])
        assertEquals(listOf("quận"), table["Q"])
        assertEquals(2, table.size)
    }
}
