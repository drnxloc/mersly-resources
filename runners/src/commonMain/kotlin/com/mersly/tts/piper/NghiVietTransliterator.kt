package com.mersly.tts.piper

/**
 * Vietnamese word detector and rule-based English-to-Vietnamese phonetic transliterator.
 * Ported from `nghimestudio/vietnormalizer` (`detector.py` + `transliterator.py`) and `nghimestudio/nghitts`.
 */
object NghiVietTransliterator {

    private val vnAccentRegex = Regex(
        """[àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ]""",
        RegexOption.IGNORE_CASE
    )
    private val vnOnsets = setOf(
        "b", "c", "d", "đ", "g", "h", "k", "l", "m", "n", "p", "q", "r", "s", "t", "v", "x",
        "ch", "gh", "gi", "kh", "ng", "ngh", "nh", "ph", "qu", "th", "tr"
    )
    private val vnEndings = setOf("p", "t", "c", "m", "n", "ng", "ch", "nh")
    private val enSpecialChars = Regex("""[fwzj]""", RegexOption.IGNORE_CASE)
    private val syllableRegex = Regex("""^([^ueoaiy]*)([ueoaiy]+)([^ueoaiy]*)$""")
    private val foreignVowelCluster = Regex("""ee|oo|ea|ae|ie""")
    private val allowedVnVowelClusters = setOf("oa", "oe", "ua", "uy")

    private const val VOWELS =
        "aeiouăâêôơưáàảãạắằẳẵặấầẩẫậéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ"

    private val syllableSplitPattern = Regex("([^$VOWELS]*[$VOWELS]+[ptcmngs]?(?![$VOWELS]))")
    private val consonantYPattern = Regex("""([bcdfghjklmnpqrstvwxz])y""")
    private val yEndPattern = Regex("""y$""")
    private val doubleConsonantPattern = Regex("""([brlptdgmnckxsvfzjwqh])\1+""")
    private val validConsonantPairs = setOf("ch", "th", "ph", "sh", "ng", "tr", "nh", "gh", "kh")
    private val consonants = "bcdfghjklmnpqrstvwxz".toSet()
    private val validEndings = setOf('p', 't', 'c', 'm', 'n', 'g', 's')
    private val vowelSet = VOWELS.toSet()

    private val highPriorityRules: List<Pair<Regex, String>> = listOf(
        Regex("tion$") to "ân",
        Regex("sion$") to "ân",
        Regex("age$") to "ây",
        Regex("ing$") to "ing",
        Regex("ture$") to "chờ",
        Regex("cial$") to "xô",
        Regex("tial$") to "xô",
        Regex("aught") to "ót",
        Regex("ought") to "ót",
        Regex("ound") to "ao",
        Regex("ight") to "ai",
        Regex("eigh") to "ây",
        Regex("ough") to "ao",
        Regex("""\bst(?!r)""") to "t",
        Regex("""\bstr""") to "tr",
        Regex("""\bsch""") to "c",
        Regex("""\bsc(?=h)""") to "c",
        Regex("""\bsc|\bsk""") to "c",
        Regex("""\bsp""") to "p",
        Regex("""\btr""") to "tr",
        Regex("""\bbr""") to "r",
        Regex("""\bcr|\bpr|\bgr|\bdr|\bfr""") to "r",
        Regex("""\bbl|\bcl|\bsl|\bpl""") to "l",
        Regex("""\bfl""") to "ph",
        Regex("ck") to "c",
        Regex("sh") to "s",
        Regex("ch") to "ch",
        Regex("th") to "th",
        Regex("ph") to "ph",
        Regex("wh") to "q",
        Regex("qu") to "q",
        Regex("kn") to "n",
        Regex("wr") to "r"
    )

