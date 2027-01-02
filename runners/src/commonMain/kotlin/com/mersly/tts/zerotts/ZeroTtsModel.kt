package com.mersly.tts.zerotts

import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.VietnameseVoiceNames
import com.mersly.tts.Tensor
import com.mersly.tts.VoiceModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/** The text side of the model: normalise, then tokenise. Its output is what `ZeroTtsFixtures` records. */
class ZeroTtsFrontEnd(private val normalizer: ViNormalizer, private val tokenizer: BpeTokenizer) {
    fun normalize(text: String): String = normalizer.normalize(text)

    /** `tokenizer(normalize_vi_text(text))` of the reference code, before chunking. */
    fun ids(text: String): List<Int> = tokenizer.ids(normalizer.normalize(text))

    /** The ids of one chunk of text that was normalised as a whole before it was chunked. */
    fun tokenize(segment: String): List<Int> = tokenizer.ids(segment)
}

/**
 * ZeroTTS (zeroweight-ai/ZeroTTS, MIT): text to 48 kHz mono samples through four ONNX graphs, in the order of
 * `synthesizer.py` at commit 319c3e07 (design D16): `text_encoder` once per chunk, `prefix_step` over
 * `[voice | soa]`, then per frame `local_frame_decode` and `prefix_step`, and finally the codec decode. Sampling is
 * fused into `local_frame_decode`; the random numbers it needs come from [random], so two runs differ.
 */
