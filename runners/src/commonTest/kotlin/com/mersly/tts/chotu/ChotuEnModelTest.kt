package com.mersly.tts.chotu

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import com.mersly.tts.english.EnglishPhonemeProfile
import com.mersly.tts.english.EnglishPhonemizer
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChotuEnModelTest {
    private fun floatBytes(vararg values: Float): ByteArray {
        val out = ByteArray(values.size * 4)
        values.forEachIndexed { i, v ->
            val bits = v.toRawBits()
            out[i * 4] = (bits and 0xFF).toByte()
            out[i * 4 + 1] = ((bits shr 8) and 0xFF).toByte()
            out[i * 4 + 2] = ((bits shr 16) and 0xFF).toByte()
            out[i * 4 + 3] = ((bits shr 24) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun `prefers native englishPhonemizer with US and UK routing and formats speakers matching Kokoro EN`() = runTest {
        val files = mapOf(
            "chotu_tts_v0_3_int8_mm.onnx" to byteArrayOf(1),
            "vocab.json" to """{"h": 1, "i": 2, " ": 3, ".": 4}""".encodeToByteArray(),
            "voices/index.json" to """
                {
                  "af_heart": { "id": 0, "file": "af_heart.bin", "dim": 2, "bytes": 8 },
                  "bf_emma": { "id": 1, "file": "bf_emma.bin", "dim": 2, "bytes": 8 }
                }
            """.trimIndent().encodeToByteArray(),
            "voices/af_heart.bin" to floatBytes(0.1f, 0.2f),
            "voices/bf_emma.bin" to floatBytes(0.3f, 0.4f),
            "onnx_io_schema.json" to """
                {
                  "models": {
                    "chotu_tts_v0_3_int8_mm.onnx": {
                      "inputs": [
                        { "name": "phoneme_chunk", "type": "int64", "shape": [1, null] },
                        { "name": "voice_vec", "type": "float", "shape": [1, 2] },
                        { "name": "commit_len", "type": "int64", "shape": [1] }
                      ],
                      "outputs": [
                        { "name": "audio_chunk", "type": "float", "shape": [1, null] }
                      ]
                    }
                  }
                }
            """.trimIndent().encodeToByteArray()
        )
        val reader = object : PackFileReader {
            override fun read(path: String): ByteArray = files[path] ?: error("missing $path")
            override fun listFiles(relativeDir: String): List<String> =
                if (relativeDir.isEmpty()) listOf("chotu_tts_v0_3_int8_mm.onnx") else emptyList()
        }
        val phonemizerCalls = mutableListOf<Pair<Boolean, EnglishPhonemeProfile>>()
        val nativePhonemizer = object : EnglishPhonemizer {
            override fun available(): Boolean = true
            override fun phonemize(text: String, british: Boolean, profile: EnglishPhonemeProfile): String {
                phonemizerCalls += british to profile
                return "hi."
            }
        }
        val runtime = object : ModelRuntime {
            override fun available(): Boolean = true
            override suspend fun open(path: String): ModelSession = object : ModelSession {
                override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> =
                    mapOf("audio_chunk" to Tensor(longArrayOf(1L, 3L), floats = floatArrayOf(0.2f, -0.3f, 0.1f)))
                override fun close() = Unit
            }
        }

        val model = assertNotNull(ChotuEnModel.open("/fake", runtime, reader, nativePhonemizer))
        assertEquals(listOf("Heart (US)", "Emma (UK)"), model.speakers)
        val usAudio = model.synthesize("Hi.", "Heart (US)")
        val ukAudio = model.synthesize("Hi.", "bf_emma")
        assertTrue(usAudio.isNotEmpty() && ukAudio.isNotEmpty())
        assertEquals(
            listOf(false to EnglishPhonemeProfile.Kokoro, true to EnglishPhonemeProfile.Kokoro),
            phonemizerCalls
        )
    }
}
