package com.mersly.tts.zerotts

import kotlin.test.Test
import kotlin.test.assertEquals

class BpeTokenizerTest {
    private val tokenizer = BpeTokenizer.parse(TinyTokenizer.json) { it }
    private fun id(token: String) = TinyTokenizer.id(token)

    @Test
    fun `ids are wrapped in bos and eot`() {
        assertEquals(listOf(1, id("a"), 2), tokenizer.ids("a"))
        assertEquals(listOf(1, 2), tokenizer.ids(""))
    }

    @Test
    fun `merges apply by rank inside a word`() {
        assertEquals(listOf(1, id("the"), id(" "), id("and"), 2), tokenizer.ids("the and"))
        assertEquals(listOf(1, id("th"), id("a"), 2), tokenizer.ids("tha"))
    }

    @Test
    fun `whitespace runs collapse to one space token`() {
        assertEquals(tokenizer.ids("a b"), tokenizer.ids("a \t\n  b"))
    }

    @Test
    fun `punctuation and digits are pieces of their own and never merge`() {
        assertEquals(
            listOf(1, id("a"), id(","), id("1"), id("2"), id("."), id("b"), 2),
            tokenizer.ids("a,12.b")
        )
    }

    @Test
    fun `a character outside the vocabulary becomes unk and the rest still merges`() {
        assertEquals(listOf(1, id("th"), 8, id("an"), 2), tokenizer.ids("théan"))
    }

    @Test
    fun `a reserved token written in the text stands for its id`() {
        assertEquals(listOf(1, id("a"), 3, id("a"), 2), tokenizer.ids("a<soa>a"))
    }

    @Test
    fun `the body is cut at the maximum length`() {
        assertEquals(listOf(1, id("a"), id("a"), 2), tokenizer.ids("aaaaa", maxLength = 2))
    }
}
