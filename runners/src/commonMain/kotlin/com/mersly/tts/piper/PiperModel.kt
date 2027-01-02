package com.mersly.tts.piper

import com.mersly.tts.OptionalVoiceInstall
import com.mersly.tts.splitSpeechSentences
import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import com.mersly.tts.VoiceModel
import com.mersly.tts.mersly.ViIpaPhonemizer
import com.mersly.tts.PackFileReader
import com.mersly.tts.VietnameseVoiceNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.mersly.tts.systemFileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.coroutines.cancellation.CancellationException

/**
 * Multi-voice Piper TTS Vietnamese runner (`nghimestudio` / Rhasspy VITS ONNX INT8 & FP32).
 * Merges bundled `voices.json` entries with installed optional add-on voices, loads per-voice `<voice>.onnx.json`
 * when present (falling back to pack `config.json`), forwards Vietnamese `region` (`bac`/`trung`/`nam`) to
 * [ViIpaPhonemizer], and supplies an optional `sid` tensor when `num_speakers > 1`.
 */
class PiperModel private constructor(
    private val runtime: ModelRuntime,
    private val voices: List<VoiceEntry>,
    private val defaultConfig: Config,
    private val normalizer: NghiVietNormalizer,
    private val readConfigText: (String) -> String?
) : VoiceModel {

    data class VoiceEntry(
        val id: String,
        val name: String,
        val file: String,
        val modelPath: String = file,
        val configPath: String? = null,
        val region: String = DEFAULT_REGION,
        val speakerId: Int? = null
    )

    class Config(
        val sampleRate: Int,
        val noiseScale: Float,
        val lengthScale: Float,
        val noiseW: Float,
        val phonemeIdMap: Map<String, List<Int>>,
        val numSpeakers: Int = 1
    )

    private var activeVoiceKey: String? = null
    private var activeSession: ModelSession? = null
    private var activeConfig: Config? = null

    override val sampleRate: Int get() = activeConfig?.sampleRate ?: defaultConfig.sampleRate
    override val speakers: List<String> = voices.map { it.name }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val cleaned = normalizer.normalize(text).trim()
        if (cleaned.isEmpty()) return FloatArray(0)
        val entry = voices.firstOrNull { it.name == speaker || it.id == speaker } ?: voices.first()
        val (session, config) = ensureVoice(entry)
        val chunks = splitSentences(cleaned)
        if (chunks.isEmpty()) return FloatArray(0)
        val parts = chunks.mapNotNull { chunk ->
            synthesizeChunk(session, config, entry, chunk).takeIf { it.isNotEmpty() }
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

    private suspend fun ensureVoice(entry: VoiceEntry): Pair<ModelSession, Config> {
        val key = "${entry.id}:${entry.modelPath}"
        val existingSession = activeSession
        val existingConfig = activeConfig
        if (activeVoiceKey == key && existingSession != null && existingConfig != null) {
            return existingSession to existingConfig
        }
        activeSession?.close()
        activeSession = null
        activeConfig = null
        activeVoiceKey = null
        val config = entry.configPath
            ?.let { path -> readConfigText(path)?.let { raw -> runCatching { parseConfig(raw) }.getOrNull() } }
            ?: defaultConfig
        val opened = runtime.open(entry.modelPath)
        activeSession = opened
        activeConfig = config
        activeVoiceKey = key
        return opened to config
    }

    private suspend fun synthesizeChunk(
        session: ModelSession,
        config: Config,
        entry: VoiceEntry,
        text: String
    ): FloatArray {
        val ipa = ViIpaPhonemizer.toIpa(text, entry.region, skipNormalize = true)
        val idArray = ViIpaPhonemizer.encodeIds(ipa, config.phonemeIdMap)
        if (idArray.size <= 2) return FloatArray(0)
        val inputs = buildMap {
            put("input", Tensor(longArrayOf(1L, idArray.size.toLong()), longs = idArray))
            put("input_lengths", Tensor(longArrayOf(1L), longs = longArrayOf(idArray.size.toLong())))
            put(
                "scales",
                Tensor(
                    longArrayOf(3L),
                    floats = floatArrayOf(config.noiseScale, config.lengthScale, config.noiseW)
                )
            )
            if (config.numSpeakers > 1) {
                put("sid", Tensor(longArrayOf(1L), longs = longArrayOf((entry.speakerId ?: 0).toLong())))
            }
        }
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
        activeVoiceKey = null
    }

    companion object {
        private const val VOICES_FILE = "voices.json"
        private const val CONFIG_FILE = "config.json"
        private const val ACRONYMS_FILE = "acronyms.csv"
        private const val NON_VIETNAMESE_WORDS_FILE = "non-vietnamese-words.csv"
        private const val DEFAULT_REGION = "bac"
        private const val GAP_SECONDS = 0.12

        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            optionalVoices: List<OptionalVoiceInstall> = emptyList()
        ): List<String>? = try {
            mergeVoices(directory, parseVoices(reader.read(VOICES_FILE).decodeToString()), optionalVoices)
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
            optionalVoices: List<OptionalVoiceInstall> = emptyList(),
            readExternalText: (String) -> String? = ::readSystemTextOrNull
        ): PiperModel? = try {
            val bundled = parseVoices(reader.read(VOICES_FILE).decodeToString())
            val voices = mergeVoices(directory, bundled, optionalVoices)
            if (voices.isEmpty()) return null
            val config = parseConfig(reader.read(CONFIG_FILE).decodeToString())
            val configReader: (String) -> String? = { path ->
                val relPrefix = directory.trimEnd('/') + "/"
                if (path.startsWith(relPrefix)) {
                    val rel = path.removePrefix(relPrefix)
                    runCatching { reader.read(rel).decodeToString() }.getOrNull() ?: readExternalText(path)
                } else {
                    readExternalText(path)
                }
            }
            val normalizer = NghiVietNormalizer(
                nfc = nfc,
                acronymsCsvProvider = { runCatching { reader.read(ACRONYMS_FILE).decodeToString() }.getOrNull() },
                nonVietnameseCsvProvider = {
                    runCatching { reader.read(NON_VIETNAMESE_WORDS_FILE).decodeToString() }.getOrNull()
                }
            )
            PiperModel(runtime, voices, config, normalizer, configReader)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        fun mergeVoices(
            directory: String,
            bundled: List<VoiceEntry>,
            optionalVoices: List<OptionalVoiceInstall>
        ): List<VoiceEntry> {
            val cleanDir = directory.trimEnd('/')
            val resolvedBundled = bundled.map { v ->
                val modelPath = "$cleanDir/${v.file}"
                v.copy(modelPath = modelPath, configPath = "$modelPath.json")
            }
            val seenIds = resolvedBundled.map { it.id.lowercase() }.toMutableSet()
            val resolvedOptional = optionalVoices.mapNotNull { opt ->
                if (!seenIds.add(opt.voiceId.lowercase())) return@mapNotNull null
                val onnx = opt.files.firstOrNull { it.endsWith(".onnx", ignoreCase = true) } ?: return@mapNotNull null
                val siblingJson = opt.files.firstOrNull { it.equals("$onnx.json", ignoreCase = true) }
                    ?: opt.files.firstOrNull { it.endsWith(".onnx.json", ignoreCase = true) }
                val optDir = opt.directory.trimEnd('/')
                VoiceEntry(
                    id = opt.voiceId,
                    name = VietnameseVoiceNames.normalize(opt.name, nfc = { it }),
                    file = onnx,
                    modelPath = "$optDir/$onnx",
                    configPath = siblingJson?.let { "$optDir/$it" },
                    region = opt.region?.takeIf { it.isNotBlank() } ?: DEFAULT_REGION
                )
            }
            return resolvedBundled + resolvedOptional
        }

        fun parseVoices(json: String): List<VoiceEntry> {
            val root = Json.parseToJsonElement(json).jsonObject
            return root["voices"]?.jsonArray.orEmpty().mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.content ?: id
                val file = o["file"]?.jsonPrimitive?.content ?: "$id.onnx"
                val region = o["region"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: DEFAULT_REGION
                val speakerId = o["speaker_id"]?.jsonPrimitive?.intOrNull ?: o["speakerId"]?.jsonPrimitive?.intOrNull
                val display = VietnameseVoiceNames.normalize(name, nfc = { it })
            VoiceEntry(id = id, name = display, file = file, region = region, speakerId = speakerId)
            }
        }

        fun parseConfig(json: String): Config {
            val root = Json.parseToJsonElement(json).jsonObject
            val sr = root["audio"]?.jsonObject?.get("sample_rate")?.jsonPrimitive?.int ?: 22050
            val inf = root["inference"]?.jsonObject
            val noiseScale = inf?.get("noise_scale")?.jsonPrimitive?.float ?: 0.667f
            val lengthScale = inf?.get("length_scale")?.jsonPrimitive?.float ?: 1.0f
            val noiseW = inf?.get("noise_w")?.jsonPrimitive?.float ?: 0.8f
            val numSpeakers = root["num_speakers"]?.jsonPrimitive?.intOrNull ?: 1
            val map = root.getValue("phoneme_id_map").jsonObject.entries.associate { (k, v) ->
                k to v.jsonArray.map { it.jsonPrimitive.int }
            }
            return Config(sr, noiseScale, lengthScale, noiseW, map, numSpeakers)
        }

        private fun readSystemTextOrNull(path: String): String? = runCatching {
            val okioPath = path.toPath()
            if (!systemFileSystem().exists(okioPath)) null else systemFileSystem().read(okioPath) { readUtf8() }
        }.getOrNull()

        private fun splitSentences(text: String): List<String> = splitSpeechSentences(text)
    }
}
