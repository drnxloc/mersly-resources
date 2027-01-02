package com.mersly.tts.zerotts

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZeroTtsModelTest {
    private class Call(val graph: String, val inputs: Map<String, Tensor>, val outputs: List<String>)

    /** Scripts the four graphs: `<eoa>` is reported when the frame decode of a segment runs for the [eoaAt]-th time. */
    private class FakeRuntime(private val eoaAt: Int?) : ModelRuntime {
        val calls = mutableListOf<Call>()
        val closed = mutableListOf<String>()
        var failOn: String? = null
        private var frameCalls = 0

        override fun available() = true

        override suspend fun open(path: String): ModelSession {
            check(path != failOn) { "cannot load $path" }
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
                frameCalls = 0
                val length = inputs.getValue("text_ids").shape[1]
                mapOf(
                    "text_valid" to Tensor(longArrayOf(1, length), bools = BooleanArray(length.toInt()) { true }),
                    "soa_embed" to Tensor(longArrayOf(1, 1, D), floats = FloatArray(DI) { 0.5f }),
                    "cross_kv" to Tensor(longArrayOf(9, 2, 1, 12, length, 64), floats = FloatArray(0))
                )
            }
            "prefix_step" -> {
                val steps = inputs.getValue("external_embed").shape[1].toInt()
                mapOf(
                    "hidden" to
                        Tensor(longArrayOf(1, steps.toLong(), D), floats = FloatArray(steps * DI) { it.toFloat() }),
                    "new_packed_kv" to Tensor(longArrayOf(9, 2, 1, 12, 1, 64), floats = FloatArray(0)),
                    "full_valid" to Tensor(longArrayOf(1, 1), bools = booleanArrayOf(true))
                )
            }
            "local_frame_decode" -> {
                frameCalls++
                mapOf(
                    "is_eoa" to Tensor(longArrayOf(1), ints = intArrayOf(if (frameCalls == eoaAt) 1 else 0)),
                    "codes" to Tensor(longArrayOf(1, 16), ints = IntArray(16) { (frameCalls * 16 + it) % 1024 })
                )
            }
            else -> {
                val frames = inputs.getValue("audio_code_lengths").ints!![0]
                val length = frames * SAMPLES_PER_FRAME
                val audio = FloatArray(2 * (length + 10)) { if (it < length + 10) 1f else 3f }
                mapOf(
                    "audio" to Tensor(longArrayOf(1, 2, length + 10L), floats = audio),
                    "audio_lengths" to Tensor(longArrayOf(1), ints = intArrayOf(length))
                )
            }
        }
    }

    private fun bytes(floats: FloatArray): ByteArray = ByteArray(floats.size * 4).also { out ->
        floats.forEachIndexed { i, f ->
            val bits = f.toBits()
            for (b in 0 until 4) out[i * 4 + b] = (bits shr (8 * b)).toByte()
        }
    }

    private fun npy(floats: FloatArray): ByteArray {
        val dict = "{'descr': '<f4', 'fortran_order': False, 'shape': (1, 10, 768), }"
        val header = dict.padEnd(117) + "\n"
        return byteArrayOf(0x93.toByte()) + "NUMPY".encodeToByteArray() + byteArrayOf(1, 0, header.length.toByte(), 0) +
            header.encodeToByteArray() + bytes(floats)
    }

    private val voiceA = FloatArray(10 * DI) { 0.25f }
    private val voiceNull = FloatArray(10 * DI) { -1f }
    private val pack = mapOf(
        "config.json" to """{"n_layers":9,"n_heads":12,"d_model":768,"num_codebooks":16,"codebook_size":1024,
            |"n_voice_queries":10,"sample_rate":48000}""".trimMargin().encodeToByteArray(),
        "abbreviations.txt" to ByteArray(0),
        "tokenizer.json" to TinyTokenizer.json.encodeToByteArray(),
        "voices/index.json" to """{"voices":[{"name":"a"},{"name":"b"}]}""".encodeToByteArray(),
        "voices/a/voice.bin" to bytes(voiceA),
        "voices/b/voice.bin" to bytes(FloatArray(10 * DI) { 0.75f }),
        "null_voice_emb.npy" to npy(voiceNull)
    )

    private suspend fun open(runtime: FakeRuntime, random: Random = Random(1), files: Map<String, ByteArray> = pack) =
        ZeroTtsModel.open(runtime, "/pack", { it }, { files.getValue(it) }, random)

    @Test
    fun `the pack lists its voices and speaks at 48 kHz`() = runTest {
        val model = assertNotNull(open(FakeRuntime(eoaAt = 5)))
        assertEquals(listOf("A", "B"), model.speakers)
        assertEquals(48000, model.sampleRate)
    }

    @Test
    fun `the graphs run in the reference order with its input names and types and shapes`() = runTest {
        val runtime = FakeRuntime(eoaAt = 5)
        val samples = assertNotNull(open(runtime)).synthesize("a.", "a")

        // text_encoder, prefix_step (cold start), then frame decode and prefix_step per frame, then the codec.
        val order = runtime.calls.map { it.graph }
        assertEquals("text_encoder", order[0])
        assertEquals("prefix_step", order[1])
        assertEquals(listOf("local_frame_decode", "prefix_step"), order.subList(2, 4))
        assertEquals("moss_audio_tokenizer_decode_full", order.last())

        val encoder = runtime.calls[0]
        val ids = assertNotNull(encoder.inputs.getValue("text_ids").longs)
        assertContentEquals(longArrayOf(1, TinyTokenizer.id("a").toLong(), TinyTokenizer.id(".").toLong(), 2), ids)
        assertContentEquals(longArrayOf(1, ids.size.toLong()), encoder.inputs.getValue("text_ids").shape)
        assertContentEquals(longArrayOf(ids.size.toLong()), encoder.inputs.getValue("txt_lengths").longs)
        assertEquals(listOf("text_valid", "soa_embed", "cross_kv"), encoder.outputs)

        val prefix = runtime.calls[1].inputs
        assertContentEquals(longArrayOf(1, 11, D), prefix.getValue("external_embed").shape)
        assertEquals(0.25f, prefix.getValue("external_embed").floats!![0])
        assertEquals(0.5f, prefix.getValue("external_embed").floats!![10 * DI])
        assertTrue(prefix.getValue("use_external_embed").bools!!.all { it })
        assertContentEquals(LongArray(11 * 16), prefix.getValue("frame_codes").longs)
        assertContentEquals(LongArray(11) { it.toLong() }, prefix.getValue("new_pos").longs)
        assertContentEquals(BooleanArray(11) { it < 10 }, prefix.getValue("new_bidirectional").bools)
        assertContentEquals(longArrayOf(9, 2, 1, 12, 0, 64), prefix.getValue("packed_kv").shape)
        assertContentEquals(longArrayOf(1, 0), prefix.getValue("past_valid").shape)

        val frame = runtime.calls[2].inputs
        assertContentEquals(longArrayOf(1, D), frame.getValue("global_hidden").shape)
        assertEquals(10 * DI.toFloat(), frame.getValue("global_hidden").floats!![0])
        assertContentEquals(longArrayOf(50), frame.getValue("text_topk").longs)
        assertContentEquals(longArrayOf(25), frame.getValue("audio_topk").longs)
        assertContentEquals(floatArrayOf(0.8f), frame.getValue("audio_temperature").floats)
        assertContentEquals(floatArrayOf(0.95f), frame.getValue("audio_topp").floats)
        assertContentEquals(floatArrayOf(1.2f), frame.getValue("audio_repetition_penalty").floats)
        assertContentEquals(floatArrayOf(1f), frame.getValue("cfg_scale").floats)
        assertContentEquals(longArrayOf(1, 16, 1024), frame.getValue("seen_mask").shape)

        val step = runtime.calls[3].inputs
        assertContentEquals(longArrayOf(1, 1, D), step.getValue("external_embed").shape)
        assertContentEquals(booleanArrayOf(false), step.getValue("use_external_embed").bools)
        assertContentEquals(LongArray(16) { 16L + it }, step.getValue("frame_codes").longs)
        assertContentEquals(longArrayOf(11), step.getValue("new_pos").longs)
        assertContentEquals(booleanArrayOf(false), step.getValue("new_bidirectional").bools)

        val codec = runtime.calls.last().inputs
        assertContentEquals(longArrayOf(1, 5, 16), codec.getValue("audio_codes").shape)
        assertContentEquals(intArrayOf(5), codec.getValue("audio_code_lengths").ints)
        assertEquals(5 * SAMPLES_PER_FRAME, samples.size)
        // The two channels (1 and 3) are averaged.
        assertTrue(samples.all { it == 2f })
    }

    @Test
    fun `eoa is forbidden for the first four frames and the tail and one extra frame is kept`() = runTest {
        val runtime = FakeRuntime(eoaAt = 7)
        assertNotNull(open(runtime)).synthesize("a.", "a")
        val frames = runtime.calls.filter { it.graph == "local_frame_decode" }
        assertEquals(7, frames.size)
        assertEquals(
            listOf(true, true, true, true, false, false, false),
            frames.map { it.inputs.getValue("forbid_eoa").bools!![0] }
        )
        // The frame that reported eoa is kept as the tail: 7 frames reach the codec, 6 steps ran after the prefix.
        assertEquals(7, runtime.calls.last().inputs.getValue("audio_code_lengths").ints!![0])
        assertEquals(1 + 6, runtime.calls.count { it.graph == "prefix_step" })
    }

    @Test
    fun `seen codes accumulate across frames`() = runTest {
        val runtime = FakeRuntime(eoaAt = 5)
        assertNotNull(open(runtime)).synthesize("a.", "a")
        val masks = runtime.calls.filter { it.graph == "local_frame_decode" }
            .map { it.inputs.getValue("seen_mask").bools!!.count { seen -> seen } }
        assertEquals(listOf(0, 16, 32, 48, 64), masks)
    }

    @Test
    fun `a run that never reports eoa stops at 1500 frames`() = runTest {
        val runtime = FakeRuntime(eoaAt = null)
        val samples = assertNotNull(open(runtime)).synthesize("a.", "a")
        assertEquals(1501, runtime.calls.count { it.graph == "local_frame_decode" })
        assertEquals(1500 * SAMPLES_PER_FRAME, samples.size)
    }

    @Test
    fun `random draws come from the injected source in the unit interval`() = runTest {
        val runtime = FakeRuntime(eoaAt = 5)
        assertNotNull(open(runtime, Random(42))).synthesize("a.", "a")
        val expected = Random(42)
        for (call in runtime.calls.filter { it.graph == "local_frame_decode" }) {
            val control = call.inputs.getValue("ctrl_random_u").floats!!
            val audio = call.inputs.getValue("audio_random_u").floats!!
            assertEquals(expected.nextFloat(), control[0])
            assertContentEquals(FloatArray(16) { expected.nextFloat() }, audio)
            assertTrue((control.toList() + audio.toList()).all { it >= 0f && it < 1f })
            assertContentEquals(longArrayOf(1, 16), call.inputs.getValue("audio_random_u").shape)
        }
    }

    @Test
    fun `a chunk of long text is followed by 0_15 seconds of silence and the next chunk`() = runTest {
        val runtime = FakeRuntime(eoaAt = 5)
        val text = "an ".repeat(49) + "an. " + "and ".repeat(36) + "and."
        val samples = assertNotNull(open(runtime)).synthesize(text, "a")
        assertEquals(2, runtime.calls.count { it.graph == "text_encoder" })
        assertEquals(2 * 5 * SAMPLES_PER_FRAME + 7200, samples.size)
        assertEquals(0f, samples[5 * SAMPLES_PER_FRAME + 100])
    }

    @Test
    fun `reads display_name and preserves legacy slug lookup`() = runTest {
        val files = pack.toMutableMap()
        files["voices/index.json"] = """{"voices":[{"name":"maichi","display_name":"mai chi"},{"name":"b"}]}""".encodeToByteArray()
        files["voices/maichi/voice.bin"] = bytes(voiceA)
        val runtime = FakeRuntime(eoaAt = 5)
        val model = assertNotNull(open(runtime, files = files))
        assertEquals(listOf("Mai Chi", "B"), model.speakers)
        val wav = model.synthesize("a.", "maichi")
        assertTrue(wav.isNotEmpty())
        assertEquals(0.25f, runtime.calls[1].inputs.getValue("external_embed").floats!![0])
    }

    @Test
    fun `an unknown speaker falls back to the unconditional voice`() = runTest {
        val runtime = FakeRuntime(eoaAt = 5)
        assertNotNull(open(runtime)).synthesize("a.", "nobody")
        assertEquals(-1f, runtime.calls[1].inputs.getValue("external_embed").floats!![0])
    }

    @Test
    fun `text with nothing to say produces no samples and runs no graph`() = runTest {
        val runtime = FakeRuntime(eoaAt = 5)
        assertEquals(0, assertNotNull(open(runtime)).synthesize("  ", "a").size)
        assertTrue(runtime.calls.isEmpty())
    }

    @Test
    fun `a pack with a missing file or a graph that does not load opens as null and closes its graphs`() = runTest {
        assertNull(open(FakeRuntime(eoaAt = 5), files = pack - "tokenizer.json"))
        val runtime = FakeRuntime(eoaAt = 5).apply { failOn = "/pack/onnx/codec/moss_audio_tokenizer_decode_full.onnx" }
        assertNull(open(runtime))
        assertEquals(listOf("text_encoder", "prefix_step", "local_frame_decode"), runtime.closed)
    }

    private companion object {
        const val D = 768L
        const val DI = 768
        const val SAMPLES_PER_FRAME = 3840
    }
}
