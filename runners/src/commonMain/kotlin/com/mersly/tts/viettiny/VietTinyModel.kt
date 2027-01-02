package com.mersly.tts.viettiny

import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.Tensor
import com.mersly.tts.VietnameseVoiceNames
import com.mersly.tts.VoiceModel
import com.mersly.tts.chotu.ChotuOnnxStepper
import com.mersly.tts.chotu.OnnxIoSchema
import com.mersly.tts.kokoro.KokoroModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException

/**
 * VietTiny-TTS bilingual Vietnamese and English ONNX runner (`anhnq1130/VietTiny-TTS`, Apache-2.0, 24 kHz).
 *
 * Uses a Kotlin port of official `web/g2p.js` (`VietTinyG2p`) over plain `lexicon.txt`, runs `letters.onnx`
 * (when present) for OOV neural pronunciation, runs `viettiny_rhythm.onnx` once per passage, and steps the
 * acoustic model (`viettiny_int8.onnx` or `viettiny_fp32.onnx`) through [ChotuOnnxStepper] (`lookahead = 160`).
 */
class VietTinyModel private constructor(
    private val acousticSession: ModelSession,
    private val rhythmSession: ModelSession,
    private val lettersSession: ModelSession?,
    private val stepper: ChotuOnnxStepper,
    private val g2p: VietTinyG2p,
    private val reader: PackFileReader,
    private val voices: List<VoiceEntry>,
    private val vocab: Map<String, Int>
) : VoiceModel {
    data class VoiceEntry(
        val id: String,
        val name: String,
        val baseName: String,
        val file: String,
        val enFile: String,
        val dim: Int
    )

    private val voiceCache = mutableMapOf<String, FloatArray>()
    private val englishVoiceCache = mutableMapOf<String, FloatArray>()

    override val sampleRate: Int = SAMPLE_RATE
    override val speakers: List<String> = voices.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return FloatArray(0)
        val entry = resolveVoice(speaker)
        g2p.learn(cleaned)
        val passages = g2p.passages(cleaned)
        if (passages.isEmpty()) return FloatArray(0)

        val baseVec = voiceCache.getOrPut(entry.id) { loadVoice(entry) }
        val enVec = englishVoiceCache.getOrPut(entry.id) { loadEnglishVoice(entry, baseVec) }

        val gap = (VietTinyG2p.PASSAGE_PAUSE_SECONDS * SAMPLE_RATE).toInt()
        val parts = ArrayList<FloatArray>(passages.size)
        for (passage in passages) {
            val ids = encodePhonemes(passage.phonemes)
            if (ids.size <= 2) continue
            val vec = if (passage.english) enVec else baseVec
            val rhythmOut = rhythmSession.run(
                mapOf(
                    "phonemes" to Tensor(longArrayOf(1L, ids.size.toLong()), longs = ids),
                    "voice_vec" to Tensor(longArrayOf(1L, vec.size.toLong()), floats = vec)
                ),
                listOf("hint", "log_dur")
            )
            val audio = stepper.synthesizeIds(
                ids = ids,
                voiceVec = vec,
                hint = rhythmOut["hint"],
                logDur = rhythmOut["log_dur"]
            )
            if (audio.isNotEmpty()) parts += audio
        }
        if (parts.isEmpty()) return FloatArray(0)

        val total = parts.sumOf { it.size } + gap * (parts.size - 1)
        val out = FloatArray(total)
        var at = 0
        parts.forEachIndexed { i, p ->
            if (i > 0) at += gap
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    override fun close() {
        acousticSession.close()
        rhythmSession.close()
        lettersSession?.close()
    }

    private fun resolveVoice(raw: String): VoiceEntry {
        val target = LEGACY_ALIASES[raw.lowercase()] ?: raw
        return voices.firstOrNull {
            it.name.equals(target, ignoreCase = true) ||
                it.baseName.equals(target, ignoreCase = true) ||
                it.id.equals(target, ignoreCase = true)
        } ?: voices.firstOrNull { it.id == DEFAULT_VOICE_ID } ?: voices.first()
    }

    private fun encodePhonemes(phonemes: String): LongArray {
        val ids = ArrayList<Long>(phonemes.length + 2)
        ids.add(0L)
        for (ch in phonemes) {
            vocab[ch.toString()]?.let { ids.add(it.toLong()) }
        }
        ids.add(0L)
        return ids.toLongArray()
    }

    private fun loadVoice(entry: VoiceEntry): FloatArray {
        val raw = KokoroModel.readFloat32Le(reader.read(entry.file))
        val targetDim = stepper.voiceDim.takeIf { it > 0 } ?: entry.dim
        require(raw.size == targetDim) {
            "Voice '${entry.id}' has ${raw.size} floats, expected $targetDim."
        }
        return raw
    }

    private fun loadEnglishVoice(entry: VoiceEntry, base: FloatArray): FloatArray {
        val prefixBytes = runCatching { reader.read(entry.enFile) }.getOrNull() ?: return base
        val prefix = KokoroModel.readFloat32Le(prefixBytes)
        if (prefix.isEmpty() || prefix.size > base.size) return base
        return base.copyOf().also { merged -> prefix.copyInto(merged, 0) }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val DEFAULT_VOICE_ID = "hai_dang"
        private const val DEFAULT_VOICE_DIM = 352
        private const val RHYTHM_MODEL_FILE = "viettiny_rhythm.onnx"
        private const val LETTERS_MODEL_FILE = "letters.onnx"
        private const val LEXICON_FILE = "lexicon.txt"
        private const val VOCAB_FILE = "vocab.json"
        private const val CONFIG_FILE = "config.json"
        private const val VOICES_INDEX_FILE = "voices/index.json"
        private const val SCHEMA_FILE = "onnx_io_schema.json"
        private val MODEL_CANDIDATES = listOf("viettiny_int8.onnx", "viettiny_fp32.onnx")
        private val LEGACY_ALIASES = mapOf("minh_quan" to "hai_dang")
        private val json = Json { ignoreUnknownKeys = true }

        /** Reads standardized Vietnamese speaker names (`Trúc Ly (Bắc)`, ...) without opening ONNX sessions. */
        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<String>? = try {
            val configText = runCatching { reader.read(CONFIG_FILE).decodeToString() }.getOrNull()
            parseVoices(reader.read(VOICES_INDEX_FILE).decodeToString(), configText)
                .map { it.name }
                .takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        /** Opens a VietTiny-TTS pack from [directory]. Returns `null` when required assets are missing. */
        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            nfc: (String) -> String,
            nfkd: (String) -> String = nfc,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): VietTinyModel? {
            if (!runtime.available()) return null
            var acoustic: ModelSession? = null
            var rhythm: ModelSession? = null
            var letters: ModelSession? = null
            return try {
                val modelFile = resolveModelFile(reader) ?: return null
                val configText = runCatching { reader.read(CONFIG_FILE).decodeToString() }.getOrNull()
                val voices = parseVoices(reader.read(VOICES_INDEX_FILE).decodeToString(), configText, nfc)
                if (voices.isEmpty()) return null
                val vocab = parseVocab(reader.read(VOCAB_FILE).decodeToString())
                if (vocab.isEmpty()) return null
                val lexicon = reader.read(LEXICON_FILE).decodeToString()
                val schemaText = reader.read(SCHEMA_FILE).decodeToString()
                val schema = OnnxIoSchema.parseSchemaFile(schemaText, modelFile) ?: return null

                acoustic = runtime.open("$directory/$modelFile")
                rhythm = runtime.open("$directory/$RHYTHM_MODEL_FILE")
                val hasLetters = runCatching { LETTERS_MODEL_FILE in reader.listFiles("") }.getOrDefault(false)
                if (hasLetters) {
                    letters = runCatching { runtime.open("$directory/$LETTERS_MODEL_FILE") }.getOrNull()
                }
                val stepper = ChotuOnnxStepper(
                    session = acoustic,
                    schema = schema,
                    chunkSize = 2,
                    lookahead = 160,
                    chunkGrowth = 8
                )
                val g2p = VietTinyG2p(lexicon, nfc = nfc, nfkd = nfkd, lettersSession = letters)
                VietTinyModel(acoustic, rhythm, letters, stepper, g2p, reader, voices, vocab)
            } catch (cancelled: CancellationException) {
                acoustic?.close()
                rhythm?.close()
                letters?.close()
                throw cancelled
            } catch (_: Exception) {
                acoustic?.close()
                rhythm?.close()
                letters?.close()
                null
            }
        }

        internal fun parseVoices(
            indexJson: String,
            configJson: String? = null,
            nfc: (String) -> String = { it }
        ): List<VoiceEntry> {
            val metaMap = configJson?.let { raw ->
                runCatching { json.parseToJsonElement(raw).jsonObject["voices"]?.jsonObject }.getOrNull()
            }
            val indexObj = json.parseToJsonElement(indexJson).jsonObject
            return indexObj.entries
                .sortedBy { it.value.jsonObject["id"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
                .map { (slug, value) ->
                    val obj = value.jsonObject
                    val meta = metaMap?.get(slug)?.jsonObject
                    val rawName = meta?.get("name")?.jsonPrimitive?.content ?: slug.replace('_', ' ')
                    val baseName = VietnameseVoiceNames.normalize(rawName, nfc)
                    val region = VietnameseVoiceNames.vietTinyRegionLabel(meta?.get("accent")?.jsonPrimitive?.content)
                    val displayName = if (region != null) "$baseName ($region)" else baseName
                    val file = obj["file"]?.jsonPrimitive?.content ?: "$slug.bin"
                    val dim = obj["dim"]?.jsonPrimitive?.intOrNull ?: DEFAULT_VOICE_DIM
                    VoiceEntry(
                        id = slug,
                        name = displayName,
                        baseName = baseName,
                        file = if (file.startsWith("voices/")) file else "voices/$file",
                        enFile = "voices/en/$slug.bin",
                        dim = dim
                    )
                }
        }

        private fun parseVocab(vocabJson: String): Map<String, Int> {
            val root = json.parseToJsonElement(vocabJson).jsonObject
            return root.entries.mapNotNull { (k, v) -> v.jsonPrimitive.intOrNull?.let { k to it } }.toMap()
        }

        private fun resolveModelFile(reader: PackFileReader): String? {
            val rootFiles = reader.listFiles("").toSet()
            for (candidate in MODEL_CANDIDATES) {
                if (candidate in rootFiles) return candidate
            }
            for (candidate in MODEL_CANDIDATES) {
                if (runCatching { reader.read(candidate).isNotEmpty() }.getOrDefault(false)) return candidate
            }
            return null
        }
    }
}
