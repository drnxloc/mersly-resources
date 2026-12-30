package com.mersly.tts.vieneu

import kotlin.test.Test
import kotlin.test.assertEquals

class ByteLevelBpeTokenizerTest {
    private val sampleTokenizerJson = """
        {
          "added_tokens": [
            {"id": 0, "content": "<|pad|>"},
            {"id": 1, "content": "<|bos|>"},
            {"id": 2, "content": "<|eos|>"},
            {"id": 8, "content": "<|emotion_0|>"},
            {"id": 43, "content": "<|unk|>"}
          ],
          "model": {
            "type": "BPE",
            "unk_token": "<|unk|>",
            "vocab": {
              "<|pad|>": 0,
              "<|bos|>": 1,
              "<|eos|>": 2,
              "<|emotion_0|>": 8,
              "<|unk|>": 43,
              "s": 100,
              "i": 101,
              "n": 102,
              "Ġ": 103,
              "Ã": 104,
              "¦": 105,
              "Ã¦": 200
            },
            "merges": [
              ["Ã", "¦"]
            ]
          }
        }
    """.trimIndent()

    @Test
    fun `encodes ByteLevel UTF-8 IPA bytes with merges and without wrapping BOS or EOS`() {
        val tok = ByteLevelBpeTokenizer.parse(sampleTokenizerJson)

        // 'æ' is UTF-8 0xC3 0xA6 -> 'Ã' + '¦' -> merged to 200; space -> 'Ġ' (103)
        assertEquals(listOf(100, 101, 102, 103, 200), tok.encode("sin æ"))
    }

    @Test
    fun `preserves inline special tokens like emotion tags`() {
        val tok = ByteLevelBpeTokenizer.parse(sampleTokenizerJson)

        assertEquals(listOf(8, 103, 100, 101, 102), tok.encode("<|emotion_0|> sin"))
    }
}
