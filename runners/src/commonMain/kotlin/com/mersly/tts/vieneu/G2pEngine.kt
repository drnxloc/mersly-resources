package com.mersly.tts.vieneu

/**
 * The Vietnamese and English text-to-phoneme library (sea-g2p, a Rust crate) behind a port. One engine belongs to
 * one open model and is used only on the inference dispatcher, one call at a time.
 */
interface G2pEngine {
    /** Null when the library reports an error; the reason goes to [lastError]. */
    fun normalize(text: String, puncNorm: Boolean): String?

    /** Normalises, then converts to phonemes. Null on an error, see [lastError]. */
    fun phonemize(text: String, puncNorm: Boolean): String?

    /** Fixes the final punctuation: under five words end in exactly one `.`, longer text gets a `.` when it has none. */
    fun puncNorm(text: String): String?

    /** The message of the last failed call on this thread; read it right after the failure, in the same block. */
    fun lastError(): String?

    fun close()
}

interface G2pLoader {
    /** False when the native library is missing for this phone; never loads anything. */
    fun available(): Boolean

    /** Loads the library on first use and opens the dictionary; null on any failure. */
    fun open(dictionaryPath: String): G2pEngine?
}

/** The loader of a phone without the library. */
object NoG2pLoader : G2pLoader {
    override fun available(): Boolean = false

    override fun open(dictionaryPath: String): G2pEngine? = null
}

// The ports return null on a failure; the front-end turns that into an error carrying the library's message.
fun G2pEngine.fail(call: String): Nothing = error("sea-g2p $call failed: ${lastError()}")

fun G2pEngine.mustNormalize(text: String): String = normalize(text, puncNorm = false) ?: fail("normalize")

fun G2pEngine.mustPuncNorm(text: String): String = puncNorm(text) ?: fail("puncNorm")
