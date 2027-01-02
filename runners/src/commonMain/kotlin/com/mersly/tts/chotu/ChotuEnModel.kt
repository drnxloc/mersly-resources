package com.mersly.tts.chotu

import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.PackFileReader
import com.mersly.tts.VoiceModel
import com.mersly.tts.english.EnglishPhonemeProfile
import com.mersly.tts.english.EnglishPhonemizer
import com.mersly.tts.english.MisakiEnglishPhonemizer
import com.mersly.tts.english.NoEnglishPhonemizer
import com.mersly.tts.kokoro.KokoroEnModel
import com.mersly.tts.kokoro.KokoroModel
import com.mersly.tts.splitSpeechSentences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException

/**
 * Chotu-TTS v0.3 English ONNX runner (`KingNish/Chotu-TTS-v0.3`, Apache-2.0, 24 kHz, 8 US/UK voices).
 *
 * Uses native Rust `uccharan-capi` through [englishPhonemizer] with the `kokoro` profile when available,
 * falling back to [MisakiEnglishPhonemizer] only if `us_gold.json` or `gb_gold.json` exist in the pack.
 */
class ChotuEnModel private constructor(
    private val session: ModelSession,
    private val stepper: ChotuOnnxStepper,
    private val reader: PackFileReader,
    private val voices: List<VoiceEntry>,
    private val vocab: Map<String, Int>,
    private val englishPhonemizer: EnglishPhonemizer
) : VoiceModel {
    data class VoiceEntry(
        val id: String,
        val name: String,
        val file: String,
        val british: Boolean,
        val dim: Int
    )

    private val voiceCache = mutableMapOf<String, FloatArray>()
    private var usMisaki: MisakiEnglishPhonemizer? = null
    private var gbMisaki: MisakiEnglishPhonemizer? = null

    override val sampleRate: Int = SAMPLE_RATE
    override val speakers: List<String> = voices.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return FloatArray(0)
        val entry = voices.firstOrNull {
            it.name.equals(speaker, ignoreCase = true) || it.id.equals(speaker, ignoreCase = true)
        } ?: voices.first()
        val voiceVec = voiceCache.getOrPut(entry.id) { loadVoice(entry) }
        val chunks = splitSpeechSentences(cleaned)
        if (chunks.isEmpty()) return FloatArray(0)

        val parts = chunks.mapNotNull { sentence ->
            val ipa = phonemize(sentence, entry.british)
            val ids = encodeIpa(ipa)
            if (ids.size <= 2) return@mapNotNull null
            stepper.synthesizeIds(ids, voiceVec).takeIf { it.isNotEmpty() }
        }
        if (parts.isEmpty()) return FloatArray(0)

        val gap = (GAP_SECONDS * SAMPLE_RATE).toInt()
        val out = FloatArray(parts.sumOf { it.size } + gap * (parts.size - 1))
        var at = 0
        parts.forEachIndexed { index, part ->
            if (index > 0) at += gap
            part.copyInto(out, at)
            at += part.size
        }
        return out
    }

    override fun close() = session.close()

    private fun phonemize(text: String, british: Boolean): String {
        if (englishPhonemizer.available()) {
            val native = englishPhonemizer.phonemize(text, british, EnglishPhonemeProfile.Kokoro)
            if (!native.isNullOrBlank()) return native
        }
        val fallback = misakiFor(british) ?: return ""
        return fallback.toKokoroPhonemes(text)
    }

    private fun misakiFor(british: Boolean): MisakiEnglishPhonemizer? {
        if (british) {
            if (gbMisaki != null) return gbMisaki
            return loadMisaki(GB_LEXICON_FILE, US_LEXICON_FILE)?.also { gbMisaki = it }
        }
        if (usMisaki != null) return usMisaki
        return loadMisaki(US_LEXICON_FILE, GB_LEXICON_FILE)?.also { usMisaki = it }
    }

    private fun loadMisaki(primary: String, fallback: String): MisakiEnglishPhonemizer? {
        val raw = runCatching { reader.read(primary).decodeToString() }.getOrNull()
            ?: runCatching { reader.read(fallback).decodeToString() }.getOrNull()
            ?: return null
        return runCatching { MisakiEnglishPhonemizer.parse(raw) }.getOrNull()
    }

    private fun encodeIpa(ipa: String): LongArray {
        val ids = ArrayList<Long>(ipa.length + 2)
        ids.add(0L)
        for (ch in ipa) {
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

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val GAP_SECONDS = 0.08
        private const val DEFAULT_VOICE_DIM = 224
        private const val SCHEMA_FILE = "onnx_io_schema.json"
        private const val CONFIG_FILE = "config.json"
        private const val VOCAB_FILE = "vocab.json"
        private const val VOICES_INDEX_FILE = "voices/index.json"
        private const val US_LEXICON_FILE = "us_gold.json"
        private const val GB_LEXICON_FILE = "gb_gold.json"
        private val MODEL_CANDIDATES = listOf(
            "chotu_tts_v0_3_int8_mm.onnx",
            "chotu_tts_v0_3_int8_all.onnx",
            "chotu_tts_v0_3_fp32.onnx"
        )
        private val json = Json { ignoreUnknownKeys = true }

        /** Reads speaker names from `voices/index.json` without opening ONNX sessions. */
        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<String>? = try {
            parseVoices(reader.read(VOICES_INDEX_FILE).decodeToString())
                .map { it.name }
                .takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        /** Opens a Chotu-TTS v0.3 pack from [directory]. Returns `null` when required assets are missing. */
        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            englishPhonemizer: EnglishPhonemizer = NoEnglishPhonemizer
        ): ChotuEnModel? {
            if (!runtime.available()) return null
            var session: ModelSession? = null
            return try {
                val modelFile = resolveModelFile(reader) ?: return null
                val voices = parseVoices(reader.read(VOICES_INDEX_FILE).decodeToString())
                if (voices.isEmpty()) return null
                val vocab = parseVocab(reader.read(VOCAB_FILE).decodeToString())
                if (vocab.isEmpty()) return null
                val schema = loadSchema(reader, modelFile) ?: return null

                session = runtime.open("$directory/$modelFile")
                val stepper = ChotuOnnxStepper(
                    session = session,
                    schema = schema,
                    chunkSize = 2,
                    lookahead = 2,
                    chunkGrowth = 8
                )
                ChotuEnModel(session, stepper, reader, voices, vocab, englishPhonemizer)
            } catch (cancelled: CancellationException) {
                session?.close()
                throw cancelled
            } catch (_: Exception) {
                session?.close()
                null
            }
        }

        internal fun parseVoices(indexJson: String): List<VoiceEntry> {
            val root = json.parseToJsonElement(indexJson).jsonObject
            return root.entries
                .sortedBy { it.value.jsonObject["id"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
                .map { (slug, value) ->
                    val obj = value.jsonObject
                    val file = obj["file"]?.jsonPrimitive?.content ?: "$slug.bin"
                    val dim = obj["dim"]?.jsonPrimitive?.intOrNull ?: DEFAULT_VOICE_DIM
                    VoiceEntry(
                        id = slug,
                        name = KokoroEnModel.formatVoiceName(slug),
                        file = if (file.startsWith("voices/")) file else "voices/$file",
                        british = slug.startsWith("bf_", ignoreCase = true) || slug.startsWith("bm_", ignoreCase = true),
                        dim = dim
                    )
                }
        }

        internal fun parseVocab(vocabJson: String): Map<String, Int> {
            val root = json.parseToJsonElement(vocabJson).jsonObject
            return root.entries.mapNotNull { (k, v) -> v.jsonPrimitive.intOrNull?.let { k to it } }.toMap()
        }

        private fun resolveModelFile(reader: PackFileReader): String? {
            val rootFiles = reader.listFiles("").toSet()
            for (candidate in MODEL_CANDIDATES) {
                if (candidate in rootFiles) return candidate
            }
            val anyChotu = rootFiles.firstOrNull {
                it.startsWith("chotu", ignoreCase = true) && it.endsWith(".onnx", ignoreCase = true)
            }
            if (anyChotu != null) return anyChotu
            // Fallback for virtual PackFileReaders that do not implement listFiles.
            for (candidate in MODEL_CANDIDATES) {
                if (runCatching { reader.read(candidate).isNotEmpty() }.getOrDefault(false)) return candidate
            }
            return null
        }

        private fun loadSchema(reader: PackFileReader, modelFile: String): OnnxIoSchema? {
            val schemaText = runCatching { reader.read(SCHEMA_FILE).decodeToString() }.getOrNull()
            if (schemaText != null) {
                OnnxIoSchema.parseSchemaFile(schemaText, modelFile)?.let { return it }
            }
            val configText = runCatching { reader.read(CONFIG_FILE).decodeToString() }.getOrNull()
            if (configText != null) {
                OnnxIoSchema.parseFromConfig(configText)?.let { return it }
            }
            return null
        }
    }
}
