package com.mersly.tts.mersly

import com.mersly.tts.zerotts.ViNormalizer

/**
 * Pure-Kotlin Vietnamese text-to-IPA phonemizer matching espeak-ng's Vietnamese phoneme inventory used by
 * Piper / Mersly VITS (`truyengo-vits-3mien-int8.onnx.json`). Runs identically on Android and iOS with zero
 * native libraries.
 */
object ViIpaPhonemizer {
    private val toneTable: Map<Char, Pair<Char, Char>> = mapOf(
        // a
        'à' to ('a' to '2'), 'á' to ('a' to 'ɜ'), 'ả' to ('a' to '4'), 'ã' to ('a' to '5'), 'ạ' to ('a' to '6'),
        // ă
        'ằ' to ('ă' to '2'), 'ắ' to ('ă' to 'ɜ'), 'ẳ' to ('ă' to '4'), 'ẵ' to ('ă' to '5'), 'ặ' to ('ă' to '6'),
        // â
        'ầ' to ('â' to '2'), 'ấ' to ('â' to 'ɜ'), 'ẩ' to ('â' to '4'), 'ẫ' to ('â' to '5'), 'ậ' to ('â' to '6'),
        // e
        'è' to ('e' to '2'), 'é' to ('e' to 'ɜ'), 'ẻ' to ('e' to '4'), 'ẽ' to ('e' to '5'), 'ẹ' to ('e' to '6'),
        // ê
        'ề' to ('ê' to '2'), 'ế' to ('ê' to 'ɜ'), 'ể' to ('ê' to '4'), 'ễ' to ('ê' to '5'), 'ệ' to ('ê' to '6'),
        // i
        'ì' to ('i' to '2'), 'í' to ('i' to 'ɜ'), 'ỉ' to ('i' to '4'), 'ĩ' to ('i' to '5'), 'ị' to ('i' to '6'),
        // o
        'ò' to ('o' to '2'), 'ó' to ('o' to 'ɜ'), 'ỏ' to ('o' to '4'), 'õ' to ('o' to '5'), 'ọ' to ('o' to '6'),
        // ô
        'ồ' to ('ô' to '2'), 'ố' to ('ô' to 'ɜ'), 'ổ' to ('ô' to '4'), 'ỗ' to ('ô' to '5'), 'ộ' to ('ô' to '6'),
        // ơ
        'ờ' to ('ơ' to '2'), 'ớ' to ('ơ' to 'ɜ'), 'ở' to ('ơ' to '4'), 'ỡ' to ('ơ' to '5'), 'ợ' to ('ơ' to '6'),
        // u
        'ù' to ('u' to '2'), 'ú' to ('u' to 'ɜ'), 'ủ' to ('u' to '4'), 'ũ' to ('u' to '5'), 'ụ' to ('u' to '6'),
        // ư
        'ừ' to ('ư' to '2'), 'ứ' to ('ư' to 'ɜ'), 'ử' to ('ư' to '4'), 'ữ' to ('ư' to '5'), 'ự' to ('ư' to '6'),
        // y
        'ỳ' to ('y' to '2'), 'ý' to ('y' to 'ɜ'), 'ỷ' to ('y' to '4'), 'ỹ' to ('y' to '5'), 'ỵ' to ('y' to '6')
    )

    private val baseVowels = setOf('a', 'ă', 'â', 'e', 'ê', 'i', 'o', 'ô', 'ơ', 'u', 'ư', 'y')

    private val initialPrefixes = listOf(
        "ngh", "ng", "nh", "ch", "tr", "th", "ph", "kh", "gh", "gi", "qu",
        "b", "c", "d", "đ", "g", "h", "k", "l", "m", "n", "p", "r", "s", "t", "v", "x"
    )

    private val codaSuffixes = listOf("ng", "nh", "ch", "p", "t", "c", "m", "n", "i", "y", "o", "u")

    private val keepPunctuation = setOf(',', '.', '!', '?', ';', ':', '-')

