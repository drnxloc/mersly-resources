package com.mersly.tts.kokoro

import com.mersly.tts.splitSpeechSentences
import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import com.mersly.tts.VoiceModel
import com.mersly.tts.english.EnglishPhonemeProfile
import com.mersly.tts.english.EnglishPhonemizer
import com.mersly.tts.english.MisakiEnglishPhonemizer
import com.mersly.tts.english.NoEnglishPhonemizer
import com.mersly.tts.PackFileReader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.mersly.tts.systemFileSystem
import okio.Path.Companion.toPath
import kotlin.coroutines.cancellation.CancellationException

/**
 * Dynamic Kokoro-82M v1.0 English runner (`onnx-community/Kokoro-82M-v1.0-ONNX`, 24 kHz).
 * Discovers installed `.bin` voice tables and `.onnx` graphs dynamically so backend can add or swap voices/models
 * without rebuilding the mobile app. Uses `hexgrad/misaki` `us_gold.json` / `gb_gold.json` for US and UK IPA.
 */
class KokoroEnModel private constructor(
    private val session: ModelSession,
    private val reader: PackFileReader,
    private val voices: List<VoiceEntry>,
    private val vocab: Map<String, Int>,
    private val englishPhonemizer: EnglishPhonemizer = NoEnglishPhonemizer
) : VoiceModel {

    data class VoiceEntry(val id: String, val name: String, val file: String, val british: Boolean)

    private val styleCache = mutableMapOf<String, FloatArray>()
    private var usPhonemizer: MisakiEnglishPhonemizer? = null
    private var gbPhonemizer: MisakiEnglishPhonemizer? = null

    override val sampleRate: Int = SAMPLE_RATE
    override val speakers: List<String> = voices.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return FloatArray(0)
        val entry = voices.firstOrNull { it.name == speaker || it.id == speaker } ?: voices.first()
        val styleTable = styleCache.getOrPut(entry.id) { KokoroModel.readFloat32Le(reader.read(entry.file)) }
        val rows = styleTable.size / STYLE_DIM
        if (rows <= 0) return FloatArray(0)
        val chunks = splitSentences(cleaned)
        if (chunks.isEmpty()) return FloatArray(0)
        val parts = chunks.mapNotNull { chunk ->
            synthesizeChunk(chunk, entry.british, styleTable, rows).takeIf { it.isNotEmpty() }
        }
        if (parts.isEmpty()) return FloatArray(0)
        val gap = (GAP_SECONDS * SAMPLE_RATE).toInt()
        val out = FloatArray(parts.sumOf { it.size } + gap * (parts.size - 1))
        var at = 0
        parts.forEachIndexed { i, p ->
            if (i > 0) at += gap
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private fun phonemizerFor(british: Boolean): MisakiEnglishPhonemizer = if (british) {
        gbPhonemizer ?: loadLexicon(GB_LEXICON_FILE, US_LEXICON_FILE).also { gbPhonemizer = it }
    } else {
        usPhonemizer ?: loadLexicon(US_LEXICON_FILE, GB_LEXICON_FILE).also { usPhonemizer = it }
    }

    private fun loadLexicon(primary: String, fallback: String): MisakiEnglishPhonemizer =
        runCatching { MisakiEnglishPhonemizer.parse(reader.read(primary).decodeToString()) }
            .getOrElse { MisakiEnglishPhonemizer.parse(reader.read(fallback).decodeToString()) }

    private fun phonemize(text: String, british: Boolean): String {
        if (englishPhonemizer.available()) {
            val native = englishPhonemizer.phonemize(text, british, EnglishPhonemeProfile.Kokoro)
            if (!native.isNullOrBlank()) return native
        }
        return phonemizerFor(british).toKokoroPhonemes(text)
    }

    private suspend fun synthesizeChunk(
        text: String,
        british: Boolean,
        styleTable: FloatArray,
        rows: Int
    ): FloatArray {
        val ipa = phonemize(text, british)
        val tokenIds = ipa.mapNotNull { ch -> vocab[ch.toString()] }.take(MAX_TOKENS)
        if (tokenIds.isEmpty()) return FloatArray(0)
        val inputIds = LongArray(tokenIds.size + 2)
        for (i in tokenIds.indices) inputIds[i + 1] = tokenIds[i].toLong()

        val rowIndex = minOf(tokenIds.size, rows - 1).coerceAtLeast(0)
        val refStyle = FloatArray(STYLE_DIM) { c -> styleTable[rowIndex * STYLE_DIM + c] }

        val outputs = session.run(
            mapOf(
                "input_ids" to Tensor(longArrayOf(1L, inputIds.size.toLong()), longs = inputIds),
                "style" to Tensor(longArrayOf(1L, STYLE_DIM.toLong()), floats = refStyle),
                "speed" to Tensor(longArrayOf(1L), floats = floatArrayOf(1.0f))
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
        private const val TOKENIZER_FILE = "tokenizer.json"
        private const val VOICES_MANIFEST = "voices.json"
        private const val US_LEXICON_FILE = "us_gold.json"
        private const val GB_LEXICON_FILE = "gb_gold.json"
        private const val SAMPLE_RATE = 24_000
        private const val STYLE_DIM = 256
        private const val MAX_TOKENS = 510
        private const val GAP_SECONDS = 0.08

        fun readSpeakerNames(directory: String): List<String>? = discoverVoices(directory)
            .map { it.name }
            .takeIf { it.isNotEmpty() }

        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            englishPhonemizer: EnglishPhonemizer = NoEnglishPhonemizer
        ): KokoroEnModel? {
            if (!runtime.available()) return null
            var openedSession: ModelSession? = null
            return try {
                val voices = discoverVoices(directory, reader)
                if (voices.isEmpty()) return null
                val modelPath = discoverOnnxModel(directory) ?: return null
                val vocab = parseTokenizerVocab(reader.read(TOKENIZER_FILE).decodeToString())
                if (vocab.isEmpty()) return null
                openedSession = runtime.open(modelPath)
                KokoroEnModel(openedSession, reader, voices, vocab, englishPhonemizer)
            } catch (cancelled: CancellationException) {
                openedSession?.close()
                throw cancelled
            } catch (_: Exception) {
                openedSession?.close()
                null
            }
        }

        fun discoverVoices(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<VoiceEntry> {
            val fromManifest = runCatching {
                KokoroModel.parseVoices(reader.read(VOICES_MANIFEST).decodeToString()).map { v ->
                    VoiceEntry(v.id, v.name, v.file, british = v.id.startsWith("b", ignoreCase = true))
                }
            }.getOrNull()
            if (!fromManifest.isNullOrEmpty()) return fromManifest

            val voicesDir = "$directory/voices".toPath()
            if (!systemFileSystem().exists(voicesDir)) return emptyList()
            return runCatching {
                systemFileSystem().list(voicesDir)
                    .filter { it.name.endsWith(".bin", ignoreCase = true) }
                    .sortedBy { it.name.lowercase() }
                    .map { path ->
                        val id = path.name.removeSuffix(".bin")
                        VoiceEntry(
                            id = id,
                            name = formatVoiceName(id),
                            file = "voices/${path.name}",
                            british = id.startsWith("b", ignoreCase = true)
                        )
                    }
            }.getOrDefault(emptyList())
        }

        private fun discoverOnnxModel(directory: String): String? {
            val onnxDir = "$directory/onnx".toPath()
            val candidates = buildList {
                if (systemFileSystem().exists(onnxDir)) {
                    runCatching { systemFileSystem().list(onnxDir) }.getOrDefault(emptyList())
                        .filter { it.name.endsWith(".onnx", ignoreCase = true) }
                        .forEach { add(it) }
                }
                val root = directory.toPath()
                if (systemFileSystem().exists(root)) {
                    runCatching { systemFileSystem().list(root) }.getOrDefault(emptyList())
                        .filter { it.name.endsWith(".onnx", ignoreCase = true) }
                        .forEach { add(it) }
                }
            }
            return candidates.minByOrNull { it.name.lowercase() }?.toString()
        }

        fun formatVoiceName(id: String): String {
            val parts = id.split('_')
            val prefix = parts.firstOrNull().orEmpty().lowercase()
            val rawName = if (parts.size >= 2) parts.drop(1).joinToString(" ") else id
            val title = rawName.split(' ')
                .filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
            val accent = when {
                prefix.startsWith("a") -> "US"
                prefix.startsWith("b") -> "UK"
                else -> null
            }
            return if (accent != null) "$title ($accent)" else title
        }

        fun parseTokenizerVocab(json: String): Map<String, Int> {
            val root = Json.parseToJsonElement(json).jsonObject
            val vocabObj = root["model"]?.jsonObject?.get("vocab")?.jsonObject ?: root["vocab"]?.jsonObject
            return vocabObj.orEmpty().entries.associate { (k, v) -> k to v.jsonPrimitive.int }
        }

        private fun splitSentences(text: String): List<String> = splitSpeechSentences(text)
    }
}
