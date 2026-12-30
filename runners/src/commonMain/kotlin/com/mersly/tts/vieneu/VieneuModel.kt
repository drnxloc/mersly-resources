package com.mersly.tts.vieneu

import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.NpzReader
import com.mersly.tts.Tensor
import com.mersly.tts.VoiceModel
import com.mersly.tts.PackFileReader
import com.mersly.tts.zerotts.ZeroTtsModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * VieNeu-TTS v3 Nano (pnnbao-ump/VieNeu-TTS-v3-Nano, Apache-2.0): text to 24 kHz mono samples through four ONNX graphs,
 * in the order of `OnnxV3NanoEngine.infer` (`vieneu` 3.8.3, `v3nano.py:249-280`, design D16): per chunk `text_encoder`,
 * `duration_predictor`, 16 Euler steps of `vector_estimator` with classifier-free guidance (the voice and the
 * unconditional context), then `codec_decoder`. The text side is [VieneuFrontEnd] over the native sea-g2p. The start
 * noise comes from [random], so two runs differ; the graphs are deterministic.
 */
class VieneuModel private constructor(
    private val frontEnd: VieneuFrontEnd,
    private val g2p: G2pEngine,
    private val graphs: Graphs,
    private val voices: VieneuVoices,
    private val unconditional: Unconditional,
    private val config: Config,
    private val random: Random,
    private val sampling: Sampling
) : VoiceModel {
    /**
     * How the estimator is stepped. The pinned pack takes [Default]: 16 steps with classifier-free [guidance]. A
     * distilled export takes fewer steps and a null [guidance], which skips the unconditional pass of every step.
     */
    class Sampling(val steps: Int, val guidance: Float?) {
        companion object {
            val Default = Sampling(steps = 16, guidance = 3.0f)
        }
    }

    class Graphs(
        val textEncoder: ModelSession,
        val durations: ModelSession,
        val estimator: ModelSession,
        val codec: ModelSession
    ) {
        fun close() = listOf(textEncoder, durations, estimator, codec).forEach { it.close() }
    }

    class Config(val pad: Int, val framesPerSecond: Double, val sampleRate: Int)

    /** The voice-independent side of the guidance, computed once per open (`v3nano.py:115-117`). */
    class Unconditional(val speaker: Tensor, val style: Tensor, val context: Tensor, val mask: Tensor)

    override val sampleRate: Int = config.sampleRate
    override val speakers: List<String> = voices.names

    override fun close() {
        graphs.close()
        g2p.close()
    }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val voice = voices[speaker]
        val chunks = frontEnd.ids(text)
        // Text that normalises to nothing has nothing to say: an empty wave is the deliberate answer, not a failure.
        if (chunks.isEmpty()) return FloatArray(0)
        val waves = chunks.map { infer(it.ids, voice) }
        return VieneuAudio.join(waves, chunks.map { VieneuAudio.pauseSeconds(it.gapAfter) }, sampleRate)
    }

    // One chunk of phoneme ids to a trimmed wave (`OnnxV3NanoEngine.infer`, speed 1: the player applies speed).
    private suspend fun infer(ids: LongArray, voice: VieneuVoice): FloatArray {
        val speaker = Tensor(longArrayOf(1, VieneuVoices.SPEAKER_SIZE.toLong()), floats = voice.speaker)
        val style = Tensor(longArrayOf(1, STYLE_ROWS, STYLE_COLUMNS), floats = voice.style)
        val length = ids.size.toLong()
        val context = graphs.textEncoder.run(
            mapOf("ids" to Tensor(longArrayOf(1, length), longs = ids), "style" to style),
            listOf("ctx")
        ).getValue("ctx")
        val mask = Tensor(longArrayOf(1, length), bools = BooleanArray(ids.size) { ids[it] != config.pad.toLong() })
        val seconds = durationSeconds(context, mask, speaker)
        val frames = max(MIN_FRAMES, round(seconds * config.framesPerSecond).toInt())
        val x = noise(LATENT_CHANNELS * frames)
        val shape = longArrayOf(1, LATENT_CHANNELS.toLong(), frames.toLong())
        val steps = sampling.steps
        val guidance = sampling.guidance
        for (step in 0 until steps) {
            val t = Tensor(longArrayOf(1), floats = floatArrayOf(step / steps.toFloat()))
            val conditional = estimate(Tensor(shape, floats = x), t, context, mask, speaker, style)
            val delta = 1f / steps
            if (guidance == null) {
                for (i in x.indices) x[i] += delta * conditional[i]
            } else {
                val free = estimate(
                    Tensor(shape, floats = x), t, unconditional.context, unconditional.mask,
                    unconditional.speaker, unconditional.style
                )
                for (i in x.indices) x[i] += delta * (free[i] + guidance * (conditional[i] - free[i]))
            }
        }
        val wav = graphs.codec.run(mapOf("x" to Tensor(shape, floats = x)), listOf("wav")).getValue("wav").floats
        val samples = checkNotNull(wav) { "codec output is not float" }
        return VieneuAudio.trimAndFade(FloatArray(samples.size) { samples[it].coerceIn(-1f, 1f) }, sampleRate)
    }

    private suspend fun durationSeconds(context: Tensor, mask: Tensor, speaker: Tensor): Double {
        val logSeconds = graphs.durations.run(
            mapOf("ctx" to context, "ctx_mask" to mask, "spk" to speaker),
            listOf("log_seconds")
        ).getValue("log_seconds").floats!![0]
        // exp() and the clamp below would hide a NaN or an infinity as a plausible length, so fail on it here.
        check(logSeconds.isFinite()) { "duration predictor returned $logSeconds" }
        return min(exp(logSeconds.toDouble()), MAX_CHUNK_SECONDS)
    }

    private suspend fun estimate(
        x: Tensor,
        t: Tensor,
        context: Tensor,
        mask: Tensor,
        speaker: Tensor,
        style: Tensor
    ): FloatArray = checkNotNull(
        graphs.estimator.run(
            mapOf("x" to x, "t" to t, "ctx" to context, "ctx_mask" to mask, "spk" to speaker, "style" to style),
            listOf("v")
        ).getValue("v").floats
    ) { "vector estimator output is not float" }

    // Standard normal samples by the Box-Muller transform.
    private fun noise(count: Int): FloatArray {
        val out = FloatArray(count)
        var i = 0
        while (i < count) {
            val radius = sqrt(-2.0 * ln(1.0 - random.nextDouble()))
            val angle = 2.0 * PI * random.nextDouble()
            out[i++] = (radius * cos(angle)).toFloat()
            if (i < count) out[i++] = (radius * sin(angle)).toFloat()
        }
        return out
    }

    companion object {
        private const val DICTIONARY = "sea_g2p_vi_en.bin"
        private const val LATENT_CHANNELS = 144
        private const val STYLE_ROWS = 50L
        private const val STYLE_COLUMNS = 256L
        private const val MIN_FRAMES = 2
        private const val MAX_CHUNK_SECONDS = 15.0

        /** Lists preset voice names from `voices_v3_nano.json` without opening g2p or any ONNX session. */
        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<String>? = try {
            VieneuVoices.parseNames(reader.read("voices_v3_nano.json").decodeToString())
        } catch (_: Exception) {
            null
        }

        /**
         * Opens the pack in [directory]: the dictionary through [g2p], `config.json`, `voices_v3_nano.json`,
         * `constants.npz` and the four graphs. Returns null when the library does not open, a file is missing, or a
         * graph does not load; what was opened is closed again.
         */
        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            g2p: G2pLoader,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            random: Random = Random.Default,
            sampling: Sampling = Sampling.Default
        ): VieneuModel? {
            val engine = g2p.open("$directory/$DICTIONARY") ?: return null
            val sessions = mutableListOf<ModelSession>()
            return try {
                val configJson = reader.read("config.json").decodeToString()
                val vocab = VieneuVocab.parse(configJson)
                val config = readConfig(configJson)
                val voices = VieneuVoices.parse(reader.read("voices_v3_nano.json").decodeToString())
                val constants = reader.read("constants.npz")
                val speaker = ZeroTtsModel.parseNpy(NpzReader.entry(constants, "null_spk"), VieneuVoices.SPEAKER_SIZE)
                val style = ZeroTtsModel.parseNpy(NpzReader.entry(constants, "null_style"), VieneuVoices.STYLE_SIZE)
                suspend fun session(path: String) = runtime.open("$directory/$path").also { sessions.add(it) }
                val graphs = Graphs(
                    session("text_encoder.onnx"),
                    session("duration_predictor.onnx"),
                    session("vector_estimator.onnx"),
                    session("codec_decoder.onnx")
                )
                val nullStyle = Tensor(longArrayOf(1, STYLE_ROWS, STYLE_COLUMNS), floats = style)
                val nullIds = longArrayOf(vocab.bos.toLong(), vocab.eos.toLong())
                val nullContext = graphs.textEncoder.run(
                    mapOf("ids" to Tensor(longArrayOf(1, 2), longs = nullIds), "style" to nullStyle),
                    listOf("ctx")
                ).getValue("ctx")
                val unconditional = Unconditional(
                    Tensor(longArrayOf(1, VieneuVoices.SPEAKER_SIZE.toLong()), floats = speaker),
                    nullStyle,
                    nullContext,
                    Tensor(longArrayOf(1, 2), bools = BooleanArray(2) { nullIds[it] != config.pad.toLong() })
                )
                VieneuModel(VieneuFrontEnd(vocab, engine), engine, graphs, voices, unconditional, config, random, sampling)
            } catch (cancelled: CancellationException) {
                sessions.forEach { it.close() }
                engine.close()
                throw cancelled
            } catch (_: Exception) {
                sessions.forEach { it.close() }
                engine.close()
                null
            }
        }

        private fun readConfig(json: String): Config {
            val root = Json.parseToJsonElement(json).jsonObject
            return Config(
                pad = root.getValue("pad_id").jsonPrimitive.int,
                framesPerSecond = root.getValue("flow_fps").jsonPrimitive.double,
                sampleRate = root.getValue("sample_rate").jsonPrimitive.int
            )
        }
    }
}
