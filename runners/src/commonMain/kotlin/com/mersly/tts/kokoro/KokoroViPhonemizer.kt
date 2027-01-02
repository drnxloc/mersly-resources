package com.mersly.tts.kokoro

/**
 * Pure-Kotlin Vietnamese text-to-phoneme converter matching the exact `vig2p` (`sea-g2p` + Kokoro vocab adapter)
 * inventory used to train `contextboxai/Kokoro-Vietnamese` (`iamdinhthuan/Kokoro-Vietnamese`).
 *
 * Key differences from espeak-ng / Piper's `ViIpaPhonemizer`:
 * - Explicit Kokoro tone tokens: `2 -> ↘`, `3 -> ↗`, `4 -> ↓`, `5 -> ʔ↗`, `6 -> ʔ↓` (and unmarked `âu -> ə→w`).
 * - Contrast-preserving onsets: `t -> t`, `th -> θ`, `tr -> ʈʂ`, `ch -> ʧ`, `s -> ʂ`, `x -> s`,
 *   `gi -> ʝ`, `d -> z`, `r -> ɹ`, `đ -> d`.
 * - Vowel contrast before palatal codas: `anh/ach -> æɲ/æc`.
 * - Hard `t` coda (no dental combining mark `\u032A`) and no `ɗ` / `tʃ` / numeric tone symbols dropped by Kokoro vocab.
 */
object KokoroViPhonemizer {
    private val toneTable: Map<Char, Pair<Char, String>> = mapOf(
        // a
        'à' to ('a' to "↘"), 'á' to ('a' to "↗"), 'ả' to ('a' to "↓"), 'ã' to ('a' to "ʔ↗"), 'ạ' to ('a' to "ʔ↓"),
        // ă
        'ằ' to ('ă' to "↘"), 'ắ' to ('ă' to "↗"), 'ẳ' to ('ă' to "↓"), 'ẵ' to ('ă' to "ʔ↗"), 'ặ' to ('ă' to "ʔ↓"),
        // â
        'ầ' to ('â' to "↘"), 'ấ' to ('â' to "↗"), 'ẩ' to ('â' to "↓"), 'ẫ' to ('â' to "ʔ↗"), 'ậ' to ('â' to "ʔ↓"),
        // e
        'è' to ('e' to "↘"), 'é' to ('e' to "↗"), 'ẻ' to ('e' to "↓"), 'ẽ' to ('e' to "ʔ↗"), 'ẹ' to ('e' to "ʔ↓"),
        // ê
        'ề' to ('ê' to "↘"), 'ế' to ('ê' to "↗"), 'ể' to ('ê' to "↓"), 'ễ' to ('ê' to "ʔ↗"), 'ệ' to ('ê' to "ʔ↓"),
        // i
        'ì' to ('i' to "↘"), 'í' to ('i' to "↗"), 'ỉ' to ('i' to "↓"), 'ĩ' to ('i' to "ʔ↗"), 'ị' to ('i' to "ʔ↓"),
        // o
        'ò' to ('o' to "↘"), 'ó' to ('o' to "↗"), 'ỏ' to ('o' to "↓"), 'õ' to ('o' to "ʔ↗"), 'ọ' to ('o' to "ʔ↓"),
        // ô
        'ồ' to ('ô' to "↘"), 'ố' to ('ô' to "↗"), 'ổ' to ('ô' to "↓"), 'ỗ' to ('ô' to "ʔ↗"), 'ộ' to ('ô' to "ʔ↓"),
        // ơ
        'ờ' to ('ơ' to "↘"), 'ớ' to ('ơ' to "↗"), 'ở' to ('ơ' to "↓"), 'ỡ' to ('ơ' to "ʔ↗"), 'ợ' to ('ơ' to "ʔ↓"),
        // u
        'ù' to ('u' to "↘"), 'ú' to ('u' to "↗"), 'ủ' to ('u' to "↓"), 'ũ' to ('u' to "ʔ↗"), 'ụ' to ('u' to "ʔ↓"),
        // ư
        'ừ' to ('ư' to "↘"), 'ứ' to ('ư' to "↗"), 'ử' to ('ư' to "↓"), 'ữ' to ('ư' to "ʔ↗"), 'ự' to ('ư' to "ʔ↓"),
        // y
        'ỳ' to ('y' to "↘"), 'ý' to ('y' to "↗"), 'ỷ' to ('y' to "↓"), 'ỹ' to ('y' to "ʔ↗"), 'ỵ' to ('y' to "ʔ↓")
    )

    private val baseVowels = setOf('a', 'ă', 'â', 'e', 'ê', 'i', 'o', 'ô', 'ơ', 'u', 'ư', 'y')

    private val initialPrefixes = listOf(
        "ngh", "ng", "nh", "ch", "tr", "th", "ph", "kh", "gh", "gi", "qu",
        "b", "c", "d", "đ", "g", "h", "k", "l", "m", "n", "p", "r", "s", "t", "v", "x"
    )

    private val codaSuffixes = listOf("ng", "nh", "ch", "p", "t", "c", "m", "n", "i", "y", "o", "u")

    private val keepPunctuation = setOf(',', '.', '!', '?', ';', ':', '—', '…', '(', ')', '"', '“', '”')
    private val stripChars = setOf('\'', '’', '‘', '*')
    private val spaceReplacements = setOf('/', '&')

