package com.mersly.tts.piper

import com.mersly.tts.OptionalVoiceInstall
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
import com.mersly.tts.mersly.ViIpaPhonemizer
import com.mersly.tts.PackFileReader
import com.mersly.tts.systemFileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.coroutines.cancellation.CancellationException

/**
 * Dynamic Rhasspy Piper English ONNX runner (`rhasspy/piper-voices`, 22.05 kHz).
 * Recursively discovers installed `.onnx` + sibling `.onnx.json` voice pairs (or `voices.json`) so backend
 * can add or swap Piper English voices without rebuilding the mobile app.
 */
class PiperEnModel private constructor(
    private val directory: String,
    private val runtime: ModelRuntime,
    private val reader: PackFileReader,
    private val voices: List<VoiceEntry>,
    private val englishPhonemizer: EnglishPhonemizer = NoEnglishPhonemizer
) : VoiceModel {

    data class VoiceEntry(
        val id: String,
        val name: String,
        val modelFile: String,
        val configFile: String,
        val british: Boolean,
        val absolute: Boolean = false
    )

    private var activeId: String? = null
    private var activeSession: ModelSession? = null
    private var activeConfig: PiperModel.Config? = null
    private var usPhonemizer: MisakiEnglishPhonemizer? = null
    private var gbPhonemizer: MisakiEnglishPhonemizer? = null

    override val sampleRate: Int = DEFAULT_SAMPLE_RATE
    override val speakers: List<String> = voices.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return FloatArray(0)
        val entry = voices.firstOrNull { it.name == speaker || it.id == speaker } ?: voices.first()
        val (session, config) = ensureVoice(entry)
        val chunks = splitSentences(cleaned)
        if (chunks.isEmpty()) return FloatArray(0)
        val ipaLines = chunks.flatMap { chunk -> phonemizeLines(chunk, entry.british) }
        val parts = ipaLines.mapNotNull { ipa ->
            synthesizeIpa(session, config, ipa).takeIf { it.isNotEmpty() }
        }
        if (parts.isEmpty()) return FloatArray(0)
        val gap = (GAP_SECONDS * config.sampleRate).toInt()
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

    private suspend fun ensureVoice(entry: VoiceEntry): Pair<ModelSession, PiperModel.Config> {
        val currentSession = activeSession
        val currentConfig = activeConfig
        if (activeId == entry.id && currentSession != null && currentConfig != null) {
            return currentSession to currentConfig
        }
        activeSession?.close()
        activeSession = null
        activeConfig = null
        activeId = null
        val configText = if (entry.absolute) {
            systemFileSystem().read(entry.configFile.toPath()) { readUtf8() }
        } else {
            reader.read(entry.configFile).decodeToString()
        }
        val config = PiperModel.parseConfig(configText)
        val modelPath = if (entry.absolute) entry.modelFile else "$directory/${entry.modelFile}"
        val session = runtime.open(modelPath)
        activeSession = session
        activeConfig = config
        activeId = entry.id
        return session to config
    }

    internal fun phonemizeLines(text: String, british: Boolean): List<String> {
        if (englishPhonemizer.available()) {
            val native = englishPhonemizer.phonemize(text, british, EnglishPhonemeProfile.Piper)
            if (!native.isNullOrBlank()) {
                // Native uccharan emits one sentence per line for the "piper" profile; preserve sentence gaps.
                val lines = native.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                if (lines.isNotEmpty()) return lines
            }
        }
        val ipa = phonemizerFor(british).toEspeakIpa(text).trim()
        return if (ipa.isEmpty()) emptyList() else listOf(ipa)
    }

    private suspend fun synthesizeIpa(
        session: ModelSession,
        config: PiperModel.Config,
        ipa: String
    ): FloatArray {
        val idArray = ViIpaPhonemizer.encodeIds(ipa, config.phonemeIdMap)
        if (idArray.size <= 2) return FloatArray(0)
        val inputs = mapOf(
            "input" to Tensor(longArrayOf(1L, idArray.size.toLong()), longs = idArray),
            "input_lengths" to Tensor(longArrayOf(1L), longs = longArrayOf(idArray.size.toLong())),
            "scales" to Tensor(
                longArrayOf(3L),
                floats = floatArrayOf(config.noiseScale, config.lengthScale, config.noiseW)
            )
        )
        val raw = session.run(inputs, listOf("output")).getValue("output").floats ?: return FloatArray(0)
        return FloatArray(raw.size) { i ->
            val v = raw[i]
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
    }

    override fun close() {
        activeSession?.close()
        activeSession = null
        activeConfig = null
        activeId = null
    }

    companion object {
        private const val VOICES_MANIFEST = "voices.json"
        private const val US_LEXICON_FILE = "us_gold.json"
        private const val GB_LEXICON_FILE = "gb_gold.json"
        private const val DEFAULT_SAMPLE_RATE = 22_050
        private const val GAP_SECONDS = 0.12

        fun readSpeakerNames(
            directory: String,
            optionalVoices: List<OptionalVoiceInstall> = emptyList()
        ): List<String>? = discoverVoices(directory, optionalVoices = optionalVoices)
            .map { it.name }
            .takeIf { it.isNotEmpty() }

        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            optionalVoices: List<OptionalVoiceInstall> = emptyList(),
            englishPhonemizer: EnglishPhonemizer = NoEnglishPhonemizer
        ): PiperEnModel? {
            if (!runtime.available()) return null
            return try {
                val voices = discoverVoices(directory, reader, optionalVoices)
                if (voices.isEmpty()) return null
                PiperEnModel(directory, runtime, reader, voices, englishPhonemizer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

        fun discoverVoices(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            optionalVoices: List<OptionalVoiceInstall> = emptyList()
        ): List<VoiceEntry> {
            val bundled = discoverBundledVoices(directory, reader)
            val seenIds = bundled.map { it.id.lowercase() }.toMutableSet()
            val optionals = optionalVoices.mapNotNull { opt ->
                if (!seenIds.add(opt.voiceId.lowercase())) return@mapNotNull null
                val onnx = opt.files.firstOrNull { it.endsWith(".onnx", ignoreCase = true) } ?: return@mapNotNull null
                val json = opt.files.firstOrNull { it.equals("$onnx.json", ignoreCase = true) }
                    ?: opt.files.firstOrNull { it.endsWith(".onnx.json", ignoreCase = true) }
                    ?: return@mapNotNull null
                val optDir = opt.directory.trimEnd('/')
                VoiceEntry(
                    id = opt.voiceId,
                    name = opt.name,
                    modelFile = "$optDir/$onnx",
                    configFile = "$optDir/$json",
                    british = isBritishId(opt.voiceId) || isBritishId(onnx),
                    absolute = true
                )
            }
            return bundled + optionals
        }

        private fun discoverBundledVoices(
            directory: String,
            reader: PackFileReader
        ): List<VoiceEntry> {
            val fromManifest = runCatching {
                PiperModel.parseVoices(reader.read(VOICES_MANIFEST).decodeToString()).map { v ->
                    VoiceEntry(
                        id = v.id,
                        name = v.name,
                        modelFile = v.file,
                        configFile = "${v.file}.json",
                        british = isBritishId(v.id)
                    )
                }
            }.getOrNull()
            if (!fromManifest.isNullOrEmpty()) return fromManifest

            val root = directory.toPath()
            if (!systemFileSystem().exists(root)) return emptyList()
            val found = mutableListOf<VoiceEntry>()
            val prefix = root.toString().trimEnd('/') + "/"
            collectOnnxModels(root) { path ->
                val configPath = "${path}.json".toPath()
                if (!systemFileSystem().exists(configPath)) return@collectOnnxModels
                val rel = path.toString().removePrefix(prefix)
                val id = path.name.removeSuffix(".onnx")
                found.add(
                    VoiceEntry(
                        id = id,
                        name = formatPiperVoiceName(id),
                        modelFile = rel,
                        configFile = "$rel.json",
                        british = isBritishId(id)
                    )
                )
            }
            return found.sortedBy { it.name.lowercase() }
        }

        private fun collectOnnxModels(dir: Path, onFile: (Path) -> Unit) {
            val children = runCatching { systemFileSystem().list(dir) }.getOrDefault(emptyList())
            for (child in children) {
                val meta = runCatching { systemFileSystem().metadataOrNull(child) }.getOrNull() ?: continue
                when {
                    meta.isDirectory -> collectOnnxModels(child, onFile)
                    child.name.endsWith(".onnx", ignoreCase = true) -> onFile(child)
                }
            }
        }

        private fun isBritishId(id: String): Boolean {
            val lower = id.lowercase()
            return lower.startsWith("en_gb") || lower.startsWith("en-gb") || lower.contains("_gb")
        }

        fun formatPiperVoiceName(id: String): String {
            val parts = id.split('-')
            val locale = parts.firstOrNull().orEmpty().lowercase()
            val speakerRaw = parts.getOrNull(1).orEmpty().ifBlank { id }
            val title = speakerRaw.split('_')
                .filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
            val region = when {
                locale.endsWith("_us") -> "US"
                locale.endsWith("_gb") -> "UK"
                else -> null
            }
            return if (region != null) "$title ($region)" else title
        }

        private fun splitSentences(text: String): List<String> = splitSpeechSentences(text)
    }
}
