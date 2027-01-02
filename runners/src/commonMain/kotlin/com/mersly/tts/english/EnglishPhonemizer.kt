package com.mersly.tts.english

/** Output phoneme inventory profile supported by native `uccharan-capi`. */
enum class EnglishPhonemeProfile(val value: String) {
    Kokoro("kokoro"),
    Piper("piper")
}

/**
 * Native English G2P bridge (backed by Rust `uccharan-capi` on Android/iOS).
 * Callers fall back to [MisakiEnglishPhonemizer] when [available] is false or [phonemize] returns null.
 */
interface EnglishPhonemizer {
    /** True when the native library can run on this platform/ABI. Never performs heavy loading. */
    fun available(): Boolean

    /** Converts English [text] into phonemes for [profile] (`en-gb` when [british], else `en-us`). */
    fun phonemize(text: String, british: Boolean, profile: EnglishPhonemeProfile): String?

    fun close() {}
}

/** Default no-op [EnglishPhonemizer] when no native `uccharan` library is wired. */
object NoEnglishPhonemizer : EnglishPhonemizer {
    override fun available(): Boolean = false

    override fun phonemize(text: String, british: Boolean, profile: EnglishPhonemeProfile): String? = null
}
