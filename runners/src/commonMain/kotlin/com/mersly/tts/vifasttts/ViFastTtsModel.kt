package com.mersly.tts.vifasttts

import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import com.mersly.tts.TextNormalizer
import com.mersly.tts.VoiceModel
import com.mersly.tts.defaultTextNormalizer
import com.mersly.tts.splitSpeechSentences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Ultra-fast Vietnamese TTS runner for ViFastTts ONNX packs (`vi-q25-v1` syllable acoustic + Vocos iSTFT vocoder).
 *
 * Expected pack layout:
 * - `resolved_config.json`
 * - `onnx/acoustic.onnx`
 * - `onnx/vocoder.onnx`
 */
class ViFastTtsModel private constructor(
    private val acoustic: ModelSession,
    private val vocoder: ModelSession,
    private val config: Config,
    private val frontend: ViSyllableFrontend,
    override val speakers: List<String>,
    private val speed: Float,
    private val gateThreshold: Float
) : VoiceModel {
    override val sampleRate: Int = config.sampleRate

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FloatArray(0)
        val chunks = chunkText(trimmed, MAX_CHUNK_CHARS)
        if (chunks.isEmpty()) return FloatArray(0)
        val silence = FloatArray((INTER_CHUNK_SILENCE_SECONDS * config.sampleRate).toInt())
        val pieces = ArrayList<FloatArray>(chunks.size * 2)
        var totalLen = 0
        for (chunk in chunks) {
            val wav = inferChunk(chunk)
            if (wav.isEmpty()) continue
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
        acoustic.close()
        vocoder.close()
    }

    private suspend fun inferChunk(text: String): FloatArray {
        val encoded = frontend.encode(text)
        if (encoded.isEmpty()) return FloatArray(0)
        val count = encoded.size
        val features = LongArray(count * FEATURE_COUNT)
        for (i in 0 until count) {
            val row = encoded[i]
            val base = i * FEATURE_COUNT
            for (j in 0 until FEATURE_COUNT) {
                features[base + j] = row[j].toLong()
            }
        }
        val acousticOut = acoustic.run(
            inputs = mapOf(
                "features" to Tensor(longArrayOf(1L, count.toLong(), FEATURE_COUNT.toLong()), longs = features),
                "speed" to Tensor(longArrayOf(1L), floats = floatArrayOf(speed)),
                "gate_threshold" to Tensor(longArrayOf(1L), floats = floatArrayOf(gateThreshold))
            ),
            outputs = listOf("mel")
        )
        val mel = acousticOut.getValue("mel")
        val melData = mel.floats ?: return FloatArray(0)
        if (melData.isEmpty()) return FloatArray(0)

        val vocoderOut = vocoder.run(
            inputs = mapOf("mel" to Tensor(mel.shape, floats = melData)),
            outputs = listOf("spec_real", "spec_imag")
        )
        val specReal = vocoderOut.getValue("spec_real")
        val specImag = vocoderOut.getValue("spec_imag")
        val realData = specReal.floats ?: return FloatArray(0)
        val imagData = specImag.floats ?: FloatArray(realData.size)
        val shape = specReal.shape
        val bins = if (shape.size >= 3) shape[1].toInt() else (config.nFft / 2 + 1)
        val frames = if (shape.size >= 3) shape[2].toInt() else (realData.size / bins)
        if (bins <= 0 || frames <= 0) return FloatArray(0)

        val wav = Istft.istft(
            real = realData,
            imag = imagData,
            bins = bins,
            frames = frames,
            nFft = config.nFft,
            hopLength = config.hopLength,
            winLength = config.winLength,
            center = true
        )
        for (i in wav.indices) {
            val s = wav[i]
            wav[i] = if (s.isFinite()) s.coerceIn(-1.0f, 1.0f) else 0f
        }
        return wav
    }

    data class Config(
        val sampleRate: Int = 24000,
        val nFft: Int = 1024,
        val winLength: Int = 1024,
        val hopLength: Int = 256
    )

    companion object {
        const val DEFAULT_SPEED = 1.0f
        const val DEFAULT_GATE_THRESHOLD = 0.5f
        private const val FEATURE_COUNT = 7
        private const val MAX_CHUNK_CHARS = 300
        private const val INTER_CHUNK_SILENCE_SECONDS = 0.2
        private const val DEFAULT_SPEAKER = "Ngọc Huyền"

        private const val CONFIG_FILE = "resolved_config.json"
        private const val ACOUSTIC_FILE = "onnx/acoustic.onnx"
        private const val VOCODER_FILE = "onnx/vocoder.onnx"

        private val json = Json { ignoreUnknownKeys = true }

        /** Returns the single speaker name when the pack config is readable. */
        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<String>? = try {
            parseConfig(reader.read(CONFIG_FILE).decodeToString())
            listOf(DEFAULT_SPEAKER)
        } catch (_: Exception) {
            null
        }

        /** Opens a ViFastTts pack from [directory]. Returns `null` if required assets are missing. */
        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            normalizer: TextNormalizer = defaultTextNormalizer(),
            reader: PackFileReader = DirectoryPackFileReader(directory),
            speed: Float = DEFAULT_SPEED,
            gateThreshold: Float = DEFAULT_GATE_THRESHOLD
        ): ViFastTtsModel? {
            if (!runtime.available()) return null
            val sessions = mutableListOf<ModelSession>()
            return try {
                val config = parseConfig(reader.read(CONFIG_FILE).decodeToString())
                val acoustic = runtime.open("$directory/$ACOUSTIC_FILE").also { sessions += it }
                val vocoder = runtime.open("$directory/$VOCODER_FILE").also { sessions += it }
                ViFastTtsModel(
                    acoustic = acoustic,
                    vocoder = vocoder,
                    config = config,
                    frontend = ViSyllableFrontend(normalizer),
                    speakers = listOf(DEFAULT_SPEAKER),
                    speed = speed,
                    gateThreshold = gateThreshold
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
            val sampleRate = root["sample_rate"]?.jsonPrimitive?.int ?: 24000
            val mel = root["mel"]?.jsonObject
            val nFft = mel?.get("n_fft")?.jsonPrimitive?.int ?: 1024
            val winLength = mel?.get("win_length")?.jsonPrimitive?.int ?: nFft
            val hopLength = mel?.get("hop_length")?.jsonPrimitive?.int ?: 256
            return Config(sampleRate = sampleRate, nFft = nFft, winLength = winLength, hopLength = hopLength)
        }

        private fun chunkText(text: String, maxChars: Int): List<String> {
            val sentences = splitSpeechSentences(text)
            if (sentences.isEmpty()) return emptyList()
            val chunks = mutableListOf<String>()
            var current = ""
            for (sentence in sentences) {
                val candidate = if (current.isEmpty()) sentence else "$current $sentence"
                if (candidate.length <= maxChars || current.isEmpty()) {
                    current = candidate
                } else {
                    chunks.add(current)
                    current = sentence
                }
            }
            if (current.isNotEmpty()) chunks.add(current)
            return chunks
        }
    }
}