    private val endingRules: List<Pair<Regex, String>> = listOf(
        Regex("le$") to "ồ",
        Regex("ook$") to "úc",
        Regex("ood$") to "út",
        Regex("ool$") to "un",
        Regex("oom$") to "um",
        Regex("oon$") to "un",
        Regex("oot$") to "út",
        Regex("iend$") to "en",
        Regex("end$") to "en",
        Regex("eau$") to "iu",
        Regex("ail$") to "ain",
        Regex("ain$") to "ain",
        Regex("ait$") to "ât",
        Regex("oat$") to "ốt",
        Regex("oad$") to "ốt",
        Regex("oal$") to "ôn",
        Regex("eep$") to "íp",
        Regex("eet$") to "ít",
        Regex("eel$") to "in",
        Regex("atch$") to "át",
        Regex("etch$") to "éch",
        Regex("itch$") to "ích",
        Regex("otch$") to "ốt",
        Regex("utch$") to "út",
        Regex("edge$") to "ét",
        Regex("idge$") to "ít",
        Regex("odge$") to "ót",
        Regex("udge$") to "út",
        Regex("ack$") to "ác",
        Regex("eck$") to "éc",
        Regex("ick$") to "ích",
        Regex("ock$") to "óc",
        Regex("uck$") to "úc",
        Regex("ash$") to "át",
        Regex("esh$") to "ét",
        Regex("ish$") to "ít",
        Regex("osh$") to "ốt",
        Regex("ush$") to "út",
        Regex("ath$") to "át",
        Regex("eth$") to "ét",
        Regex("ith$") to "ít",
        Regex("oth$") to "ót",
        Regex("uth$") to "út",
        Regex("ate$") to "ây",
        Regex("ete$") to "ét",
        Regex("ite$") to "ai",
        Regex("ote$") to "ốt",
        Regex("ute$") to "út",
        Regex("ade$") to "ây",
        Regex("ede$") to "ét",
        Regex("ide$") to "ai",
        Regex("ode$") to "ốt",
        Regex("ude$") to "út",
        Regex("ake$") to "ây",
        Regex("ame$") to "am",
        Regex("ane$") to "an",
        Regex("ape$") to "ếp",
        Regex("eke$") to "ét",
        Regex("eme$") to "êm",
        Regex("ene$") to "en",
        Regex("ike$") to "íc",
        Regex("ime$") to "am",
        Regex("ine$") to "ai",
        Regex("oke$") to "ốc",
        Regex("ome$") to "om",
        Regex("one$") to "oăn",
        Regex("uke$") to "ấc",
        Regex("ume$") to "uym",
        Regex("une$") to "uyn",
        Regex("ase$") to "ây",
        Regex("ise$") to "ai",
        Regex("ose$") to "âu",
        Regex("all$") to "âu",
        Regex("ell$") to "eo",
        Regex("ill$") to "iu",
        Regex("oll$") to "ôn",
        Regex("ull$") to "un",
        Regex("ang$") to "ang",
        Regex("eng$") to "ing",
        Regex("ong$") to "ong",
        Regex("ung$") to "âng",
        Regex("air$") to "e",
        Regex("ear$") to "ia",
        Regex("ire$") to "ai",
        Regex("ure$") to "iu",
        Regex("our$") to "ao",
        Regex("ore$") to "o",
        Regex("ound$") to "ao",
        Regex("ight$") to "ai",
        Regex("aught$") to "ót",
        Regex("ought$") to "ót",
        Regex("eigh$") to "ây",
        Regex("ork$") to "ót",
        Regex("ee$") to "i",
        Regex("ea$") to "i",
        Regex("oo$") to "u",
        Regex("oa$") to "oa",
        Regex("oe$") to "oe",
        Regex("ai$") to "ai",
        Regex("ay$") to "ay",
        Regex("au$") to "au",
        Regex("aw$") to "â",
        Regex("ei$") to "ây",
        Regex("ey$") to "ây",
        Regex("oi$") to "oi",
        Regex("oy$") to "oi",
        Regex("ou$") to "u",
        Regex("ow$") to "ô",
        Regex("ue$") to "ue",
        Regex("ui$") to "ui",
        Regex("ie$") to "ai",
        Regex("eu$") to "iu",
        Regex("ar$") to "a",
        Regex("er$") to "ơ",
        Regex("ir$") to "ơ",
        Regex("or$") to "o",
        Regex("ur$") to "ơ",
        Regex("al$") to "an",
        Regex("el$") to "eo",
        Regex("il$") to "iu",
        Regex("ol$") to "ôn",
        Regex("ul$") to "un",
        Regex("ab$") to "áp",
        Regex("ad$") to "át",
        Regex("ag$") to "ác",
        Regex("ak$") to "át",
        Regex("ap$") to "áp",
        Regex("at$") to "át",
        Regex("eb$") to "ép",
        Regex("ed$") to "ét",
        Regex("eg$") to "ét",
        Regex("ek$") to "éc",
        Regex("ep$") to "ép",
        Regex("et$") to "ét",
        Regex("ib$") to "íp",
        Regex("id$") to "ít",
        Regex("ig$") to "íc",
        Regex("ik$") to "íc",
        Regex("ip$") to "íp",
        Regex("it$") to "ít",
        Regex("ob$") to "óp",
        Regex("od$") to "ót",
        Regex("og$") to "óc",
        Regex("ok$") to "óc",
        Regex("op$") to "óp",
        Regex("ot$") to "ót",
        Regex("ub$") to "úp",
        Regex("ud$") to "út",
        Regex("ug$") to "úc",
        Regex("uk$") to "úc",
        Regex("up$") to "úp",
        Regex("ut$") to "út",
        Regex("am$") to "am",
        Regex("an$") to "an",
        Regex("em$") to "em",
        Regex("en$") to "en",
        Regex("im$") to "im",
        Regex("in$") to "in",
        Regex("om$") to "om",
        Regex("on$") to "on",
        Regex("um$") to "âm",
        Regex("un$") to "ân",
        Regex("as$") to "ẹt",
        Regex("es$") to "ẹt",
        Regex("is$") to "ít",
        Regex("os$") to "ọt",
        Regex("us$") to "ợt",
        Regex("aa$") to "a",
        Regex("ii$") to "i",
        Regex("uu$") to "u"
    )

