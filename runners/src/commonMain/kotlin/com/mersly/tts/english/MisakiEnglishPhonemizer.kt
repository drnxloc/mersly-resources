package com.mersly.tts.english

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Pure-Kotlin English text-to-IPA phonemiser backed by the official `hexgrad/misaki` gold lexicons
 * (`us_gold.json` for US English, `gb_gold.json` for British English) with text normalization,
 * contextual heteronym disambiguation, ALL-CAPS initialism spelling, extended morphology, and
 * upgraded OOV cluster rules.
 */
class MisakiEnglishPhonemizer private constructor(
    private val entries: Map<String, String>,
    private val posEntries: Map<String, Map<String, String>> = emptyMap()
) {
    /** Converts English [text] into Misaki phonemes matching Kokoro-82M v1.0 `tokenizer.json`. */
    fun toKokoroPhonemes(text: String): String {
        val normalized = EnglishTextNormalizer.normalize(text, preservePausePunct = true)
        if (normalized.isEmpty()) return ""

        val tokens = tokenize(normalized)
        val wordIndices = tokens.indices.filter { tokens[it] is Token.Word }
        val out = StringBuilder(normalized.length * 2)

        var wordPos = 0
        for (idx in tokens.indices) {
            when (val token = tokens[idx]) {
                is Token.Punct -> out.append(token.value)
                is Token.Word -> {
                    val prevWord = wordIndices.getOrNull(wordPos - 1)?.let { (tokens[it] as Token.Word).lower }
                    val nextWord = wordIndices.getOrNull(wordPos + 1)?.let { (tokens[it] as Token.Word).lower }
                    wordPos++
                    val phon = lookupWord(token.raw, prevWord, nextWord)
                    if (phon.isEmpty()) continue
                    if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                    out.append(phon)
                }
            }
        }
        return out.toString().trim()
    }

    /** Converts English [text] into espeak-compatible IPA for Rhasspy Piper `phoneme_id_map`. */
    fun toEspeakIpa(text: String): String = expandMisakiToEspeak(toKokoroPhonemes(text))

    private fun tokenize(text: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val word = StringBuilder()

        fun flushWord() {
            if (word.isEmpty()) return
            val raw = word.toString()
            word.clear()
            tokens.add(Token.Word(raw, raw.trim('\'').lowercase()))
        }

        for (ch in text) {
            when {
                ch.isLetter() || ch == '\'' || ch == '\u2019' ->
                    word.append(if (ch == '\u2019') '\'' else ch)
                ch == '-' && word.isNotEmpty() -> flushWord()
                ch in KEEP_PUNCT -> {
                    flushWord()
                    tokens.add(Token.Punct(ch))
                }
                ch.isWhitespace() -> flushWord()
                else -> flushWord()
            }
        }
        flushWord()
        return tokens
    }

    private fun lookupWord(raw: String, prevWord: String?, nextWord: String?): String {
        val trimmed = raw.trim('\'')
        if (trimmed.isEmpty()) return ""

        if (isInitialism(trimmed)) {
            return spellInitialism(trimmed)
        }

        val lower = trimmed.lowercase()
        lookupHeteronym(lower, prevWord, nextWord)?.let { return it }
        entries[trimmed]?.let { return it }
        entries[lower]?.let { return it }
        lookupMorphology(lower)?.let { return it }
        COMMON_CONTRACTIONS[lower]?.let { return it }
        return fallbackLettersToIpa(lower)
    }

    private fun isInitialism(token: String): Boolean {
        if (token.length !in 2..5 || !token.all { it in 'A'..'Z' }) return false
        if (token in FORCE_SPELL_INITIALISMS) return true
        return token !in entries && token.lowercase() !in entries
    }

    private fun spellInitialism(token: String): String =
        token.mapNotNull { LETTER_NAMES[it] }.joinToString(" ")

    private fun lookupHeteronym(lower: String, prevWord: String?, nextWord: String?): String? {
        if (prevWord == null && nextWord == null) return null
        val pos = posEntries[lower]

        return when (lower) {
            "read" -> when {
                prevWord in READ_PAST_PREV ->
                    pos?.get("VBD") ?: pos?.get("VBN") ?: pos?.get("ADJ") ?: "ɹˈɛd"
                prevWord in BASE_VERB_PREV ->
                    pos?.get("VB") ?: pos?.get("DEFAULT") ?: entries[lower]
                else -> null
            }
            "live" -> when {
                prevWord in LIVE_ADJ_PREV ->
                    pos?.get("ADJ") ?: pos?.get("ADV") ?: "lˈIv"
                prevWord in BASE_VERB_PREV || prevWord in SUBJECT_PRONOUNS ->
                    pos?.get("VB") ?: pos?.get("VBP") ?: pos?.get("DEFAULT") ?: "lˈɪv"
                else -> null
            }
            "lead" -> when {
                prevWord in LEAD_METAL_PREV || nextWord in LEAD_METAL_NEXT ->
                    pos?.get("NN") ?: "lˈɛd"
                else -> null
            }
            "wind" -> when {
                prevWord in WIND_VERB_PREV || nextWord in WIND_VERB_NEXT ->
                    pos?.get("VB") ?: "wˈInd"
                prevWord in WIND_NOUN_PREV ->
                    pos?.get("NN") ?: pos?.get("DEFAULT") ?: "wˈɪnd"
                else -> null
            }
            "tear" -> when {
                prevWord in TEAR_VERB_PREV || nextWord in TEAR_VERB_NEXT ->
                    pos?.get("VB") ?: "tˈɛɹ"
                prevWord in TEAR_NOUN_PREV ->
                    pos?.get("NN") ?: pos?.get("DEFAULT") ?: "tˈɪɹ"
                else -> null
            }
            "close" -> when {
                prevWord in CLOSE_VERB_PREV || nextWord in CLOSE_VERB_NEXT ->
                    pos?.get("VB") ?: "klˈOz"
                else -> null
            }
            "use" -> when {
                prevWord in BASE_VERB_PREV || prevWord in SUBJECT_PRONOUNS ->
                    pos?.get("VB") ?: "jˈuz"
                prevWord in USE_NOUN_PREV ->
                    pos?.get("NN") ?: "jˈus"
                else -> null
            }
            else -> null
        }
    }

    private fun lookupMorphology(lower: String): String? {
        if (lower.endsWith("'s") && lower.length > 2) {
            entries[lower.dropLast(2)]?.let { return appendS(it) }
        }
        if (lower.endsWith("'ll") && lower.length > 3) {
            entries[lower.dropLast(3)]?.let { return "${it}l" }
        }
        if (lower.endsWith("'ve") && lower.length > 3) {
            entries[lower.dropLast(3)]?.let { return "${it}v" }
        }
        if (lower.endsWith("'re") && lower.length > 3) {
            entries[lower.dropLast(3)]?.let { return "${it}ɹ" }
        }
        if (lower.endsWith("'d") && lower.length > 2) {
            entries[lower.dropLast(2)]?.let { return "${it}d" }
        }
        if (lower.endsWith("ies") && lower.length > 4) {
            entries[lower.dropLast(3) + "y"]?.let { return "${it}z" }
        }
        if (lower.endsWith("ied") && lower.length > 4) {
            entries[lower.dropLast(3) + "y"]?.let { return "${it}d" }
        }
        if (lower.endsWith("es") && lower.length > 3) {
            entries[lower.dropLast(2)]?.let { return "${it}ɪz" }
        }
        if (lower.endsWith("s") && lower.length > 2) {
            entries[lower.dropLast(1)]?.let { return appendS(it) }
        }
        if (lower.endsWith("ed") && lower.length > 3) {
            val base = lower.dropLast(2)
            entries[base]?.let { return appendEd(it) }
            entries[lower.dropLast(1)]?.let { return appendEd(it) }
            if (hasTrailingDoubledConsonant(base)) {
                entries[base.dropLast(1)]?.let { return appendEd(it) }
            }
        }
        if (lower.endsWith("ing") && lower.length > 4) {
            val base = lower.dropLast(3)
            entries[base]?.let { return "${it}ɪŋ" }
            entries[base + "e"]?.let { return "${it}ɪŋ" }
            if (hasTrailingDoubledConsonant(base)) {
                entries[base.dropLast(1)]?.let { return "${it}ɪŋ" }
            }
        }
        if (lower.endsWith("ly") && lower.length > 3) {
            entries[lower.dropLast(2)]?.let { return "${it}li" }
        }
        if (lower.endsWith("ness") && lower.length > 5) {
            entries[lower.dropLast(4)]?.let { return "${it}nəs" }
        }
        if (lower.endsWith("ment") && lower.length > 5) {
            entries[lower.dropLast(4)]?.let { return "${it}mənt" }
        }
        if (lower.endsWith("ful") && lower.length > 4) {
            entries[lower.dropLast(3)]?.let { return "${it}fʊl" }
        }
        if (lower.endsWith("less") && lower.length > 5) {
            entries[lower.dropLast(4)]?.let { return "${it}ləs" }
        }
        if (lower.endsWith("er") && lower.length > 3) {
            val base = lower.dropLast(2)
            entries[base]?.let { return "${it}əɹ" }
            entries[lower.dropLast(1)]?.let { return "${it}əɹ" }
            if (hasTrailingDoubledConsonant(base)) {
                entries[base.dropLast(1)]?.let { return "${it}əɹ" }
            }
        }
        if (lower.endsWith("est") && lower.length > 4) {
            val base = lower.dropLast(3)
            entries[base]?.let { return "${it}ɪst" }
            entries[base + "e"]?.let { return "${it}ɪst" }
            if (hasTrailingDoubledConsonant(base)) {
                entries[base.dropLast(1)]?.let { return "${it}ɪst" }
            }
        }
        return null
    }

    private fun hasTrailingDoubledConsonant(stem: String): Boolean =
        stem.length >= 3 && stem.last() == stem[stem.length - 2] && stem.last() !in VOWELS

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

    private fun fallbackLettersToIpa(rawWord: String): String {
        val word = rawWord.replace("'", "")
        if (word.isEmpty()) return ""

        var hasSilentFinalE = false
        var magicVowelIndex = -1
        if (word.length > 3 && word.endsWith('e')) {
            val penult = word[word.length - 2]
            val antepenult = word[word.length - 3]
            if (penult !in VOWELS && antepenult in VOWELS) {
                val beforeAntepenult = word.getOrNull(word.length - 4)
                if (beforeAntepenult == null || beforeAntepenult !in VOWELS) {
                    hasSilentFinalE = true
                    magicVowelIndex = word.length - 3
                }
            }
        }

        val effectiveLen = if (hasSilentFinalE) word.length - 1 else word.length
        val out = StringBuilder(effectiveLen * 2)
        var i = 0
        while (i < effectiveLen) {
            val remaining = effectiveLen - i
            val slice5 = if (remaining >= 5) word.substring(i, i + 5) else ""
            val slice4 = if (remaining >= 4) word.substring(i, i + 4) else ""
            val slice3 = if (remaining >= 3) word.substring(i, i + 3) else ""
            val slice2 = if (remaining >= 2) word.substring(i, i + 2) else ""
            val ch = word[i]
            val next = if (i + 1 < effectiveLen) word[i + 1] else null

            when {
                slice5 == "tious" || slice5 == "cious" -> {
                    out.append("ʃəs")
                    i += 5
                }
                slice4 == "tion" || slice4 == "sion" -> {
                    out.append("ʃən")
                    i += 4
                }
                slice4 == "ough" -> {
                    out.append('O')
                    i += 4
                }
                slice3 == "igh" -> {
                    out.append('I')
                    i += 3
                }
                slice3 == "dge" -> {
                    out.append('ʤ')
                    i += 3
                }
                slice3 == "tch" -> {
                    out.append('ʧ')
                    i += 3
                }
                i == 0 && slice2 == "kn" -> {
                    out.append('n')
                    i += 2
                }
                i == 0 && slice2 == "wr" -> {
                    out.append('ɹ')
                    i += 2
                }
                slice2 == "ck" -> {
                    out.append('k')
                    i += 2
                }
                slice2 == "qu" -> {
                    out.append("kw")
                    i += 2
                }
                slice2 == "wh" -> {
                    out.append('w')
                    i += 2
                }
                slice2 == "ph" -> {
                    out.append('f')
                    i += 2
                }
                slice2 == "sh" -> {
                    out.append('ʃ')
                    i += 2
                }
                slice2 == "ch" -> {
                    out.append('ʧ')
                    i += 2
                }
                slice2 == "th" -> {
                    out.append('θ')
                    i += 2
                }
                slice2 == "ng" -> {
                    out.append('ŋ')
                    i += 2
                }
                slice2 == "nk" -> {
                    out.append("ŋk")
                    i += 2
                }
                slice2 == "ee" || slice2 == "ea" || slice2 == "ie" || slice2 == "ei" -> {
                    out.append('i')
                    i += 2
                }
                slice2 == "oo" || slice2 == "ew" || slice2 == "ue" -> {
                    out.append('u')
                    i += 2
                }
                slice2 == "ou" || slice2 == "ow" -> {
                    out.append('W')
                    i += 2
                }
                slice2 == "oi" || slice2 == "oy" -> {
                    out.append('Y')
                    i += 2
                }
                slice2 == "ai" || slice2 == "ay" -> {
                    out.append('A')
                    i += 2
                }
                slice2 == "au" || slice2 == "aw" -> {
                    out.append('ɔ')
                    i += 2
                }
                slice2 == "oa" -> {
                    out.append('O')
                    i += 2
                }
                slice2 == "ar" -> {
                    out.append("ɑɹ")
                    i += 2
                }
                slice2 == "or" -> {
                    out.append("ɔɹ")
                    i += 2
                }
                slice2 == "er" || slice2 == "ir" || slice2 == "ur" -> {
                    out.append("ɜɹ")
                    i += 2
                }
                next == ch && ch in COLLAPSIBLE_CONSONANTS -> {
                    out.append(if (ch == 'r') 'ɹ' else ch)
                    i += 2
                }
                i == magicVowelIndex -> {
                    out.append(
                        when (ch) {
                            'a' -> "A"
                            'e' -> "i"
                            'i' -> "I"
                            'o' -> "O"
                            'u' -> "ju"
                            else -> ch.toString()
                        }
                    )
                    i++
                }
                ch == 'c' && next in SOFT_FOLLOWERS -> {
                    out.append('s')
                    i++
                }
                ch == 'g' && next in SOFT_FOLLOWERS -> {
                    out.append('ʤ')
                    i++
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
                            else -> ch.toString()
                        }
                    )
                    i++
                }
            }
        }

        val rawIpa = out.toString()
        if (rawIpa.isEmpty() || 'ˈ' in rawIpa) return rawIpa
        val firstVowel = rawIpa.indexOfFirst { it in PHONEME_VOWELS }
        return if (firstVowel >= 0) {
            rawIpa.substring(0, firstVowel) + "ˈ" + rawIpa.substring(firstVowel)
        } else {
            rawIpa
        }
    }

    private sealed interface Token {
        data class Word(val raw: String, val lower: String) : Token
        data class Punct(val value: Char) : Token
    }

    companion object {
        val KEEP_PUNCT = setOf(',', '.', '!', '?', ';', ':', '…', '—')
        private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'y')
        private val SOFT_FOLLOWERS = setOf('e', 'i', 'y')
        private val COLLAPSIBLE_CONSONANTS = setOf('b', 'd', 'f', 'l', 'm', 'n', 'p', 'r', 's', 't', 'z')
        private val PHONEME_VOWELS = setOf('æ', 'ɑ', 'ɔ', 'ə', 'ɛ', 'ɜ', 'ɪ', 'i', 'ʊ', 'u', 'ʌ', 'A', 'I', 'O', 'Q', 'W', 'Y')

        private val FORCE_SPELL_INITIALISMS = setOf(
            "AI", "US", "UK", "FBI", "CIA", "CEO", "CFO", "CTO", "VIP", "NPC", "RPG",
            "HP", "MP", "XP", "TV", "ID", "IQ", "DNA", "RNA", "URL", "API", "PDF",
            "USB", "CPU", "GPU", "RAM", "SSD", "TTS", "OCR", "FAQ", "DIY", "ETA", "POV"
        )

        private val LETTER_NAMES = mapOf(
            'A' to "ˈA", 'B' to "bˈi", 'C' to "sˈi", 'D' to "dˈi", 'E' to "ˈi",
            'F' to "ˈɛf", 'G' to "ʤˈi", 'H' to "ˈAʧ", 'I' to "ˈI", 'J' to "ʤˈA",
            'K' to "kˈA", 'L' to "ˈɛl", 'M' to "ˈɛm", 'N' to "ˈɛn", 'O' to "ˈO",
            'P' to "pˈi", 'Q' to "kjˈu", 'R' to "ˈɑɹ", 'S' to "ˈɛs", 'T' to "tˈi",
            'U' to "jˈu", 'V' to "vˈi", 'W' to "dˈʌbəljˌu", 'X' to "ˈɛks", 'Y' to "wˈI",
            'Z' to "zˈi"
        )

        private val COMMON_CONTRACTIONS = mapOf(
            "didn't" to "dˈɪdənt",
            "don't" to "dˈOnt",
            "doesn't" to "dˈʌzənt",
            "won't" to "wˈOnt",
            "can't" to "kˈænt",
            "isn't" to "ˈɪzənt",
            "aren't" to "ˈɑɹnt",
            "wasn't" to "wˈɑzənt",
            "weren't" to "wˈɜɹnt",
            "haven't" to "hˈævənt",
            "hasn't" to "hˈæzənt",
            "hadn't" to "hˈædənt",
            "wouldn't" to "wˈʊdənt",
            "couldn't" to "kˈʊdənt",
            "shouldn't" to "ʃˈʊdənt"
        )

        private val BASE_VERB_PREV = setOf(
            "to", "will", "would", "can", "could", "should", "must", "may", "might",
            "do", "does", "did", "don't", "doesn't", "didn't"
        )
        private val SUBJECT_PRONOUNS = setOf("i", "you", "we", "they")
        private val READ_PAST_PREV = setOf("have", "has", "had", "was", "were", "been", "being", "already")
        private val LIVE_ADJ_PREV = setOf("a", "an", "the", "is", "are", "was", "were", "going", "went", "stream", "broadcast")
        private val LEAD_METAL_PREV = setOf("of", "pure", "heavy", "solid", "melted", "molten")
        private val LEAD_METAL_NEXT = setOf("pipe", "pipes", "bullet", "bullets", "poisoning", "weight")
        private val WIND_VERB_PREV = setOf("to", "will", "would", "can")
        private val WIND_VERB_NEXT = setOf("up", "down")
        private val WIND_NOUN_PREV = setOf("the", "a", "cold", "warm", "strong", "fierce", "gentle", "north", "south", "east", "west")
        private val TEAR_VERB_PREV = setOf("to", "will", "would", "can", "don't")
        private val TEAR_VERB_NEXT = setOf("apart", "down", "up", "off", "out")
        private val TEAR_NOUN_PREV = setOf("a", "one", "single", "shed", "wiped", "wiping")
        private val CLOSE_VERB_PREV = setOf("to", "will", "would", "please", "don't")
        private val CLOSE_VERB_NEXT = setOf("the", "your", "his", "her", "my", "their", "its")
        private val USE_NOUN_PREV = setOf("no", "any", "good", "great", "in", "of", "for", "the", "a")

        fun parse(lexiconJson: String): MisakiEnglishPhonemizer {
            val root = Json.parseToJsonElement(lexiconJson).jsonObject
            val map = HashMap<String, String>(root.size)
            val posMap = HashMap<String, Map<String, String>>()
            for ((key, value) in root) {
                when (value) {
                    is JsonPrimitive -> {
                        val phon = value.content
                        if (phon.isNotBlank()) map[key] = phon
                    }
                    is JsonObject -> {
                        val variants = buildMap {
                            for ((tag, v) in value) {
                                val text = (v as? JsonPrimitive)?.content
                                if (!text.isNullOrBlank()) put(tag, text)
                            }
                        }
                        if (variants.isNotEmpty()) {
                            posMap[key.lowercase()] = variants
                            val defaultPhon = variants["DEFAULT"] ?: variants.values.first()
                            map[key] = defaultPhon
                        }
                    }
                    else -> Unit
                }
            }
            return MisakiEnglishPhonemizer(map, posMap)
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
