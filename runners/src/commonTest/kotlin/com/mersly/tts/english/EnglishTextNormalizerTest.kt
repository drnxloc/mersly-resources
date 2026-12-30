package com.mersly.tts.english

import kotlin.test.Test
import kotlin.test.assertEquals

class EnglishTextNormalizerTest {
    @Test
    fun `expands integers, decimals, negatives, ranges, and fractions`() {
        assertEquals("zero", EnglishTextNormalizer.normalize("0"))
        assertEquals("forty two", EnglishTextNormalizer.normalize("42"))
        assertEquals(
            "one million two hundred thirty four thousand five hundred sixty seven",
            EnglishTextNormalizer.normalize("1,234,567")
        )
        assertEquals("three point one four", EnglishTextNormalizer.normalize("3.14"))
        assertEquals("minus five", EnglishTextNormalizer.normalize("-5"))
        assertEquals("ten to fifteen", EnglishTextNormalizer.normalize("10-15"))
        assertEquals("one half and three quarters", EnglishTextNormalizer.normalize("1/2 and 3/4"))
    }

    @Test
    fun `expands ordinals, years, and decades`() {
        assertEquals("first, second, third, fourth", EnglishTextNormalizer.normalize("1st, 2nd, 3rd, 4th"))
        assertEquals("twenty first and one hundred second", EnglishTextNormalizer.normalize("21st and 102nd"))
        assertEquals("nineteen ninety five", EnglishTextNormalizer.normalize("1995"))
        assertEquals("nineteen hundred and nineteen oh five", EnglishTextNormalizer.normalize("1900 and 1905"))
        assertEquals("two thousand and two thousand five", EnglishTextNormalizer.normalize("2000 and 2005"))
        assertEquals("in twenty twenty six", EnglishTextNormalizer.normalize("in 2026"))
        assertEquals("nineteen nineties and eighties", EnglishTextNormalizer.normalize("1990s and '80s"))
    }

    @Test
    fun `expands currency, time, percentages, and units`() {
        assertEquals("one dollar and fifty dollars", EnglishTextNormalizer.normalize("$1 and $50"))
        assertEquals("twelve dollars and fifty cents", EnglishTextNormalizer.normalize("$12.50"))
        assertEquals("two point five million dollars", EnglishTextNormalizer.normalize("$2.5M"))
        assertEquals("forty pounds and fifteen euros and five hundred yen", EnglishTextNormalizer.normalize("£40 and €15 and ¥500"))
        assertEquals("seven o'clock", EnglishTextNormalizer.normalize("7:00"))
        assertEquals("seven oh five", EnglishTextNormalizer.normalize("7:05"))
        assertEquals("seven thirty p m", EnglishTextNormalizer.normalize("7:30 p.m."))
        assertEquals("ninety nine point five percent", EnglishTextNormalizer.normalize("99.5%"))
        assertEquals(
            "ten kilometers at seventy two degrees Fahrenheit and twenty five degrees Celsius",
            EnglishTextNormalizer.normalize("10km at 72°F and 25°C")
        )
    }

    @Test
    fun `expands abbreviations, typography, and context-gated roman numerals while keeping pronoun I`() {
        assertEquals(
            "Mister Smith and Doctor Jones read Chapter four, World War two, and I stayed.",
            EnglishTextNormalizer.normalize("Mr. Smith & Dr. Jones read Chapter IV, World War II, & I stayed.")
        )
        assertEquals("Chapter twelve, wait, yes!", EnglishTextNormalizer.normalize("Ch. 12\u2014wait\u2013yes!"))
        assertEquals("for example, Saint Jude", EnglishTextNormalizer.normalize("e.g., St. Jude"))
        assertEquals("I think I am ready.", EnglishTextNormalizer.normalize("I think I am ready."))
    }
}
