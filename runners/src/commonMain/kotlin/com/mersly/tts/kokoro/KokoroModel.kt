package com.mersly.tts.kokoro

import com.mersly.tts.OptionalVoiceInstall
import com.mersly.tts.splitSpeechSentences
import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import com.mersly.tts.VoiceModel
import com.mersly.tts.PackFileReader
import com.mersly.tts.VietnameseVoiceNames
import com.mersly.tts.zerotts.ViNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.mersly.tts.systemFileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.coroutines.cancellation.CancellationException

/**
 * Kokoro TTS Vietnamese runner (`iamdinhthuan/Kokoro-Vietnamese`, 24 kHz, 14 voices).
 * Reads `voices.json` without opening ONNX; loads each voice's float32 style table (`[rows, 256]`) lazily from `.bin`.
 */
class KokoroModel private constructor(
    private val session: ModelSession,
    private val reader: PackFileReader,
    private val voices: List<VoiceEntry>,
    private val vocab: Map<String, Int>,
    private val normalizer: ViNormalizer
) : VoiceModel {

    data class VoiceEntry(
        val id: String,
        val name: String,
        val file: String,
        val rows: Int,
        val absolute: Boolean = false
    )

    private val styleCache = mutableMapOf<String, FloatArray>()

    override val sampleRate: Int = SAMPLE_RATE
    override val speakers: List<String> = voices.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val cleaned = normalizer.normalize(text).trim()
        if (cleaned.isEmpty()) return FloatArray(0)
        val entry = voices.firstOrNull { it.name == speaker || it.id == speaker } ?: voices.first()
        val styleTable = styleCache.getOrPut(entry.id) {
            val rawBytes = if (entry.absolute) {
                systemFileSystem().read(entry.file.toPath()) { readByteArray() }
            } else {
                reader.read(entry.file)
            }
            readFloat32Le(rawBytes)
        }
        val rows = (styleTable.size / STYLE_DIM).coerceAtLeast(1)
        val chunks = splitSentences(cleaned)
        if (chunks.isEmpty()) return FloatArray(0)
        val parts = chunks.mapNotNull { chunk -> synthesizeChunk(chunk, styleTable, rows).takeIf { it.isNotEmpty() } }
        if (parts.isEmpty()) return FloatArray(0)
        return mergeAudioChunks(parts, CROSSFADE_SAMPLES)
    }

    private suspend fun synthesizeChunk(text: String, styleTable: FloatArray, rows: Int): FloatArray {
        val ipa = KokoroViPhonemizer.toPhonemes(text)
        val tokenIds = ipa.mapNotNull { ch -> vocab[ch.toString()] }.take(MAX_TOKENS)
        if (tokenIds.isEmpty()) return FloatArray(0)
        val inputIds = LongArray(tokenIds.size + 2)
        for (i in tokenIds.indices) inputIds[i + 1] = tokenIds[i].toLong()

        val rowIndex = (minOf(tokenIds.size, rows) - 1).coerceAtLeast(0)
        val refStyle = FloatArray(STYLE_DIM) { c -> styleTable[rowIndex * STYLE_DIM + c] }

        val outputs = session.run(
            mapOf(
                "input_ids" to Tensor(longArrayOf(1L, inputIds.size.toLong()), longs = inputIds),
                "ref_s" to Tensor(longArrayOf(1L, STYLE_DIM.toLong()), floats = refStyle),
                "speed" to Tensor(longArrayOf(), floats = floatArrayOf(1.0f))
            ),
            listOf("waveform")
        )
        val raw = outputs["waveform"]?.floats ?: outputs.values.firstOrNull()?.floats ?: return FloatArray(0)
        return FloatArray(raw.size) { i ->
            val v = raw[i]
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
    }

    override fun close() = session.close()

    companion object {
        private const val MODEL_FILE = "kokoro_vi.onnx"
        private const val CONFIG_FILE = "config.json"
        private const val VOICES_FILE = "voices.json"
        private const val SAMPLE_RATE = 24_000
        private const val STYLE_DIM = 256
        private const val MAX_TOKENS = 508
        private const val CROSSFADE_MS = 50
        private const val CROSSFADE_SAMPLES = SAMPLE_RATE * CROSSFADE_MS / 1000

        /** Merges consecutive PCM chunks with a linear crossfade matching upstream `core.py`. */
        internal fun mergeAudioChunks(chunks: List<FloatArray>, crossfadeSamples: Int): FloatArray {
            val valid = chunks.filter { it.isNotEmpty() }
            if (valid.isEmpty()) return FloatArray(0)
            var merged = valid[0]
            for (idx in 1 until valid.size) {
                val chunk = valid[idx]
                val overlap = minOf(crossfadeSamples.coerceAtLeast(0), merged.size, chunk.size)
                if (overlap <= 0) {
                    val combined = FloatArray(merged.size + chunk.size)
                    merged.copyInto(combined, 0)
                    chunk.copyInto(combined, merged.size)
                    merged = combined
                    continue
                }
                val combined = FloatArray(merged.size + chunk.size - overlap)
                val prefixLen = merged.size - overlap
                merged.copyInto(combined, 0, 0, prefixLen)
                val denom = (overlap + 1).toFloat()
                for (i in 0 until overlap) {
                    val fadeIn = (i + 1).toFloat() / denom
                    val fadeOut = 1.0f - fadeIn
                    combined[prefixLen + i] = merged[prefixLen + i] * fadeOut + chunk[i] * fadeIn
                }
                chunk.copyInto(combined, merged.size, overlap, chunk.size)
                merged = combined
            }
            return merged
        }

        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            optionalVoices: List<OptionalVoiceInstall> = emptyList()
        ): List<String>? = try {
            mergeVoices(parseVoices(reader.read(VOICES_FILE).decodeToString()), optionalVoices)
                .map { it.name }
                .takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            nfc: (String) -> String,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            optionalVoices: List<OptionalVoiceInstall> = emptyList()
        ): KokoroModel? {
            var opened: ModelSession? = null
            return try {
                val voices = mergeVoices(parseVoices(reader.read(VOICES_FILE).decodeToString()), optionalVoices)
                if (voices.isEmpty()) return null
                val vocab = parseVocab(reader.read(CONFIG_FILE).decodeToString())
                if (vocab.isEmpty()) return null
                opened = runtime.open("$directory/$MODEL_FILE")
                KokoroModel(opened, reader, voices, vocab, ViNormalizer(emptyMap(), nfc))
            } catch (cancelled: CancellationException) {
                opened?.close()
                throw cancelled
            } catch (_: Exception) {
                opened?.close()
                null
            }
        }

        private fun mergeVoices(
            bundled: List<VoiceEntry>,
            optionalVoices: List<OptionalVoiceInstall>
        ): List<VoiceEntry> {
            val seenIds = bundled.map { it.id.lowercase() }.toMutableSet()
            val optionals = optionalVoices.mapNotNull { opt ->
                if (!seenIds.add(opt.voiceId.lowercase())) return@mapNotNull null
                val bin = opt.files.firstOrNull { it.endsWith(".bin", ignoreCase = true) } ?: return@mapNotNull null
                val path = "${opt.directory.trimEnd('/')}/$bin"
                VoiceEntry(
                    id = opt.voiceId,
                    name = VietnameseVoiceNames.normalize(opt.name),
                    file = path,
                    rows = 1,
                    absolute = true
                )
            }
            return bundled + optionals
        }

        fun parseVoices(json: String): List<VoiceEntry> {
            val root = Json.parseToJsonElement(json).jsonObject
            return root["voices"]?.jsonArray.orEmpty().mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val rawName = o["name"]?.jsonPrimitive?.content ?: id
                val name = VietnameseVoiceNames.normalize(rawName)
                val file = o["file"]?.jsonPrimitive?.content ?: "voices/$id.bin"
                val rows = o["rows"]?.jsonPrimitive?.int ?: 510
                VoiceEntry(id, name, file, rows)
            }
        }

        fun parseVocab(json: String): Map<String, Int> {
            val root = Json.parseToJsonElement(json).jsonObject
            return root["vocab"]?.jsonObject.orEmpty().entries.associate { (k, v) -> k to v.jsonPrimitive.int }
        }

        fun readFloat32Le(bytes: ByteArray): FloatArray {
            val count = bytes.size / 4
            val out = FloatArray(count)
            for (i in 0 until count) {
                val o = i * 4
                val bits = (bytes[o].toInt() and 0xFF) or
                    ((bytes[o + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[o + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[o + 3].toInt() and 0xFF) shl 24)
                out[i] = Float.fromBits(bits)
            }
            return out
        }

        private fun splitSentences(text: String): List<String> = splitSpeechSentences(text)
    }
}
