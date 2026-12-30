package com.mersly.tts.vifasttts

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViFastTtsModelTest {
    private val configJson = """
        {
          "sample_rate": 24000,
          "mel": { "n_fft": 64, "win_length": 64, "hop_length": 16 }
        }
    """.trimIndent()

    private class FakeSession : ModelSession {
        var closed = false
        var lastInputs: Map<String, Tensor>? = null
        var handler: (Map<String, Tensor>) -> Map<String, Tensor> = { emptyMap() }

        override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
            lastInputs = inputs
            return handler(inputs)
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeRuntime(private val failOn: String? = null) : ModelRuntime {
        val sessions = mutableMapOf<String, FakeSession>()

        override fun available(): Boolean = true

        override suspend fun open(path: String): ModelSession {
            if (failOn != null && path.endsWith(failOn)) error("fail $path")
            val session = FakeSession()
            if (path.endsWith("acoustic.onnx")) {
                session.handler = {
                    mapOf("mel" to Tensor(longArrayOf(1, 12, 100), floats = FloatArray(12 * 100)))
                }
            } else {
                val bins = 33
                val frames = 12
                val real = FloatArray(bins * frames)
                for (t in 0 until frames) real[t] = 0.2f * 64f
                session.handler = {
                    mapOf(
                        "spec_real" to Tensor(longArrayOf(1, bins.toLong(), frames.toLong()), floats = real),
                        "spec_imag" to Tensor(longArrayOf(1, bins.toLong(), frames.toLong()), floats = FloatArray(bins * frames))
                    )
                }
            }
            sessions[path.substringAfterLast('/')] = session
            return session
        }
    }

    private fun reader(): PackFileReader = PackFileReader { path ->
        when (path) {
            "resolved_config.json" -> configJson.encodeToByteArray()
            else -> error("missing $path")
        }
    }

    @Test
    fun `runs acoustic and vocoder sessions with istft output`() = runTest {
        val runtime = FakeRuntime()
        val model = assertNotNull(ViFastTtsModel.open("/pack", runtime, reader = reader()))
        assertEquals(24000, model.sampleRate)
        assertEquals(listOf("Ngọc Huyền"), model.speakers)

        val wav = model.synthesize("Xin chào Việt Nam.", "Ngọc Huyền")
        assertEquals(11 * 16, wav.size)
        assertTrue(wav.all { it.isFinite() && it in -1f..1f })

        val acousticInputs = assertNotNull(runtime.sessions.getValue("acoustic.onnx").lastInputs)
        assertContentEquals(longArrayOf(1L, 4L, 7L), acousticInputs.getValue("features").shape)
        assertEquals(1.0f, acousticInputs.getValue("speed").floats!![0])
        assertEquals(0.5f, acousticInputs.getValue("gate_threshold").floats!![0])

        model.close()
        assertTrue(runtime.sessions.values.all { it.closed })
    }

    @Test
    fun `closes acoustic session when vocoder fails to open`() = runTest {
        val runtime = FakeRuntime(failOn = "vocoder.onnx")
        assertNull(ViFastTtsModel.open("/pack", runtime, reader = reader()))
        assertTrue(runtime.sessions.getValue("acoustic.onnx").closed)
    }
}
