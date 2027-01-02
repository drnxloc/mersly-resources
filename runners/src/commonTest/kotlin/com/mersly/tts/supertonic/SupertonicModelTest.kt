package com.mersly.tts.supertonic

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import com.mersly.tts.defaultTextNormalizer
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SupertonicModelTest {
    private val ttsJson = """
        {
          "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
          "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 }
        }
    """.trimIndent()

    private val indexerJson = "[" + List(128) { i -> i }.joinToString(",") + "]"

    private val styleJson = """
        {
          "style_ttl": { "dims": [1, 1, 2], "data": [[[0.1, 0.2]]] },
          "style_dp": { "dims": [1, 1, 2], "data": [[[0.3, 0.4]]] }
        }
    """.trimIndent()

    private class FakeSession(
        private val name: String,
        private val handler: (Map<String, Tensor>, List<String>) -> Map<String, Tensor>
    ) : ModelSession {
        var calls = 0
        var closed = false
        var lastInputs: Map<String, Tensor>? = null

        override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
            calls++
            lastInputs = inputs
            return handler(inputs, outputs)
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeRuntime(private val failOn: String? = null) : ModelRuntime {
        val sessions = mutableMapOf<String, FakeSession>()

        override fun available(): Boolean = true

        override suspend fun open(path: String): ModelSession {
            if (failOn != null && path.endsWith(failOn)) error("boom $path")
            val session = when {
                path.endsWith("duration_predictor.onnx") -> FakeSession("dp") { _, _ ->
                    mapOf("duration" to Tensor(longArrayOf(1), floats = floatArrayOf(0.5f)))
                }
                path.endsWith("text_encoder.onnx") -> FakeSession("enc") { inputs, _ ->
                    val t = inputs.getValue("text_ids").shape[1]
                    mapOf("text_emb" to Tensor(longArrayOf(1, 256, t), floats = FloatArray((256 * t).toInt())))
                }
                path.endsWith("vector_estimator.onnx") -> FakeSession("vec") { inputs, _ ->
                    val noisy = inputs.getValue("noisy_latent")
                    mapOf("denoised_latent" to Tensor(noisy.shape, floats = FloatArray(noisy.floats!!.size) { 0.2f }))
                }
                path.endsWith("vocoder.onnx") -> FakeSession("voc") { _, _ ->
                    mapOf("wav_tts" to Tensor(longArrayOf(1, 25000), floats = FloatArray(25000) { 0.25f }))
                }
                else -> error("unexpected $path")
            }
            sessions[path.substringAfterLast('/')] = session
            return session
        }
    }

    private fun reader(): PackFileReader = object : PackFileReader {
        private val files = mapOf(
            "onnx/tts.json" to ttsJson.encodeToByteArray(),
            "onnx/unicode_indexer.json" to indexerJson.encodeToByteArray(),
            "voice_styles/bao_kim.json" to styleJson.encodeToByteArray(),
            "voice_styles/quang_huy.json" to styleJson.encodeToByteArray()
        )

        override fun read(path: String): ByteArray = files.getValue(path)

        override fun listFiles(relativeDir: String): List<String> =
            if (relativeDir == "voice_styles") listOf("bao_kim.json", "quang_huy.json") else emptyList()
    }

    @Test
    fun `runs four-stage flow matching pipeline and closes all sessions`() = runTest {
        val runtime = FakeRuntime()
        val model = assertNotNull(
            SupertonicModel.open(
                directory = "/pack",
                runtime = runtime,
                nfkd = defaultTextNormalizer()::nfkd,
                reader = reader(),
                totalSteps = 4,
                random = Random(42)
            )
        )
        assertEquals(44100, model.sampleRate)
        assertEquals(listOf("Bảo Kim", "Quang Huy"), model.speakers)

        val wav = model.synthesize("Hello world", "bao_kim", "en")
        assertTrue(wav.isNotEmpty())
        assertTrue(wav.all { it.isFinite() && it in -1f..1f })
        assertEquals(4, runtime.sessions.getValue("vector_estimator.onnx").calls)
        val lastVecInputs = assertNotNull(runtime.sessions.getValue("vector_estimator.onnx").lastInputs)
        assertEquals(3f, lastVecInputs.getValue("current_step").floats!![0])
        assertEquals(4f, lastVecInputs.getValue("total_step").floats!![0])

        model.close()
        assertTrue(runtime.sessions.values.all { it.closed })
    }

    @Test
    fun `closes already opened sessions when a later session fails to open`() = runTest {
        val runtime = FakeRuntime(failOn = "vocoder.onnx")
        val model = SupertonicModel.open(
            directory = "/pack",
            runtime = runtime,
            nfkd = defaultTextNormalizer()::nfkd,
            reader = reader()
        )
        assertNull(model)
        assertEquals(3, runtime.sessions.size)
        assertTrue(runtime.sessions.values.all { it.closed })
    }
}