class ZeroTtsModel private constructor(
    private val frontEnd: ZeroTtsFrontEnd,
    private val graphs: Graphs,
    private val config: Config,
    private val voices: Map<String, FloatArray>,
    private val legacyAliases: Map<String, String>,
    private val nullVoice: FloatArray,
    private val random: Random
) : VoiceModel {
    class Graphs(
        val textEncoder: ModelSession,
        val prefixStep: ModelSession,
        val frameDecode: ModelSession,
        val codec: ModelSession
    ) {
        fun close() = listOf(textEncoder, prefixStep, frameDecode, codec).forEach { it.close() }
    }

    class Config(
        val layers: Int,
        val heads: Int,
        val dModel: Int,
        val codebooks: Int,
        val codebookSize: Int,
        val voiceQueries: Int,
        val sampleRate: Int
    ) {
        val headSize = dModel / heads
    }

    override val sampleRate: Int = config.sampleRate
    override val speakers: List<String> = voices.keys.toList()
    private val voicesByAlias: Map<String, FloatArray> = buildMap {
        putAll(voices)
        for ((slug, display) in legacyAliases) {
            voices[display]?.let { vec ->
                put(slug, vec)
                put(slug.lowercase(), vec)
            }
        }
    }

    override fun close() = graphs.close()

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val voice = voicesByAlias[speaker] ?: voicesByAlias[speaker.lowercase()] ?: voices[speaker] ?: nullVoice
        val normalized = frontEnd.normalize(text)
        val segments = ZeroTtsChunker.chunk(ZeroTtsChunker.normalizePunctuation(normalized))
            .map { ZeroTtsChunker.cleanSegment(it) }
            .filter { it.isNotEmpty() }
        // Text with nothing to say (only symbols, say) gives an empty wave on purpose, not a failure.
        if (segments.isEmpty()) return FloatArray(0)
        val parts = segments.map { synthesizeSegment(it, voice) }.filter { it.isNotEmpty() }
        return join(parts)
    }

    // concat_with_silence: 0.15 s of silence between chunks, empty chunks dropped.
    private fun join(parts: List<FloatArray>): FloatArray {
        val gap = (GAP_SECONDS * config.sampleRate).toInt()
        val out = FloatArray(parts.sumOf { it.size } + gap * maxOf(0, parts.size - 1))
        var at = 0
        parts.forEachIndexed { index, part ->
            if (index > 0) at += gap
            part.copyInto(out, at)
            at += part.size
        }
        return out
    }

    private suspend fun synthesizeSegment(segment: String, voice: FloatArray): FloatArray {
        val ids = frontEnd.tokenize(segment).map { it.toLong() }.toLongArray()
        val encoded = graphs.textEncoder.run(
            mapOf(
                "text_ids" to Tensor(longArrayOf(1, ids.size.toLong()), longs = ids),
                "txt_lengths" to Tensor(longArrayOf(1), longs = longArrayOf(ids.size.toLong()))
            ),
            listOf("text_valid", "soa_embed", "cross_kv")
        )
        val text = Text(encoded.getValue("soa_embed"), encoded.getValue("cross_kv"), encoded.getValue("text_valid"))
        val frames = generateFrames(text, voice)
        return if (frames.isEmpty()) FloatArray(0) else decode(frames)
    }

    // What the text encoder produced for one chunk: the `<soa>` embedding and the cross-attention inputs.
    private class Text(val soa: Tensor, val crossKv: Tensor, val valid: Tensor)

    private class Cache(var hidden: FloatArray, var kv: Tensor, var valid: Tensor)

    // The frame loop of `_generate_frames`: <eoa> is forbidden for the first min_frames and during the tail.
    private suspend fun generateFrames(text: Text, voice: FloatArray): List<IntArray> {
        val cache = prefix(text, voice)
        val seen = BooleanArray(config.codebooks * config.codebookSize)
        val frames = mutableListOf<IntArray>()
        val voiceRows = voice.size / config.dModel
        var t = 0
        var tailLeft: Int? = null
        var running = true
        while (running) {
            val (isEoa, codes) = decodeFrame(cache.hidden, forbidEoa = t < MIN_FRAMES || tailLeft != null, seen)
            if (tailLeft == null && isEoa) tailLeft = EOA_EXTRA_FRAMES
            if ((tailLeft != null && tailLeft <= 0) || t >= MAX_FRAMES) {
                running = false
            } else {
                frames.add(codes)
                tailLeft = tailLeft?.minus(1)
                running = tailLeft == null || tailLeft > 0
                if (running) step(cache, codes, voiceRows + 1 + t, text)
                t++
            }
        }
        return frames
    }

    // Cold start: the [voice | soa] prefix through prefix_step from an empty cache.
    private suspend fun prefix(text: Text, voice: FloatArray): Cache {
        val d = config.dModel
        val voiceRows = voice.size / d
        val total = voiceRows + 1
        val external = voice + checkNotNull(text.soa.floats) { "soa_embed is not float" }
        val out = graphs.prefixStep.run(
            mapOf(
                "external_embed" to Tensor(longArrayOf(1, total.toLong(), d.toLong()), floats = external),
                "use_external_embed" to Tensor(longArrayOf(1, total.toLong()), bools = BooleanArray(total) { true }),
                "frame_codes" to Tensor(
                    longArrayOf(1, total.toLong(), config.codebooks.toLong()),
                    longs = LongArray(total * config.codebooks)
                ),
                "new_pos" to Tensor(longArrayOf(1, total.toLong()), longs = LongArray(total) { it.toLong() }),
                "new_valid" to Tensor(longArrayOf(1, total.toLong()), bools = BooleanArray(total) { true }),
                "packed_kv" to Tensor(
                    longArrayOf(config.layers.toLong(), 2, 1, config.heads.toLong(), 0, config.headSize.toLong()),
                    floats = FloatArray(0)
                ),
                "new_bidirectional" to
                    Tensor(longArrayOf(1, total.toLong()), bools = BooleanArray(total) { it < voiceRows }),
                "past_valid" to Tensor(longArrayOf(1, 0), bools = BooleanArray(0)),
                "cross_kv" to text.crossKv,
                "text_valid" to text.valid
            ),
            PREFIX_OUTPUTS
        )
        return Cache(lastRow(out.getValue("hidden")), out.getValue("new_packed_kv"), out.getValue("full_valid"))
    }

    // One frame of the global transformer: T=1, the position follows the voice rows and <soa>.
    private suspend fun step(cache: Cache, codes: IntArray, position: Int, text: Text) {
        val out = graphs.prefixStep.run(
            mapOf(
                "external_embed" to
                    Tensor(longArrayOf(1, 1, config.dModel.toLong()), floats = FloatArray(config.dModel)),
                "use_external_embed" to Tensor(longArrayOf(1, 1), bools = booleanArrayOf(false)),
                "frame_codes" to Tensor(
                    longArrayOf(1, 1, config.codebooks.toLong()),
                    longs = LongArray(codes.size) { codes[it].toLong() }
                ),
                "new_pos" to Tensor(longArrayOf(1, 1), longs = longArrayOf(position.toLong())),
                "new_valid" to Tensor(longArrayOf(1, 1), bools = booleanArrayOf(true)),
                "packed_kv" to cache.kv,
                "past_valid" to cache.valid,
                "cross_kv" to text.crossKv,
                "new_bidirectional" to Tensor(longArrayOf(1, 1), bools = booleanArrayOf(false)),
                "text_valid" to text.valid
            ),
            PREFIX_OUTPUTS
        )
        cache.hidden = lastRow(out.getValue("hidden"))
        cache.kv = out.getValue("new_packed_kv")
        cache.valid = out.getValue("full_valid")
    }

    // One call to the fused graph: the control channel and all codebooks, sampling included.
    private suspend fun decodeFrame(
        hidden: FloatArray,
        forbidEoa: Boolean,
        seen: BooleanArray
    ): Pair<Boolean, IntArray> {
        val k = config.codebooks
        val out = graphs.frameDecode.run(
            mapOf(
                "global_hidden" to Tensor(longArrayOf(1, hidden.size.toLong()), floats = hidden),
                "forbid_eoa" to Tensor(longArrayOf(1), bools = booleanArrayOf(forbidEoa)),
                "text_temperature" to scalar(TEXT_TEMPERATURE),
                "text_topk" to Tensor(longArrayOf(1), longs = longArrayOf(TEXT_TOPK)),
                "audio_temperature" to scalar(AUDIO_TEMPERATURE),
                "audio_topk" to Tensor(longArrayOf(1), longs = longArrayOf(AUDIO_TOPK)),
                "audio_topp" to scalar(AUDIO_TOPP),
                "audio_repetition_penalty" to scalar(AUDIO_REPETITION_PENALTY),
                "seen_mask" to Tensor(longArrayOf(1, k.toLong(), config.codebookSize.toLong()), bools = seen.copyOf()),
                "ctrl_random_u" to Tensor(longArrayOf(1), floats = floatArrayOf(random.nextFloat())),
                "audio_random_u" to Tensor(longArrayOf(1, k.toLong()), floats = FloatArray(k) { random.nextFloat() }),
                "cfg_scale" to scalar(CFG_SCALE)
            ),
            listOf("is_eoa", "codes")
        )
        val codes = checkNotNull(out.getValue("codes").ints) { "codes is not int32" }
        for (c in 0 until k) seen[c * config.codebookSize + codes[c]] = true
        val isEoa = checkNotNull(out.getValue("is_eoa").ints) { "is_eoa is not int32" }[0] != 0
        return isEoa to codes
    }

    // The codec: (1, T, K) int32 codes to stereo audio, averaged to mono and cut to the decoded length.
    private suspend fun decode(frames: List<IntArray>): FloatArray {
        val k = config.codebooks
        val codes = IntArray(frames.size * k)
        frames.forEachIndexed { i, frame -> frame.copyInto(codes, i * k) }
        val out = graphs.codec.run(
            mapOf(
                "audio_codes" to Tensor(longArrayOf(1, frames.size.toLong(), k.toLong()), ints = codes),
                "audio_code_lengths" to Tensor(longArrayOf(1), ints = intArrayOf(frames.size))
            ),
            listOf("audio", "audio_lengths")
        )
        val audio = checkNotNull(out.getValue("audio").floats) { "audio is not float" }
        val length = checkNotNull(out.getValue("audio_lengths").ints) { "audio_lengths is not int32" }[0]
        val perChannel = audio.size / 2
        return FloatArray(length) { (audio[it] + audio[perChannel + it]) / 2f }
    }

    private fun scalar(value: Float) = Tensor(longArrayOf(1), floats = floatArrayOf(value))

    private fun lastRow(hidden: Tensor): FloatArray {
        val floats = checkNotNull(hidden.floats) { "hidden is not float" }
        return floats.copyOfRange(floats.size - config.dModel, floats.size)
    }

    companion object {
        private const val GAP_SECONDS = 0.15
        private const val MIN_FRAMES = 4
        private const val MAX_FRAMES = 1500
        private const val EOA_EXTRA_FRAMES = 1
        private const val TEXT_TEMPERATURE = 1.0f
        private const val TEXT_TOPK = 50L
        private const val AUDIO_TEMPERATURE = 0.8f
        private const val AUDIO_TOPK = 25L
        private const val AUDIO_TOPP = 0.95f
        private const val AUDIO_REPETITION_PENALTY = 1.2f
        private const val CFG_SCALE = 1.0f
        private val PREFIX_OUTPUTS = listOf("hidden", "new_packed_kv", "full_valid")

        /** Lists accented voice display names from `voices/index.json` without opening ONNX sessions. */
        fun readSpeakerNames(reader: PackFileReader): List<String>? = try {
            val index = Json.parseToJsonElement(reader.read("voices/index.json").decodeToString()).jsonObject
            index.getValue("voices").jsonArray.map { elem ->
                val obj = elem.jsonObject
                val slug = obj.getValue("name").jsonPrimitive.content
                val rawDisplay = obj["display_name"]?.jsonPrimitive?.content ?: slug
                VietnameseVoiceNames.normalize(rawDisplay)
            }
        } catch (_: Exception) {
            null
        }

        /**
         * Opens the pack in [reader]'s directory: the four graphs, `config.json`, `tokenizer.json`,
         * `abbreviations.txt`, the voices and the unconditional voice. Returns null when a file is missing or a
         * graph does not load.
         */
        suspend fun open(
            runtime: ModelRuntime,
            directory: String,
            nfc: (String) -> String,
            reader: PackFileReader,
            random: Random = Random.Default
        ): ZeroTtsModel? {
            val sessions = mutableListOf<ModelSession>()
            return try {
                val config = readConfig(reader.read("config.json").decodeToString())
                val abbreviations = runCatching {
                    ViNormalizer.parseAbbreviations(reader.read("abbreviations.txt").decodeToString())
                }.getOrDefault(emptyMap())
                val frontEnd = ZeroTtsFrontEnd(
                    ViNormalizer(abbreviations, nfc),
                    BpeTokenizer.parse(reader.read("tokenizer.json").decodeToString(), nfc)
                )
                val (voices, aliases) = readVoices(reader, config, nfc)
                val nullVoice = parseNpy(reader.read("null_voice_emb.npy"), config.voiceQueries * config.dModel)
                suspend fun session(path: String) = runtime.open("$directory/$path").also { sessions.add(it) }
                val graphs = Graphs(
                    session("onnx/text_encoder.onnx"),
                    session("onnx/prefix_step.onnx"),
                    session("onnx/local_frame_decode.onnx"),
                    session("onnx/codec/moss_audio_tokenizer_decode_full.onnx")
                )
                ZeroTtsModel(frontEnd, graphs, config, voices, aliases, nullVoice, random)
            } catch (cancelled: CancellationException) {
                sessions.forEach { it.close() }
                throw cancelled
            } catch (_: Exception) {
                sessions.forEach { it.close() }
                null
            }
        }

        private fun readConfig(json: String): Config {
            val root = Json.parseToJsonElement(json).jsonObject
            fun int(name: String) = root.getValue(name).jsonPrimitive.int
            return Config(
                layers = int("n_layers"),
                heads = int("n_heads"),
                dModel = int("d_model"),
                codebooks = int("num_codebooks"),
                codebookSize = int("codebook_size"),
                voiceQueries = int("n_voice_queries"),
                sampleRate = int("sample_rate")
            )
        }

        // `voices/index.json` lists the voices; each `voices/<name>/voice.bin` is float32 little-endian (1, 10, 768).
        private fun readVoices(
            reader: PackFileReader,
            config: Config,
            nfc: (String) -> String
        ): Pair<Map<String, FloatArray>, Map<String, String>> {
            val index = Json.parseToJsonElement(reader.read("voices/index.json").decodeToString()).jsonObject
            val entries = index.getValue("voices").jsonArray.map { elem ->
                val obj = elem.jsonObject
                val slug = obj.getValue("name").jsonPrimitive.content
                val rawDisplay = obj["display_name"]?.jsonPrimitive?.content ?: slug
                slug to VietnameseVoiceNames.normalize(rawDisplay, nfc)
            }
            val count = config.voiceQueries * config.dModel
            val voices = LinkedHashMap<String, FloatArray>(entries.size)
            val aliases = LinkedHashMap<String, String>(entries.size)
            for ((slug, display) in entries) {
                voices[display] = floatsOf(reader.read("voices/$slug/voice.bin"), count)
                aliases[slug] = display
            }
            return voices to aliases
        }

        private fun floatsOf(bytes: ByteArray, count: Int, offset: Int = 0): FloatArray {
            require(bytes.size - offset == count * 4) { "unexpected voice size ${bytes.size}" }
            return FloatArray(count) { i ->
                val at = offset + i * 4
                Float.fromBits(
                    (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[at + 2].toInt() and 0xFF) shl 16) or ((bytes[at + 3].toInt() and 0xFF) shl 24)
                )
            }
        }

        // A `.npy` of little-endian float32: magic, version, header length, a Python dict, then the raw data.
        fun parseNpy(bytes: ByteArray, count: Int): FloatArray {
            val magic = bytes.size > NPY_PREFIX && bytes[0] == 0x93.toByte() && bytes.decodeToString(1, 6) == "NUMPY"
            require(magic) { "not a .npy file" }
            val major = bytes[6].toInt()
            val headerStart = if (major == 1) NPY_PREFIX else NPY_PREFIX + 2
            var headerLength = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
            if (major != 1) {
                headerLength = headerLength or ((bytes[10].toInt() and 0xFF) shl 16) or
                    ((bytes[11].toInt() and 0xFF) shl 24)
            }
            val dataStart = headerStart + headerLength
            val header = bytes.decodeToString(headerStart, dataStart)
            require("'<f4'" in header && "'fortran_order': False" in header) { "unsupported .npy: $header" }
            return floatsOf(bytes, count, dataStart)
        }

        private const val NPY_PREFIX = 10
    }
}
