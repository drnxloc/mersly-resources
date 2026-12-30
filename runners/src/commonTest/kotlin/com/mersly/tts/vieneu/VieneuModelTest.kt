package com.mersly.tts.vieneu

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import com.mersly.tts.fixtures.VieneuVocabFixture
import kotlinx.coroutines.test.runTest
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VieneuModelTest {
    private class Call(val graph: String, val inputs: Map<String, Tensor>, val outputs: List<String>)

    /** Scripts the four graphs. [seconds] is what the duration predictor reports for every chunk. */
    private class FakeRuntime(private val seconds: Double = 2.0) : ModelRuntime {
        val calls = mutableListOf<Call>()
        val closed = mutableListOf<String>()
        var failOn: String? = null

        override fun available() = true

        override suspend fun open(path: String): ModelSession {
            check(!path.endsWith("${failOn}.onnx")) { "cannot load $path" }
            val graph = path.substringAfterLast('/').removeSuffix(".onnx")
            return object : ModelSession {
                override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
                    calls.add(Call(graph, inputs, outputs))
                    return respond(graph, inputs)
                }

                override fun close() {
                    closed.add(graph)
                }
            }
        }

        private fun respond(graph: String, inputs: Map<String, Tensor>): Map<String, Tensor> = when (graph) {
            "text_encoder" -> {
                val length = inputs.getValue("ids").shape[1]
                mapOf("ctx" to Tensor(longArrayOf(1, length, 256), floats = FloatArray(length.toInt() * 256)))
            }
            "duration_predictor" ->
                mapOf("log_seconds" to Tensor(longArrayOf(1), floats = floatArrayOf(ln(seconds).toFloat())))
            "vector_estimator" -> {
                val x = inputs.getValue("x")
                mapOf("v" to Tensor(x.shape, floats = FloatArray(x.floats!!.size)))
            }
            else -> {
                val frames = inputs.getValue("x").shape[2].toInt()
                val samples = frames * SAMPLES_PER_FRAME
                // Louder than full scale, so the clip to [-1, 1] is visible.
                mapOf("wav" to Tensor(longArrayOf(1, 1, samples.toLong()), floats = FloatArray(samples) { 2f }))
            }
        }
    }

    private class FakeLoader(private val engine: G2pEngine?) : G2pLoader {
        var openedPath: String? = null

        override fun available() = true

        override fun open(dictionaryPath: String): G2pEngine? {
            openedPath = dictionaryPath
            return engine
        }
    }

    private fun bytes(floats: FloatArray): ByteArray = ByteArray(floats.size * 4).also { out ->
        floats.forEachIndexed { i, f ->
            val bits = f.toBits()
            for (b in 0 until 4) out[i * 4 + b] = (bits shr (8 * b)).toByte()
        }
    }

    private fun npy(floats: FloatArray, shape: String): ByteArray {
        val dict = "{'descr': '<f4', 'fortran_order': False, 'shape': $shape, }"
        val header = dict.padEnd(117) + "\n"
        return byteArrayOf(0x93.toByte()) + "NUMPY".encodeToByteArray() + byteArrayOf(1, 0, header.length.toByte(), 0) +
            header.encodeToByteArray() + bytes(floats)
    }

    /** A zip of stored entries: local headers, then the central directory and its end record (CRCs left zero). */
    private fun npz(entries: Map<String, ByteArray>): ByteArray {
        fun le(value: Int, size: Int) = ByteArray(size) { (value shr (8 * it)).toByte() }
        var out = ByteArray(0)
        var central = ByteArray(0)
        for ((name, data) in entries) {
            val offset = out.size
            val nameBytes = "$name.npy".encodeToByteArray()
            out += le(0x04034b50, 4) + le(20, 2) + le(0, 2) + le(0, 2) + le(0, 4) + le(0, 4) +
                le(data.size, 4) + le(data.size, 4) + le(nameBytes.size, 2) + le(0, 2) + nameBytes + data
            central += le(0x02014b50, 4) + le(20, 2) + le(20, 2) + le(0, 2) + le(0, 2) + le(0, 4) + le(0, 4) +
                le(data.size, 4) + le(data.size, 4) + le(nameBytes.size, 2) + le(0, 2) + le(0, 2) + le(0, 2) +
                le(0, 2) + le(0, 4) + le(offset, 4) + nameBytes
        }
        val start = out.size
        return out + central + le(0x06054b50, 4) + le(0, 2) + le(0, 2) + le(entries.size, 2) + le(entries.size, 2) +
            le(central.size, 4) + le(start, 4) + le(0, 2)
    }

    private val nullSpk = FloatArray(192) { -1f }
    private val nullStyle = FloatArray(50 * 256) { -2f }

    private fun voicesJson(): String {
        fun preset(spk: Float, style: Float) = """{"speaker_emb":[${List(192) { spk }.joinToString(",")}],
            |"style":[${List(50) { "[" + List(256) { style }.joinToString(",") + "]" }.joinToString(",")}]}"""
            .trimMargin()
        return """{"meta":{},"default_voice":"Minh Quân","presets":{"Adam":${preset(0.25f, 0.5f)},
            |"Minh Quân":${preset(0.75f, 1.5f)}}}""".trimMargin()
    }

    private val pack = mapOf(
        "config.json" to """{"vocab":{"<pad>":0,"<bos>":1,"<eos>":2," ":3,".":4,"a":5,"b":6},"bos_id":1,"eos_id":2,
            |"pad_id":0,"flow_fps":15.625,"sample_rate":24000,"emotion_tags":{}}""".trimMargin().encodeToByteArray(),
        "voices_v3_nano.json" to voicesJson().encodeToByteArray(),
        "constants.npz" to npz(
            mapOf(
                "null_spk" to npy(nullSpk, "(192,)"),
                "null_style" to npy(nullStyle, "(50, 256)")
            )
        )
    )

    private suspend fun open(
        runtime: FakeRuntime,
        g2p: G2pEngine? = FakeG2p(),
        loader: FakeLoader = FakeLoader(g2p),
        random: Random = Random(1),
        sampling: VieneuModel.Sampling = VieneuModel.Sampling.Default
    ) = VieneuModel.open("/pack", runtime, loader, { pack.getValue(it) }, random, sampling)

    @Test
    fun `the default preset comes first and the model speaks at 24 kHz`() = runTest {
        val model = assertNotNull(open(FakeRuntime()))
        assertEquals(listOf("Minh Quân", "Adam"), model.speakers)
        assertEquals(24000, model.sampleRate)
    }

    @Test
    fun `the dictionary is opened from the pack directory`() = runTest {
        val loader = FakeLoader(FakeG2p())
        assertNotNull(open(FakeRuntime(), loader = loader))
        assertEquals("/pack/sea_g2p_vi_en.bin", loader.openedPath)
    }

    @Test
    fun `the graphs run in the reference order with its input names and types and shapes`() = runTest {
        val runtime = FakeRuntime(seconds = 2.0)
        val model = assertNotNull(open(runtime))
        // Opening runs the text encoder once on [bos, eos] for the unconditional context.
        assertEquals(listOf("text_encoder"), runtime.calls.map { it.graph })
        val nullIds = runtime.calls[0].inputs.getValue("ids")
        assertContentEquals(longArrayOf(1, 2), nullIds.shape)
        assertContentEquals(longArrayOf(1, 2), nullIds.longs)
        assertContentEquals(nullStyle, runtime.calls[0].inputs.getValue("style").floats)

        runtime.calls.clear()
        model.synthesize("a.", "Minh Quân")
        val graphs = runtime.calls.map { it.graph }
        assertEquals(listOf("text_encoder", "duration_predictor") + List(16) { listOf("vector_estimator", "vector_estimator") }.flatten() + "codec_decoder", graphs)

        val encode = runtime.calls[0]
        assertContentEquals(longArrayOf(1, 4), encode.inputs.getValue("ids").shape)
        assertContentEquals(longArrayOf(1, 5, 4, 2), encode.inputs.getValue("ids").longs)
        assertContentEquals(longArrayOf(1, 50, 256), encode.inputs.getValue("style").shape)
        assertEquals(1.5f, encode.inputs.getValue("style").floats!![0])
        assertEquals(listOf("ctx"), encode.outputs)

        val duration = runtime.calls[1]
        assertContentEquals(longArrayOf(1, 4, 256), duration.inputs.getValue("ctx").shape)
        assertContentEquals(longArrayOf(1, 4), duration.inputs.getValue("ctx_mask").shape)
        assertContentEquals(booleanArrayOf(true, true, true, true), duration.inputs.getValue("ctx_mask").bools)
        assertContentEquals(longArrayOf(1, 192), duration.inputs.getValue("spk").shape)
        assertEquals(0.75f, duration.inputs.getValue("spk").floats!![0])
        assertEquals(listOf("log_seconds"), duration.outputs)
    }

    @Test
    fun `a lite sampling runs the voice alone for four steps with the step size of four`() = runTest {
        val runtime = FakeRuntime(seconds = 2.0)
        val model = assertNotNull(open(runtime, sampling = VieneuModel.Sampling(steps = 4, guidance = null)))
        runtime.calls.clear()
        model.synthesize("a.", "Adam")
        val estimates = runtime.calls.filter { it.graph == "vector_estimator" }
        assertEquals(4, estimates.size)
        estimates.forEachIndexed { step, call ->
            assertEquals(step / 4f, call.inputs.getValue("t").floats!![0])
            assertContentEquals(longArrayOf(1, 4, 256), call.inputs.getValue("ctx").shape)
        }
    }

    @Test
    fun `each euler step runs the voice and then the unconditional context`() = runTest {
        val runtime = FakeRuntime(seconds = 2.0)
        val model = assertNotNull(open(runtime))
        runtime.calls.clear()
        model.synthesize("a.", "Adam")
        val estimates = runtime.calls.filter { it.graph == "vector_estimator" }
        assertEquals(32, estimates.size)
        // 2.0 s at 15.625 frames per second is 31.25, so 31 frames.
        estimates.forEach { assertContentEquals(longArrayOf(1, 144, 31), it.inputs.getValue("x").shape) }
        estimates.forEachIndexed { index, call ->
            val step = index / 2
            val t = call.inputs.getValue("t")
            assertContentEquals(longArrayOf(1), t.shape)
            assertEquals(step / 16f, t.floats!![0])
            assertEquals(listOf("v"), call.outputs)
            if (index % 2 == 0) {
                assertContentEquals(longArrayOf(1, 4, 256), call.inputs.getValue("ctx").shape)
                assertEquals(0.25f, call.inputs.getValue("spk").floats!![0])
                assertEquals(0.5f, call.inputs.getValue("style").floats!![0])
            } else {
                assertContentEquals(longArrayOf(1, 2, 256), call.inputs.getValue("ctx").shape)
                assertContentEquals(booleanArrayOf(true, true), call.inputs.getValue("ctx_mask").bools)
                assertContentEquals(nullSpk, call.inputs.getValue("spk").floats)
                assertContentEquals(nullStyle, call.inputs.getValue("style").floats)
            }
        }
    }

    @Test
    fun `the number of latent frames follows the predicted duration with a floor of 2 and a cap of 15 seconds`() =
        runTest {
            suspend fun frames(seconds: Double): Long {
                val runtime = FakeRuntime(seconds)
                assertNotNull(open(runtime)).synthesize("a.", "Adam")
                return runtime.calls.first { it.graph == "codec_decoder" }.inputs.getValue("x").shape[2]
            }
            assertEquals(31, frames(2.0))
            assertEquals(2, frames(0.01))
            // 15 s * 15.625 = 234.375.
            assertEquals(234, frames(60.0))
            assertEquals(234, frames(15.0))
        }

    @Test
    fun `the start noise is standard normal and comes from the injected random`() = runTest {
        suspend fun noise(seed: Int): FloatArray {
            val runtime = FakeRuntime()
            assertNotNull(open(runtime, random = Random(seed))).synthesize("a.", "Adam")
            return runtime.calls.first { it.graph == "codec_decoder" }.inputs.getValue("x").floats!!
        }
        val x = noise(7)
        assertEquals(144 * 31, x.size)
        val mean = x.average()
        val deviation = sqrt(x.sumOf { (it - mean) * (it - mean) } / x.size)
        assertTrue(mean in -0.1..0.1, "mean $mean")
        assertTrue(deviation in 0.9..1.1, "deviation $deviation")
        assertContentEquals(x, noise(7))
        assertTrue(!x.contentEquals(noise(8)))
    }

    @Test
    fun `the samples are clipped to full scale at 24 kHz`() = runTest {
        val samples = assertNotNull(open(FakeRuntime(seconds = 2.0))).synthesize("a.", "Adam")
        assertEquals(31 * SAMPLES_PER_FRAME, samples.size)
        assertTrue(samples.all { it in -1f..1f })
        assertEquals(1f, samples[samples.size / 2])
    }

    @Test
    fun `two chunks are joined with the pause of their boundary`() = runTest {
        val sentence = "a ".repeat(49) + "a."
        val text = "$sentence $sentence"
        val chunks = VieneuFrontEnd(VieneuVocabFixture, FakeG2p()).ids(text)
        assertEquals(2, chunks.size)
        val runtime = FakeRuntime(seconds = 2.0)
        val samples = assertNotNull(open(runtime)).synthesize(text, "Adam")
        assertEquals(2, runtime.calls.count { it.graph == "codec_decoder" })
        val one = 31 * SAMPLES_PER_FRAME
        // The 10 ms windows (240 samples) of the edge measure leave the last `one % 240` samples as "tail", as in Python.
        val pad = (VieneuAudio.pauseSeconds(chunks[0].gapAfter) * 24000).toInt() - one % 240
        assertEquals(one + pad + one, samples.size)
        assertTrue((one until one + pad).all { samples[it] == 0f })
    }

    @Test
    fun `an empty text gives no samples`() = runTest {
        assertEquals(0, assertNotNull(open(FakeRuntime())).synthesize("", "Adam").size)
    }

    @Test
    fun `a duration that is not a finite number fails instead of being clamped`() = runTest {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            val model = assertNotNull(open(FakeRuntime(seconds = bad)))
            val failure = runCatching { model.synthesize("a.", "Adam") }.exceptionOrNull()
            assertTrue(failure is IllegalStateException && "duration predictor" in failure.message.orEmpty())
        }
    }

    @Test
    fun `an unknown speaker falls back to the default preset`() = runTest {
        val runtime = FakeRuntime()
        val model = assertNotNull(open(runtime))
        runtime.calls.clear()
        model.synthesize("a.", "nobody")
        assertEquals(0.75f, runtime.calls.first { it.graph == "duration_predictor" }.inputs.getValue("spk").floats!![0])
    }

    @Test
    fun `a library that does not open gives no model and loads no graph`() = runTest {
        val runtime = FakeRuntime()
        assertNull(VieneuModel.open("/pack", runtime, NoG2pLoader, { pack.getValue(it) }, Random(1)))
        assertNull(open(runtime, loader = FakeLoader(null)))
        assertEquals(emptyList(), runtime.calls)
    }

    @Test
    fun `a graph that fails to load closes what was opened`() = runTest {
        val runtime = FakeRuntime().apply { failOn = "codec_decoder" }
        val g2p = FakeG2p()
        assertNull(open(runtime, g2p))
        assertEquals(listOf("text_encoder", "duration_predictor", "vector_estimator"), runtime.closed)
        assertTrue(g2p.closed)
    }

    @Test
    fun `a missing pack file gives no model`() = runTest {
        val g2p = FakeG2p()
        val files = pack - "voices_v3_nano.json"
        assertNull(VieneuModel.open("/pack", FakeRuntime(), FakeLoader(g2p), { files.getValue(it) }, Random(1)))
        assertTrue(g2p.closed)
    }

    @Test
    fun `close releases the graphs and the library`() = runTest {
        val runtime = FakeRuntime()
        val g2p = FakeG2p()
        assertNotNull(open(runtime, g2p)).close()
        assertEquals(4, runtime.closed.size)
        assertTrue(g2p.closed)
    }

    private companion object {
        // 24000 Hz / 15.625 frames per second.
        const val SAMPLES_PER_FRAME = 1536
    }
}
