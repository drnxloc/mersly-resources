package com.mersly.tts.english

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Pure-Kotlin English text-to-IPA phonemiser backed by the official `hexgrad/misaki` gold lexicons
 * (`us_gold.json` for US English, `gb_gold.json` for British English) with morphological and OOV fallbacks.
 */
class MisakiEnglishPhonemizer private constructor(
    private val entries: Map<String, String>
) {
    /** Converts English [text] into Misaki phonemes matching Kokoro-82M v1.0 `tokenizer.json`. */
    fun toKokoroPhonemes(text: String): String {
        val out = StringBuilder(text.length * 2)
        val word = StringBuilder()

        fun flushWord() {
            if (word.isEmpty()) return
            val raw = word.toString()
            word.clear()
            val phon = lookupWord(raw)
            if (phon.isEmpty()) return
            if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            out.append(phon)
        }

        for (ch in text) {
            when {
                ch.isLetter() || ch == '\'' || ch == '\u2019' -> word.append(if (ch == '\u2019') '\'' else ch)
                ch == '-' && word.isNotEmpty() -> {
                    flushWord()
                }
                ch in KEEP_PUNCT -> {
                    flushWord()
                    out.append(ch)
                }
                ch.isWhitespace() -> flushWord()
                else -> flushWord()
            }
        }
        flushWord()
        return out.toString().trim()
    }

    /** Converts English [text] into espeak-compatible IPA for Rhasspy Piper `phoneme_id_map`. */
    fun toEspeakIpa(text: String): String = expandMisakiToEspeak(toKokoroPhonemes(text))

    private fun lookupWord(raw: String): String {
        val trimmed = raw.trim('\'')
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase()
        entries[trimmed]?.let { return it }
        entries[lower]?.let { return it }
        lookupMorphology(lower)?.let { return it }
        return fallbackLettersToIpa(lower)
    }

    private fun lookupMorphology(lower: String): String? {
        if (lower.endsWith("'s") && lower.length > 2) {
            entries[lower.dropLast(2)]?.let { return appendS(it) }
        }
        if (lower.endsWith("ies") && lower.length > 4) {
            entries[lower.dropLast(3) + "y"]?.let { return "${it}z" }
        }
        if (lower.endsWith("es") && lower.length > 3) {
            entries[lower.dropLast(2)]?.let { return "${it}ɪz" }
        }
        if (lower.endsWith("s") && lower.length > 2) {
            entries[lower.dropLast(1)]?.let { return appendS(it) }
        }
        if (lower.endsWith("ed") && lower.length > 3) {
            entries[lower.dropLast(2)]?.let { return appendEd(it) }
            entries[lower.dropLast(1)]?.let { return appendEd(it) }
        }
        if (lower.endsWith("ing") && lower.length > 4) {
            entries[lower.dropLast(3)]?.let { return "${it}ɪŋ" }
            entries[lower.dropLast(3) + "e"]?.let { return "${it}ɪŋ" }
        }
        return null
    }

    private fun appendS(stem: String): String = when (stem.lastOrNull()) {
        's', 'z', 'ʃ', 'ʒ', 'ʧ', 'ʤ' -> "${stem}ɪz"
        'p', 't', 'k', 'f', 'θ' -> "${stem}s"
        else -> "${stem}z"
    }

    private fun appendEd(stem: String): String = when (stem.lastOrNull()) {
        't', 'd' -> "${stem}ɪd"
        'p', 'k', 'f', 's', 'ʃ', 'ʧ', 'θ' -> "${stem}t"
        else -> "${stem}d"
    }

    private fun fallbackLettersToIpa(word: String): String {
        val out = StringBuilder(word.length)
        var i = 0
        while (i < word.length) {
            val ch = word[i]
            val next = word.getOrNull(i + 1)
            when {
                ch == 't' && next == 'h' -> {
                    out.append('θ')
                    i += 2
                }
                ch == 's' && next == 'h' -> {
                    out.append('ʃ')
                    i += 2
                }
                ch == 'c' && next == 'h' -> {
                    out.append('ʧ')
                    i += 2
                }
                ch == 'p' && next == 'h' -> {
                    out.append('f')
                    i += 2
                }
                ch == 'n' && next == 'g' -> {
                    out.append('ŋ')
                    i += 2
                }
                else -> {
                    out.append(
                        when (ch) {
                            'a' -> "æ"
                            'c' -> "k"
                            'e' -> "ɛ"
                            'g' -> "ɡ"
                            'i' -> "ɪ"
                            'j' -> "ʤ"
                            'o' -> "ɑ"
                            'q' -> "k"
                            'r' -> "ɹ"
                            'u' -> "ʌ"
                            'x' -> "ks"
                            'y' -> "i"
                            '\'' -> ""
                            else -> ch.toString()
                        }
                    )
                    i++
                }
            }
        }
        return out.toString()
    }

    companion object {
        private val KEEP_PUNCT = setOf(',', '.', '!', '?', ';', ':')

        fun parse(lexiconJson: String): MisakiEnglishPhonemizer {
            val root = Json.parseToJsonElement(lexiconJson).jsonObject
            val map = HashMap<String, String>(root.size)
            for ((key, value) in root) {
                val phon = when (value) {
                    is JsonPrimitive -> value.content
                    is JsonObject -> (value["DEFAULT"] as? JsonPrimitive)?.content
                        ?: value.values.firstNotNullOfOrNull { (it as? JsonPrimitive)?.content }
                    else -> null
                }
                if (!phon.isNullOrBlank()) map[key] = phon
            }
            return MisakiEnglishPhonemizer(map)
        }

        fun expandMisakiToEspeak(misaki: String): String = buildString(misaki.length + 16) {
            for (ch in misaki) {
                when (ch) {
                    'A' -> append("eɪ")
                    'I' -> append("aɪ")
                    'O' -> append("oʊ")
                    'Q' -> append("əʊ")
                    'W' -> append("aʊ")
                    'Y' -> append("ɔɪ")
                    'T' -> append('ɾ')
                    'ᵊ' -> append('ə')
                    'ʧ' -> append("tʃ")
                    'ʤ' -> append("dʒ")
                    'ʦ' -> append("ts")
                    'ʣ' -> append("dz")
                    'g' -> append('ɡ')
                    else -> append(ch)
                }
            }
        }
    }
}