    /** Converts Vietnamese [text] into an espeak-ng-compatible IPA string for [region] (`bac`, `trung`, `nam`). */
    fun toIpa(
        text: String,
        region: String = "bac",
        nfc: (String) -> String = { it },
        skipNormalize: Boolean = false
    ): String {
        val prepped = text
            .replace("...", ",")
            .replace("…", ",")
            .replace('\u2014', ';')
            .replace('\u2013', '-')
        val normalized = if (skipNormalize) {
            nfc(prepped).lowercase()
        } else {
            ViNormalizer(emptyMap(), nfc).normalize(nfc(prepped)).lowercase()
        }
        val out = StringBuilder(normalized.length * 2)
        val token = StringBuilder()

        fun flushWord() {
            if (token.isEmpty()) return
            if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            out.append(syllableToIpa(token.toString(), region))
            token.clear()
        }

        for (ch in normalized) {
            when {
                ch.isLetter() -> token.append(ch)
                ch in keepPunctuation -> {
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

    /** Encodes [ipa] into Piper-style interspersed phoneme IDs (`^`, `_` between symbols, `$`), preferring 2-char keys when present (e.g. UK diphthongs `aɪ`, `eɪ`, `oʊ`, `aʊ`, `ɔɪ`). */
    fun encodeIds(ipa: String, phonemeIdMap: Map<String, List<Int>>): LongArray {
        val bos = phonemeIdMap["^"]?.firstOrNull() ?: 1
        val eos = phonemeIdMap["$"]?.firstOrNull() ?: 2
        val pad = phonemeIdMap["_"]?.firstOrNull() ?: 0
        val ids = ArrayList<Long>(ipa.length * 2 + 4)
        ids.add(bos.toLong())
        ids.add(pad.toLong())
        var i = 0
        while (i < ipa.length) {
            val pair = if (i + 1 < ipa.length) phonemeIdMap[ipa.substring(i, i + 2)] else null
            if (pair != null) {
                for (pid in pair) {
                    ids.add(pid.toLong())
                    ids.add(pad.toLong())
                }
                i += 2
            } else {
                val single = phonemeIdMap[ipa[i].toString()]
                if (single != null) {
                    for (pid in single) {
                        ids.add(pid.toLong())
                        ids.add(pad.toLong())
                    }
                }
                i += 1
            }
        }
        ids.add(eos.toLong())
        return ids.toLongArray()
    }

    fun syllableToIpa(raw: String, region: String): String {
        if (raw.isEmpty()) return ""
        var tone = ""
        val base = StringBuilder(raw.length)
        for (ch in raw) {
            val hit = toneTable[ch]
            if (hit != null) {
                base.append(hit.first)
                tone = hit.second.toString()
            } else {
                base.append(ch)
            }
        }
        val word = base.toString()

        // Extract initial consonant + optional medial glide
        var onset = ""
        var rest = word
        for (prefix in initialPrefixes) {
            if (word.startsWith(prefix)) {
                // "gi" followed by end, consonant, or "ê" (e.g. "gì" -> "gi", "giết" -> "giêt")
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

        if (rest.isEmpty()) return mapOnset(onset, region)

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

        val ipaOnset = mapOnset(onset, region)
        val ipaNucleus = mapNucleus(nucleus, coda)
        val effectiveTone = if (tone.isEmpty() && nucleus == "â" && coda == "u") "1" else tone
        val ipaCoda = if (nucleus == "â" && coda == "y") "" else mapCoda(coda, nucleus)
        return "$ipaOnset${glide}ˈ$ipaNucleus$effectiveTone$ipaCoda"
    }

    private fun mapOnset(onset: String, region: String): String = when (onset) {
        "" -> ""
        "t" -> "t̪"
        "th" -> "t"
        "đ" -> "ɗ"
        "tr", "ch" -> "tʃ"
        "s", "x" -> "s"
        "d", "gi" -> if (region == "bac") "z" else "j"
        "r" -> if (region == "bac") "ɹ" else "j"
        "ph" -> "f"
        "kh" -> "x"
        "nh" -> "ɲ"
        "ng", "ngh" -> "ŋ"
        "g", "gh" -> "ɣ"
        "qu" -> "k"
        "c", "k" -> "k"
        else -> onset
    }

    private fun mapNucleus(nucleus: String, coda: String): String = when (nucleus) {
        "ia", "ya" -> "iə"
        "iê", "yê" -> "iɛ"
        "uô", "ua" -> "uə"
        "ươ", "ưa" -> "yə"
        "a" -> when (coda) {
            "nh", "ch" -> "e-"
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
        "t" -> "t̪"
        "c" -> if (nucleus == "o" || nucleus == "ô") "k" else "c"
        "ch" -> "c"
        "ng" -> "ŋ"
        "nh" -> "ɲ"
        "i", "y" -> "j"
        "o", "u" -> "w"
        else -> coda
    }
}
