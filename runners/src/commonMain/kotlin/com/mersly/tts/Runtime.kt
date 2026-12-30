package com.mersly.tts

import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * A tensor handed to a model session. Exactly one of [floats] (float32), [longs] (int64), [ints] (int32) and [bools]
 * (bool) is set; it says the element type, so the runtime of a platform maps each field to its own ONNX type.
 */
class Tensor(
    val shape: LongArray,
    val floats: FloatArray? = null,
    val longs: LongArray? = null,
    val ints: IntArray? = null,
    val bools: BooleanArray? = null
)

interface ModelSession {
    suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor>

    fun close()
}

/** The inference library of the platform (ONNX Runtime). */
interface ModelRuntime {
    fun available(): Boolean

    suspend fun open(path: String): ModelSession
}

/** A loaded voice model. [synthesize] returns mono samples at [sampleRate]. */
interface VoiceModel {
    val sampleRate: Int
    val speakers: List<String>

    suspend fun synthesize(text: String, speaker: String): FloatArray

    suspend fun synthesize(text: String, speaker: String, language: String?): FloatArray =
        synthesize(text, speaker)

    fun close()
}

/** Reads files inside an installed voice pack directory. */
fun interface PackFileReader {
    fun read(path: String): ByteArray

    /** Lists regular file names inside [relativeDir], sorted alphabetically. */
    fun listFiles(relativeDir: String): List<String> = emptyList()
}

/** Platform system [FileSystem] accessor for KMP metadata compatibility. */
internal expect fun systemFileSystem(): FileSystem

/** Reads the files of a voice pack from the device's file system. */
class DirectoryPackFileReader(private val directory: String) : PackFileReader {
    override fun read(path: String): ByteArray =
        systemFileSystem().read("$directory/$path".toPath()) { readByteArray() }

    override fun listFiles(relativeDir: String): List<String> {
        val dir = "$directory/$relativeDir".toPath()
        val fs = systemFileSystem()
        val entries = fs.listOrNull(dir) ?: return emptyList()
        return entries
            .filter { entry -> fs.metadataOrNull(entry)?.isRegularFile == true }
            .map { it.name }
            .sorted()
    }
}

/** On-device descriptor for an installed optional voice, consumed by ONNX model runners. */
data class OptionalVoiceInstall(
    val packId: String,
    val voiceId: String,
    val name: String,
    val directory: String,
    val files: List<String>,
    val region: String? = null
)

/** Platform Unicode text normalization hooks used by TTS front-ends. */
interface TextNormalizer {
    fun nfc(text: String): String
    fun nfkd(text: String): String
}

/** Returns the default platform [TextNormalizer] implementation. */
expect fun defaultTextNormalizer(): TextNormalizer
