package com.mersly.tts.supertonic

import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import com.mersly.tts.VietnameseVoiceNames
import com.mersly.tts.VoiceModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Flow-matching TTS runner for Supertonic-architecture ONNX packs (serves both `supertonic-3` and `korva-vi`).
 *
 * Expected pack layout:
 * - `onnx/tts.json`
 * - `onnx/unicode_indexer.json`
 * - `onnx/duration_predictor.onnx`
 * - `onnx/text_encoder.onnx`
 * - `onnx/vector_estimator.onnx`
 * - `onnx/vocoder.onnx`
 * - `voice_styles/<voice>.json` (optional `voices.json` overrides display names)
 */
class SupertonicModel private constructor(
    private val durationPredictor: ModelSession,
    private val textEncoder: ModelSession,
    private val vectorEstimator: ModelSession,
    private val vocoder: ModelSession,
    private val reader: PackFileReader,
    private val config: Config,
    private val indexer: IntArray,
    private val voiceEntries: List<VoiceEntry>,
    private val defaultLanguage: String,
    private val nfkd: (String) -> String,
    private val totalSteps: Int,
    private val speed: Float,
    private val random: Random
) : VoiceModel {
    private val styleCache = mutableMapOf<String, VoiceStyle>()

    override val sampleRate: Int = config.sampleRate
    override val speakers: List<String> = voiceEntries.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray =
        synthesize(text, speaker, null)

    override suspend fun synthesize(text: String, speaker: String, language: String?): FloatArray {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FloatArray(0)
        val entry = voiceEntries.firstOrNull {
            it.name.equals(speaker, ignoreCase = true) || it.id.equals(speaker, ignoreCase = true)
        } ?: voiceEntries.first()
        val style = styleCache.getOrPut(entry.id) { parseVoiceStyle(reader.read(entry.file).decodeToString()) }
        val lang = SupertonicTextProcessor.resolveLang(language, defaultLanguage)
        val maxLen = if (lang == "ko" || lang == "ja") CJK_MAX_CHUNK_LEN else DEFAULT_MAX_CHUNK_LEN
        val chunks = SupertonicTextProcessor.chunkText(trimmed, maxLen)
        if (chunks.isEmpty()) return FloatArray(0)

        val silence = FloatArray((INTER_CHUNK_SILENCE_SECONDS * config.sampleRate).toInt())
        val pieces = ArrayList<FloatArray>(chunks.size * 2)
        var totalLen = 0
        for (chunk in chunks) {
            val wav = inferChunk(chunk, lang, style)
            if (pieces.isNotEmpty() && silence.isNotEmpty()) {
                pieces.add(silence)
                totalLen += silence.size
            }
            pieces.add(wav)
            totalLen += wav.size
        }
        val merged = FloatArray(totalLen)
        var offset = 0
        for (piece in pieces) {
            piece.copyInto(merged, destinationOffset = offset)
            offset += piece.size
        }
        return merged
    }

    override fun close() {
        durationPredictor.close()
        textEncoder.close()
        vectorEstimator.close()
        vocoder.close()
    }

    private suspend fun inferChunk(text: String, lang: String, style: VoiceStyle): FloatArray {
        val (ids, mask) = SupertonicTextProcessor.encode(text, lang, indexer, nfkd)
        if (ids.isEmpty()) return FloatArray(0)
        val textLen = ids.size.toLong()
        val textIdsTensor = Tensor(longArrayOf(1L, textLen), longs = ids)
        val textMaskTensor = Tensor(longArrayOf(1L, 1L, textLen), floats = mask)
        val styleDpTensor = Tensor(style.dpDims, floats = style.dpData)
        val styleTtlTensor = Tensor(style.ttlDims, floats = style.ttlData)

        val durOut = durationPredictor.run(
            inputs = mapOf(
                "text_ids" to textIdsTensor,
                "style_dp" to styleDpTensor,
                "text_mask" to textMaskTensor
            ),
            outputs = listOf("duration")
        )
        val rawDuration = durOut.getValue("duration").floats?.firstOrNull() ?: 0f
        val duration = (rawDuration / speed).coerceAtLeast(MIN_DURATION_SECONDS)

        val encOut = textEncoder.run(
            inputs = mapOf(
                "text_ids" to textIdsTensor,
                "style_ttl" to styleTtlTensor,
                "text_mask" to textMaskTensor
            ),
            outputs = listOf("text_emb")
        )
        val textEmbTensor = encOut.getValue("text_emb")

        val chunkSize = (config.baseChunkSize * config.chunkCompressFactor).coerceAtLeast(1)
        val wavLen = (duration * config.sampleRate).toLong().coerceAtLeast(1L)
        val latentLen = ((wavLen + chunkSize - 1L) / chunkSize).toInt().coerceAtLeast(1)
        val latentChannels = config.latentDim * config.chunkCompressFactor
        val latentSize = latentChannels * latentLen
        val latentShape = longArrayOf(1L, latentChannels.toLong(), latentLen.toLong())
        val latentMaskTensor = Tensor(
            longArrayOf(1L, 1L, latentLen.toLong()),
            floats = FloatArray(latentLen) { 1.0f }
        )

        var latent = sampleGaussian(latentSize, random)
        val totalStepTensor = Tensor(longArrayOf(1L), floats = floatArrayOf(totalSteps.toFloat()))
        for (step in 0 until totalSteps) {
            val stepOut = vectorEstimator.run(
                inputs = mapOf(
                    "noisy_latent" to Tensor(latentShape, floats = latent),
                    "text_emb" to textEmbTensor,
                    "style_ttl" to styleTtlTensor,
                    "latent_mask" to latentMaskTensor,
                    "text_mask" to textMaskTensor,
                    "current_step" to Tensor(longArrayOf(1L), floats = floatArrayOf(step.toFloat())),
                    "total_step" to totalStepTensor
                ),
                outputs = listOf("denoised_latent")
            )
            latent = stepOut.getValue("denoised_latent").floats
                ?: error("vector_estimator returned empty denoised_latent")
        }

        val vocOut = vocoder.run(
            inputs = mapOf("latent" to Tensor(latentShape, floats = latent)),
            outputs = listOf("wav_tts")
        )
        val rawWav = vocOut.getValue("wav_tts").floats ?: return FloatArray(0)
        val trimmedLen = minOf(rawWav.size, wavLen.toInt().coerceAtLeast(0))
        val trimmed = if (trimmedLen == rawWav.size) rawWav.copyOf() else rawWav.copyOf(trimmedLen)
        val cleaned = SupertonicAudioPost.cleanTail(trimmed, config.sampleRate)
        for (i in cleaned.indices) {
            val s = cleaned[i]
            cleaned[i] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0f
        }
        return cleaned
    }

    data class Config(
        val sampleRate: Int,
        val baseChunkSize: Int,
        val chunkCompressFactor: Int,
        val latentDim: Int
    )

    data class VoiceEntry(
        val id: String,
        val name: String,
        val file: String
    )

    data class VoiceStyle(
        val ttlDims: LongArray,
        val ttlData: FloatArray,
        val dpDims: LongArray,
        val dpData: FloatArray
    )

    companion object {
        const val DEFAULT_TOTAL_STEPS = 16
        const val DEFAULT_SPEED = 1.05f
        private const val MIN_DURATION_SECONDS = 0.05f
        private const val INTER_CHUNK_SILENCE_SECONDS = 0.25
        private const val DEFAULT_MAX_CHUNK_LEN = 300
        private const val CJK_MAX_CHUNK_LEN = 120

        private const val TTS_CONFIG_FILE = "onnx/tts.json"
        private const val UNICODE_INDEXER_FILE = "onnx/unicode_indexer.json"
        private const val DURATION_PREDICTOR_FILE = "onnx/duration_predictor.onnx"
        private const val TEXT_ENCODER_FILE = "onnx/text_encoder.onnx"
        private const val VECTOR_ESTIMATOR_FILE = "onnx/vector_estimator.onnx"
        private const val VOCODER_FILE = "onnx/vocoder.onnx"
        private const val VOICE_STYLES_DIR = "voice_styles"
        private const val VOICES_FILE = "voices.json"

        private val json = Json { ignoreUnknownKeys = true }

        /** Discovers available speaker names without loading ONNX sessions. */
        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<String>? = try {
            discoverVoices(reader).map { it.name }.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        /** Opens a Supertonic-architecture pack from [directory]. Returns `null` if required assets are missing. */
        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            nfkd: (String) -> String,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            totalSteps: Int = DEFAULT_TOTAL_STEPS,
            speed: Float = DEFAULT_SPEED,
            random: Random = Random.Default
        ): SupertonicModel? {
            if (!runtime.available()) return null
            val sessions = mutableListOf<ModelSession>()
            return try {
                val config = parseConfig(reader.read(TTS_CONFIG_FILE).decodeToString())
                val indexer = parseUnicodeIndexer(reader.read(UNICODE_INDEXER_FILE).decodeToString())
                val voices = discoverVoices(reader)
                if (voices.isEmpty()) return null
                val defaultLang = if (voices.any { '_' in it.id }) "vi" else "na"

                val durationPredictor = runtime.open("$directory/$DURATION_PREDICTOR_FILE").also { sessions += it }
                val textEncoder = runtime.open("$directory/$TEXT_ENCODER_FILE").also { sessions += it }
                val vectorEstimator = runtime.open("$directory/$VECTOR_ESTIMATOR_FILE").also { sessions += it }
                val vocoder = runtime.open("$directory/$VOCODER_FILE").also { sessions += it }

                SupertonicModel(
                    durationPredictor = durationPredictor,
                    textEncoder = textEncoder,
                    vectorEstimator = vectorEstimator,
                    vocoder = vocoder,
                    reader = reader,
                    config = config,
                    indexer = indexer,
                    voiceEntries = voices,
                    defaultLanguage = defaultLang,
                    nfkd = nfkd,
                    totalSteps = totalSteps.coerceIn(1, 32),
                    speed = speed.coerceIn(0.5f, 2.0f),
                    random = random
                )
            } catch (_: Exception) {
                sessions.forEach { session ->
                    try {
                        session.close()
                    } catch (_: Exception) {
                    }
                }
                null
            }
        }

        fun parseConfig(text: String): Config {
            val root = json.parseToJsonElement(text).jsonObject
            val ae = root.getValue("ae").jsonObject
            val ttl = root.getValue("ttl").jsonObject
            return Config(
                sampleRate = ae.getValue("sample_rate").jsonPrimitive.int,
                baseChunkSize = ae.getValue("base_chunk_size").jsonPrimitive.int,
                chunkCompressFactor = ttl.getValue("chunk_compress_factor").jsonPrimitive.int,
                latentDim = ttl.getValue("latent_dim").jsonPrimitive.int
            )
        }

        fun parseUnicodeIndexer(text: String): IntArray {
            val array = json.parseToJsonElement(text).jsonArray
            return IntArray(array.size) { array[it].jsonPrimitive.int }
        }

        fun parseVoiceStyle(text: String): VoiceStyle {
            val root = json.parseToJsonElement(text).jsonObject
            val ttlEntry = root.getValue("style_ttl").jsonObject
            val dpEntry = root.getValue("style_dp").jsonObject
            val (ttlDims, ttlData) = parseTensorEntry(ttlEntry)
            val (dpDims, dpData) = parseTensorEntry(dpEntry)
            return VoiceStyle(ttlDims, ttlData, dpDims, dpData)
        }

        private fun parseTensorEntry(entry: JsonObject): Pair<LongArray, FloatArray> {
            val dimsArr = entry.getValue("dims").jsonArray
            val dims = LongArray(dimsArr.size) { dimsArr[it].jsonPrimitive.int.toLong() }
            var expected = 1
            for (d in dims) expected *= d.toInt()
            val out = FloatArray(expected)
            val cursor = intArrayOf(0)
            flattenFloats(entry.getValue("data"), out, cursor)
            require(cursor[0] == expected) { "style tensor expected $expected elements, got ${cursor[0]}" }
            return dims to out
        }

        private fun flattenFloats(element: JsonElement, out: FloatArray, cursor: IntArray) {
            when (element) {
                is JsonArray -> for (child in element) flattenFloats(child, out, cursor)
                else -> {
                    val idx = cursor[0]
                    if (idx < out.size) {
                        out[idx] = element.jsonPrimitive.float
                    }
                    cursor[0] = idx + 1
                }
            }
        }

        private fun discoverVoices(reader: PackFileReader): List<VoiceEntry> {
            val optional = runCatching { reader.read(VOICES_FILE).decodeToString() }.getOrNull()
            if (optional != null) {
                val parsed = runCatching { parseVoicesJson(optional) }.getOrNull()
                if (!parsed.isNullOrEmpty()) return parsed
            }
            return reader.listFiles(VOICE_STYLES_DIR)
                .filter { it.endsWith(".json", ignoreCase = true) }
                .sorted()
                .map { fileName ->
                    val stem = fileName.removeSuffix(".json")
                    val display = if ('_' in stem) VietnameseVoiceNames.formatKorvaName(stem) else stem
                    VoiceEntry(id = stem, name = display, file = "$VOICE_STYLES_DIR/$fileName")
                }
        }

        private fun parseVoicesJson(text: String): List<VoiceEntry> {
            val root = json.parseToJsonElement(text).jsonObject
            val arr = root["voices"]?.jsonArray ?: return emptyList()
            return arr.map { elem ->
                val obj = elem.jsonObject
                val id = obj.getValue("id").jsonPrimitive.content
                val rawName = obj["name"]?.jsonPrimitive?.content ?: id
                val name = if ('_' in rawName) VietnameseVoiceNames.formatKorvaName(rawName) else VietnameseVoiceNames.normalize(rawName)
                val file = obj["file"]?.jsonPrimitive?.content ?: "$VOICE_STYLES_DIR/$id.json"
                VoiceEntry(id = id, name = name, file = file)
            }
        }

        private fun sampleGaussian(size: Int, random: Random): FloatArray {
            val out = FloatArray(size)
            var i = 0
            while (i < size) {
                val u1 = random.nextDouble().coerceAtLeast(1e-12)
                val u2 = random.nextDouble()
                val mag = sqrt(-2.0 * ln(u1))
                val angle = 2.0 * PI * u2
                out[i] = (mag * kotlin.math.sin(angle)).toFloat()
                if (i + 1 < size) {
                    out[i + 1] = (mag * cos(angle)).toFloat()
                }
                i += 2
            }
            return out
        }
    }
}