    private val generalRules: List<Pair<Regex, String>> = listOf(
        Regex("j") to "d",
        Regex("z") to "d",
        Regex("w") to "u",
        Regex("f") to "ph",
        Regex("s") to "x",
        Regex("c") to "k",
        Regex("q") to "ku"
    )

    fun isVietnameseWord(word: String): Boolean {
        val w = word.lowercase().trim()
        return when {
            w.isEmpty() -> false
            vnAccentRegex.containsMatchIn(w) -> true
            enSpecialChars.containsMatchIn(w) -> false
            else -> matchesVietnameseSyllable(w)
        }
    }

    private fun matchesVietnameseSyllable(w: String): Boolean {
        val match = syllableRegex.matchEntire(w) ?: return false
        val onset = match.groupValues[1]
        val vowel = match.groupValues[2]
        val ending = match.groupValues[3]
        val onsetValid = onset.isEmpty() || onset in vnOnsets
        val endingValid = ending.isEmpty() || ending in vnEndings
        val vowelValid = !foreignVowelCluster.containsMatchIn(vowel) || vowel in allowedVnVowelClusters
        return onsetValid && endingValid && vowelValid
    }

    fun transliterateWord(word: String): String {
        if (word.isEmpty() || isVietnameseWord(word)) return word
        return englishToVietnamese(word)
    }

    fun englishToVietnamese(word: String): String {
        var w = word.lowercase().trim()
        if (w.isEmpty()) return ""
        if (w.startsWith('y')) w = "d" + w.drop(1)
        if (w.startsWith('d')) w = "đ" + w.drop(1)
        w = applyRules(w, highPriorityRules)
        w = applyRules(w, endingRules)
        w = applyRules(w, generalRules)
        w = consonantYPattern.replace(w, "$1i")
        w = yEndPattern.replace(w, "i")
        val parts = syllableSplitPattern.findAll(w).map { it.value }.toList()
        return if (parts.isEmpty()) {
            w
        } else {
            parts.mapNotNull { processSyllable(it).takeIf(String::isNotEmpty) }.joinToString("-")
        }
    }

    private fun processSyllable(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith('y')) s = "d" + s.drop(1)
        s = applyRules(s, highPriorityRules)
        s = applyRules(s, endingRules)
        s = applyRules(s, generalRules)
        s = consonantYPattern.replace(s, "$1i")
        s = yEndPattern.replace(s, "i")
        s = cleanConsonantClusters(s)
        s = applyCkRule(s)
        return filterEnding(s)
    }

    private fun applyRules(input: String, rules: List<Pair<Regex, String>>): String {
        var w = input
        for ((pattern, replacement) in rules) {
            w = pattern.replace(w, replacement)
        }
        return w
    }

    private fun cleanConsonantClusters(input: String): String {
        val p = doubleConsonantPattern.replace(input, "$1")
        val sb = StringBuilder(p.length)
        var i = 0
        while (i < p.length) {
            if (i < p.lastIndex && p[i] in consonants && p[i + 1] in consonants) {
                val pair = p.substring(i, i + 2)
                if (pair in validConsonantPairs) sb.append(pair) else sb.append(p[i + 1])
                i += 2
            } else {
                sb.append(p[i])
                i += 1
            }
        }
        return sb.toString()
    }

    private val ckExemptPrefixes = listOf("ch", "th", "ph", "sh")

    private fun applyCkRule(p: String): String {
        val isRewriteCandidate = p.length >= 2 &&
            ckExemptPrefixes.none { p.startsWith(it) } &&
            (p[0] == 'k' || p[0] == 'c')
        return if (!isRewriteCandidate) {
            p
        } else {
            val useK = p[1] == 'i' || p[1] == 'e' || p[1] == 'y'
            (if (useK) 'k' else 'c') + p.drop(1)
        }
    }

    private fun filterEnding(p: String): String {
        if (p.length <= 1 || p.last() in vowelSet) return p
        val last = p.last()
        return when {
            last in validEndings -> p
            last == 'l' -> p.dropLast(1) + "n"
            else -> p.dropLast(1)
        }
    }
}