    /**
     * Converts Vietnamese [text] into Kokoro-compatible phoneme strings matching `vig2p`.
     * Caller should run text normalization beforehand (e.g. `ViNormalizer.normalize`).
     */
    fun toPhonemes(
        text: String,
        nfc: (String) -> String = { it }
    ): String {
        val normalized = nfc(text)
            .replace("...", "…")
            .replace(" - ", " \u2014 ")
            .replace('\u2013', '\u2014')
            .lowercase()

        val out = StringBuilder(normalized.length * 2)
        val token = StringBuilder()

        fun flushWord() {
            if (token.isEmpty()) return
            if (out.isNotEmpty() && out.last() != ' ' && out.last() !in setOf('(', '“')) {
                out.append(' ')
            }
            out.append(syllableToPhonemes(token.toString()))
            token.clear()
        }

        for (ch in normalized) {
            when {
                ch in stripChars -> Unit
                ch.isLetter() -> token.append(ch)
                ch in keepPunctuation -> {
                    flushWord()
                    if (ch in setOf('(', '“') && out.isNotEmpty() && out.last() != ' ') {
                        out.append(' ')
                    }
                    out.append(ch)
                }
                ch in spaceReplacements || ch.isWhitespace() -> flushWord()
                else -> flushWord()
            }
        }
        flushWord()
        return out.toString().trim()
    }

    /** Converts a single lowercase Vietnamese syllable [raw] into Kokoro-compatible phonemes. */
    fun syllableToPhonemes(raw: String): String {
        if (raw.isEmpty()) return ""
        var tone = ""
        val base = StringBuilder(raw.length)
        for (ch in raw) {
            val hit = toneTable[ch]
            if (hit != null) {
                base.append(hit.first)
                tone = hit.second
            } else {
                base.append(ch)
            }
        }
        val word = base.toString()

        // Extract initial consonant (special handling for "gi")
        var onset = ""
        var rest = word
        for (prefix in initialPrefixes) {
            if (word.startsWith(prefix)) {
                if (prefix == "gi" && (word.length == 2 || word[2] !in baseVowels || word[2] == 'ê')) {
                    onset = "gi"
                    rest = "i" + word.substring(2)
                } else {
                    onset = prefix
                    rest = word.substring(prefix.length)
                }
                break
            }
        }

        if (rest.isEmpty()) return mapOnset(onset)

        // Extract medial glide 'w'
        var glide = ""
        if (onset == "qu") {
            glide = "w"
        } else if (rest.length >= 2) {
            val isOGlide = rest[0] == 'o' && rest[1] in setOf('a', 'ă', 'e')
            val isUGlide = rest[0] == 'u' && rest[1] in setOf('y', 'ê', 'â', 'ơ')
            if (isOGlide || isUGlide) {
                glide = "w"
                rest = rest.substring(1)
            }
        }

        // Split nucleus and coda
        var coda = ""
        var nucleus = rest
        for (suffix in codaSuffixes) {
            if (rest.length > suffix.length && rest.endsWith(suffix)) {
                val candidateNucleus = rest.substring(0, rest.length - suffix.length)
                if (candidateNucleus.isNotEmpty() && candidateNucleus.all { it in baseVowels }) {
                    nucleus = candidateNucleus
                    coda = suffix
                    break
                }
            }
        }

        val ipaOnset = mapOnset(onset)
        val ipaNucleus = mapNucleus(nucleus, coda)
        val effectiveTone = if (tone.isEmpty() && nucleus == "â" && coda == "u") "→" else tone
        val ipaCoda = if (nucleus == "â" && coda == "y") "" else mapCoda(coda, nucleus)

        return "$ipaOnset${glide}ˈ$ipaNucleus$effectiveTone$ipaCoda"
    }

    private fun mapOnset(onset: String): String = when (onset) {
        "" -> ""
        "t" -> "t"
        "th" -> "θ"
        "tr" -> "ʈʂ"
        "ch" -> "ʧ"
        "s" -> "ʂ"
        "x" -> "s"
        "gi" -> "ʝ"
        "d" -> "z"
        "r" -> "ɹ"
        "đ" -> "d"
        "qu", "c", "k" -> "k"
        "kh" -> "x"
        "g", "gh" -> "ɣ"
        "ng", "ngh" -> "ŋ"
        "nh" -> "ɲ"
        "ph" -> "f"
        else -> onset
    }

    private fun mapNucleus(nucleus: String, coda: String): String = when (nucleus) {
        "ia", "ya" -> "iə"
        "iê", "yê" -> "iɛ"
        "uô", "ua" -> "uə"
        "ươ", "ưa" -> "yə"
        "a" -> when (coda) {
            "nh", "ch" -> "æ"
            "y", "u" -> "a"
            else -> "aː"
        }
        "ă" -> "a"
        "â" -> if (coda == "y") "əɪ" else "ə"
        "e" -> "ɛ"
        "ê" -> "e"
        "i", "y" -> "i"
        "o" -> "ɔ"
        "ô" -> "o"
        "ơ" -> "əː"
        "u" -> "u"
        "ư" -> if (coda == "u") "i" else "y"
        else -> nucleus
    }

    private fun mapCoda(coda: String, nucleus: String): String = when (coda) {
        "" -> ""
        "t" -> "t"
        "c" -> if (nucleus == "o" || nucleus == "ô") "k" else "c"
        "ch" -> "c"
        "ng" -> "ŋ"
        "nh" -> "ɲ"
        "i", "y" -> "j"
        "o", "u" -> "w"
        else -> coda
    }
}
