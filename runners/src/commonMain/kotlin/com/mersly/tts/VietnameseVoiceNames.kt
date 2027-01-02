package com.mersly.tts

/**
 * Standardizes Vietnamese voice display names across all TTS engines:
 * Unicode NFC, trimmed, collapsed whitespace, and consistent Vietnamese word capitalization
 * while preserving parenthesized region tags such as `(Bắc)`, `(Trung)`, `(Nam)`, `(US)`, and `(UK)`.
 */
object VietnameseVoiceNames {
    private val WHITESPACE_RE = Regex("""\s+""")

    /** Known accented Vietnamese display names for `korva-vi` style file stems. */
    val KORVA_DISPLAY_NAMES: Map<String, String> = mapOf(
        "bao_kim" to "Bảo Kim",
        "gia_bao" to "Gia Bảo",
        "hoang_nam" to "Hoàng Nam",
        "huu_dat" to "Hữu Đạt",
        "khanh_vy" to "Khánh Vy",
        "ngoc_huyen" to "Ngọc Huyền",
        "phuong_linh" to "Phương Linh",
        "quang_huy" to "Quang Huy",
        "quynh_nhu" to "Quỳnh Như",
        "thanh_phong" to "Thanh Phong"
    )

    /** Converts a Vietnamese [raw] voice name to NFC Title Case while keeping tags like `(US)` or `(Bắc)`. */
    fun normalize(raw: String, nfc: (String) -> String = { it }): String {
        val cleaned = WHITESPACE_RE.replace(nfc(raw).trim(), " ")
        if (cleaned.isEmpty()) return ""
        return cleaned.split(' ').joinToString(" ") { token -> capitalizeToken(token) }
    }

    /** Formats a `korva-vi` / Supertonic voice stem or name into proper accented Vietnamese. */
    fun formatKorvaName(stemOrName: String, nfc: (String) -> String = { it }): String {
        val key = stemOrName.trim().lowercase()
        KORVA_DISPLAY_NAMES[key]?.let { return nfc(it) }
        return normalize(stemOrName.replace('_', ' '), nfc)
    }

    /** Maps upstream VietTiny accent tags (`northern`, `central`, `southern`) to Vietnamese region labels. */
    fun vietTinyRegionLabel(accent: String?): String? = when (accent?.trim()?.lowercase()) {
        "northern", "north", "bac", "bắc" -> "Bắc"
        "central", "trung" -> "Trung"
        "southern", "south", "nam" -> "Nam"
        else -> null
    }

    private fun capitalizeToken(token: String): String {
        if (token.isEmpty()) return token
        if (token.startsWith('(') && token.endsWith(')') && token.length > 2) {
            val inner = token.substring(1, token.length - 1)
            val normalizedInner = if (inner.equals("us", true) || inner.equals("uk", true) || inner.equals("gb", true)) {
                inner.uppercase()
            } else {
                capitalizeWord(inner)
            }
            return "($normalizedInner)"
        }
        return capitalizeWord(token)
    }

    private fun capitalizeWord(word: String): String {
        val firstLetter = word.indexOfFirst { it.isLetter() }
        if (firstLetter < 0) return word
        return word.substring(0, firstLetter) +
            word.substring(firstLetter, firstLetter + 1).uppercase() +
            word.substring(firstLetter + 1)
    }
}
