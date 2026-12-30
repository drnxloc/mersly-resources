package com.mersly.tts.kokoro

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KokoroModelTest {
    private val voicesJson = """
        {
          "voices": [
            { "id": "diem_trinh", "name": "Diễm Trinh", "file": "voices/diem_trinh.bin", "rows": 1 }
          ]
        }
    """.trimIndent()

    private val configJson = """
        {
          "vocab": {
            " ": 16,
            "a": 43, "c": 45, "d": 46, "e": 47, "h": 50, "i": 51, "j": 52, "k": 53,
            "l": 54, "m": 55, "n": 56, "o": 57, "p": 58, "s": 61, "t": 62, "u": 63,
            "v": 64, "w": 65, "x": 66, "y": 67, "z": 68,
            "æ": 72, "ɔ": 76, "ə": 83, "ɛ": 86, "ʝ": 103, "ŋ": 112, "ɲ": 114,
            "θ": 119, "ɹ": 123, "ʂ": 130, "ʈ": 132, "ʧ": 133, "ʔ": 148,
            "ˈ": 156, "ː": 158, "↓": 169, "→": 171, "↗": 172, "↘": 173,
            ".": 4, ",": 3
          }
        }
    """.trimIndent()

    private class RecordingSession : ModelSession {
        var lastInputs: Map<String, Tensor>? = null
        val capturedIds = mutableListOf<LongArray>()

        override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
            lastInputs = inputs
            inputs["input_ids"]?.longs?.let { capturedIds.add(it) }
            return mapOf("waveform" to Tensor(longArrayOf(4L), floats = floatArrayOf(0.2f, 0.2f, 0.2f, 0.2f)))
        }

        override fun close() = Unit
    }

    private class RecordingRuntime(val session: RecordingSession) : ModelRuntime {
        override fun available(): Boolean = true
        override suspend fun open(path: String): ModelSession = session
    }

    private fun packReader(files: Map<String, ByteArray>) = PackFileReader { rel ->
        files[rel] ?: error("Missing file: $rel")
    }

    @Test
    fun `encodes Kokoro vig2p tone and onset tokens without dropping d or tones`() = runTest {
        val session = RecordingSession()
        val styleBytes = ByteArray(256 * 4)
        val reader = packReader(
            mapOf(
                "voices.json" to voicesJson.encodeToByteArray(),
                "config.json" to configJson.encodeToByteArray(),
                "voices/diem_trinh.bin" to styleBytes
            )
        )

        val model = assertNotNull(
            KokoroModel.open(
                directory = "/voices/kokoro-vi",
                runtime = RecordingRuntime(session),
                nfc = { it },
                reader = reader
            )
        )

        val audio = model.synthesize("thường đọc số trước.", "Diễm Trinh")
        assertEquals(4, audio.size)

        val ids = session.capturedIds.single()
        assertEquals(0L, ids.first())
        assertEquals(0L, ids.last())
        assertTrue(119L in ids, "Expected θ (th) token id 119 in $ids")
        assertTrue(46L in ids, "Expected d (đ) token id 46 in $ids")
        assertTrue(130L in ids, "Expected ʂ (s) token id 130 in $ids")
        assertTrue(132L in ids, "Expected ʈ (tr) token id 132 in $ids")
        assertTrue(173L in ids, "Expected ↘ (huyền) token id 173 in $ids")
        assertTrue(148L in ids, "Expected ʔ (glottal stop) token id 148 in $ids")
        assertTrue(169L in ids, "Expected ↓ (nặng/hỏi) token id 169 in $ids")
        assertTrue(172L in ids, "Expected ↗ (sắc) token id 172 in $ids")
    }

    @Test
    fun `mergeAudioChunks applies linear crossfade with exact length`() {
        val a = floatArrayOf(1f, 1f, 1f, 1f, 1f)
        val b = floatArrayOf(0f, 0f, 0f, 0f, 0f)

        val merged = KokoroModel.mergeAudioChunks(listOf(a, b), crossfadeSamples = 2)

        assertEquals(8, merged.size)
        assertEquals(1f, merged[0])
        assertEquals(1f, merged[2])
        // overlap weights for overlap=2: fadeOut = 2/3, 1/3
        assertTrue(abs(merged[3] - (2f / 3f)) < 1e-5f, "Got ${merged[3]}")
        assertTrue(abs(merged[4] - (1f / 3f)) < 1e-5f, "Got ${merged[4]}")
        assertEquals(0f, merged[5])
        assertEquals(0f, merged[7])
    }
}
