package com.mersly.tts.vieneu

/**
 * A G2P engine for the front-end tests: normalize lower-cases, phonemize returns its text unchanged (after the fake
 * punc_norm when asked), and punc_norm follows the D17 rule (under five words end in exactly one `.`, otherwise a
 * `.` is appended when the text lacks a final `,` `.` `!` `?`). The golden values were made with the same rules.
 */
internal class FakeG2p : G2pEngine {
    var error: String? = null
    var closed = false

    override fun normalize(text: String, puncNorm: Boolean): String? = fail() ?: text.lowercase()

    override fun phonemize(text: String, puncNorm: Boolean): String? =
        fail() ?: if (puncNorm) fakePuncNorm(text) else text

    override fun puncNorm(text: String): String? = fail() ?: fakePuncNorm(text)

    override fun lastError(): String? = error

    override fun close() {
        closed = true
    }

    private fun fail(): String? = null

    companion object {
        fun fakePuncNorm(text: String): String {
            val t = text.trim()
            if (t.isEmpty()) return ""
            return if (t.split(Regex("\\s+")).size < 5) {
                t.trimEnd('.', '!', '?', '…', ',') + "."
            } else if (t.last() in ",.!?") {
                t
            } else {
                "$t."
            }
        }
    }
}
