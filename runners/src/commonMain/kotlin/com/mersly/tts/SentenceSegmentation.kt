package com.mersly.tts

private const val TERMINATORS = ".!?…。！？"
private const val FULL_WIDTH_TERMINATORS = "。！？"
private const val CLOSERS = "\"”’)」』]"
private const val MAX_LIST_NUMBER_DIGITS = 3

private val ALWAYS_PREFIX_ABBREVIATIONS = setOf(
    "mr", "mrs", "ms", "mx", "dr", "prof",
    "capt", "cpt", "sgt", "cpl", "pvt", "adm", "cmdr", "supt", "insp",
    "messrs", "mme", "mlle", "msgr",
    "vs", "cf", "viz", "vol", "vols", "ch", "chap", "pp", "pg", "pgs",
    "eq", "eqs", "para", "ver", "tel", "ext",
    "tp", "gs", "ts", "ths", "bs", "stt"
)

private val CAPITALIZED_TITLE_PREFIXES = setOf(
    "rev", "fr", "br", "hon", "pres", "gov", "sen", "rep", "amb",
    "gen", "lt", "col", "maj", "det", "herr", "frau",
    "q", "p"
)

private val PROPER_NOUN_PREFIXES = setOf("st", "mt", "ft")

private val NUMBER_PREFIXES = setOf(
    "no", "nos", "p", "q", "fig", "figs", "art", "sec", "par", "pt", "ex", "ref", "refs", "op"
)

private val CAPITALIZED_MONTH_DAY_PREFIXES = setOf(
    "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
    "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun"
)

private val CONTINUATION_ABBREVIATIONS = setOf(
    "etc", "inc", "ltd", "llc", "plc", "corp", "co", "bros",
    "jr", "sr", "esq", "al", "ed", "eds", "est", "approx", "ca",
    "min", "max", "avg", "dept", "div", "univ", "assoc",
    "ave", "blvd", "rd", "ln", "ct", "pl", "sq", "hwy", "pkwy", "ste", "apt", "bldg", "fl", "rm", "dist", "twp",
    "oz", "lb", "lbs", "yd", "mi", "km", "cm", "mm", "kg", "mg", "ml", "hr", "hrs", "secs",
    "eg", "ie", "nb", "ps", "pps", "ibid", "trans", "misc",
    "vv"
)

private val ALWAYS_CONTINUING_DOTTED = setOf(
    "e.g.", "i.e.", "n.b.", "p.s.", "p.p.s.", "v.v.", "tp.hcm"
)

private val ENTITY_PREFIX_DOTTED = setOf(
    "u.s.", "u.s.a.", "u.k.", "u.n.", "e.u.", "d.c.", "a.d.", "b.c."
)

private val SENTENCE_STARTERS = setOf(
    "he", "she", "it", "they", "we", "you", "i",
    "the", "a", "an", "this", "that", "these", "those",
    "there", "here", "then", "now", "soon", "later", "still", "yet",
    "but", "and", "or", "so", "for", "nor", "however", "meanwhile",
    "after", "before", "when", "while", "once", "until", "unless", "if", "because", "although", "though",
    "suddenly", "finally", "eventually", "actually", "perhaps", "maybe", "instead", "otherwise",
    "yesterday", "today", "tomorrow", "everyone", "everybody", "someone", "somebody", "nobody", "nothing", "everything",
    "my", "his", "her", "our", "their", "your", "not", "no", "yes", "what", "who", "where", "why", "how"
)

/**
 * The sentences of [text] as character ranges. A sentence ends after a run of terminators and the closing quotes or
 * brackets right behind it, when whitespace or the end of the text follows; the full width terminators end a sentence
 * with nothing after them. Non-sentence periods (titles like `Mr.`/`Ms.`, initials like `J. K. Rowling`, dotted
 * abbreviations like `e.g.`/`U.S.`, decimals, and mid-sentence ellipses) do not split a sentence.
 */
fun sentenceRanges(text: String): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var at = 0
    while (at < text.length) {
        while (at < text.length && text[at].isWhitespace()) at++
        if (at >= text.length) break
        val end = sentenceEnd(text, at)
        ranges += at until end
        at = end
    }
    return ranges
}

/** Splits [text] into non-blank sentences using [sentenceRanges]. */
fun splitSentences(text: String): List<String> = sentenceRanges(text).map { text.substring(it) }

/** Splits [text] by newlines first, then into sentences within each line (for TTS model chunking). */
fun splitSpeechSentences(text: String): List<String> =
    text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .flatMap { line -> splitSentences(line).asSequence() }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()

private fun sentenceEnd(text: String, start: Int): Int {
    var at = start
    while (at < text.length) {
        if (text[at] !in TERMINATORS) {
            at++
            continue
        }
        val termStart = at
        var termEnd = at
        var wide = false
        while (termEnd < text.length && text[termEnd] in TERMINATORS) {
            if (text[termEnd] in FULL_WIDTH_TERMINATORS) wide = true
            termEnd++
        }
        var after = termEnd
        while (after < text.length && text[after] in CLOSERS) after++
        val isBoundary = wide || after >= text.length ||
            (text[after].isWhitespace() && !shouldKeepAcrossBreak(text, termStart, termEnd, after))
        if (isBoundary) return after
        at = after
    }
    var end = text.length
    while (end > start + 1 && text[end - 1].isWhitespace()) end--
    return end
}

private fun shouldKeepAcrossBreak(text: String, termStart: Int, termEnd: Int, after: Int): Boolean {
    val singlePeriod = termEnd == termStart + 1 && text[termStart] == '.' && after == termEnd
    val isEllipsis = isEllipsisRun(text, termStart, termEnd) &&
        (after == termEnd || (termEnd until after).all { text[it] in CLOSERS })
    return when {
        singlePeriod -> isNonSentencePeriod(text, termStart)
        isEllipsis -> {
            val nextIndex = nextNonWhitespaceIndex(text, after)
            nextIndex < text.length && text[nextIndex].isLowerCase()
        }
        else -> false
    }
}

private fun isEllipsisRun(text: String, termStart: Int, termEnd: Int): Boolean =
    (termEnd == termStart + 1 && text[termStart] == '…') ||
        (termEnd - termStart >= 2 && (termStart until termEnd).all { text[it] == '.' })

/**
 * Returns `true` when the single period at [dotIndex] (followed by whitespace) is part of an abbreviation,
 * title, initial, dotted acronym, or line-leading list marker rather than the end of a sentence.
 */
fun isNonSentencePeriod(text: String, dotIndex: Int): Boolean {
    val nextIndex = if (dotIndex in 1 until text.length && text[dotIndex] == '.') {
        nextNonWhitespaceIndex(text, dotIndex + 1)
    } else {
        text.length
    }
    val tokenStart = if (nextIndex < text.length) findTokenStart(text, dotIndex) else dotIndex
    val token = if (tokenStart < dotIndex) text.substring(tokenStart, dotIndex) else ""
    if (token.isEmpty()) return false

    val nextChar = text[nextIndex]
    val nextWord = extractLeadingWord(text, nextIndex).lowercase()
    return when {
        isLineLeadingListNumber(text, tokenStart, token) -> true
        '.' in token -> isNonSentenceDottedToken(token, nextChar, nextWord)
        token.length == 1 -> isNonSentenceSingleLetter(text, tokenStart, token[0], nextIndex, nextChar, nextWord)
        else -> isNonSentenceWordAbbreviation(token, nextChar, nextWord)
    }
}

private fun isLineLeadingListNumber(text: String, tokenStart: Int, token: String): Boolean {
    val isShortNumber = token.length in 1..MAX_LIST_NUMBER_DIGITS && token.all { it.isDigit() }
    var leadingOnly = isShortNumber
    var i = tokenStart - 1
    while (leadingOnly && i >= 0 && text[i] != '\n') {
        if (!text[i].isWhitespace()) leadingOnly = false
        i--
    }
    return leadingOnly
}

private fun isNonSentenceDottedToken(token: String, nextChar: Char, nextWord: String): Boolean {
    val compact = "$token.".lowercase()
    return compact in ALWAYS_CONTINUING_DOTTED ||
        nextChar.isLowerCase() ||
        nextChar.isDigit() ||
        (compact in ENTITY_PREFIX_DOTTED && nextWord !in SENTENCE_STARTERS)
}

private fun isNonSentenceSingleLetter(
    text: String,
    tokenStart: Int,
    ch: Char,
    nextIndex: Int,
    nextChar: Char,
    nextWord: String
): Boolean = when {
    ch == 'v' && nextChar.isUpperCase() -> true
    (ch == 'Q' || ch == 'P') && (nextChar.isDigit() || nextChar.isUpperCase()) -> true
    (ch == 'q' || ch == 'p') && nextChar.isDigit() -> true
    ch !in 'A'..'Z' -> false
    ch == 'I' -> hasFollowingSurname(text, nextIndex) &&
        (isInitialAt(text, nextIndex) || isMiddleInitialI(text, tokenStart))
    else -> hasFollowingSurname(text, nextIndex) || (nextChar.isLowerCase() && nextWord.isNotEmpty())
}

private fun isInitialAt(text: String, index: Int): Boolean =
    index + 1 < text.length && text[index] in 'A'..'Z' && text[index + 1] == '.'

private fun hasFollowingSurname(text: String, fromIndex: Int): Boolean {
    var cursor = fromIndex
    while (isInitialAt(text, cursor)) {
        cursor = nextNonWhitespaceIndex(text, cursor + 2)
    }
    val word = if (cursor < text.length) extractLeadingWord(text, cursor) else ""
    return word.length >= 2 && word[0].isUpperCase() && word.lowercase() !in SENTENCE_STARTERS
}

private fun isMiddleInitialI(text: String, tokenStart: Int): Boolean {
    val prevWord = extractPreviousWord(text, tokenStart)
    return prevWord.length > 1 && prevWord[0].isUpperCase() && prevWord.lowercase() !in SENTENCE_STARTERS
}

private fun isNonSentenceWordAbbreviation(token: String, nextChar: Char, nextWord: String): Boolean {
    val lower = token.lowercase()
    val capitalized = token[0].isUpperCase()
    return when {
        lower in ALWAYS_PREFIX_ABBREVIATIONS -> true
        capitalized && lower in CAPITALIZED_TITLE_PREFIXES -> true
        lower in PROPER_NOUN_PREFIXES -> isProperNounPrefixContinuation(capitalized, nextChar, nextWord)
        lower in NUMBER_PREFIXES -> nextChar.isDigit()
        capitalized && lower in CAPITALIZED_MONTH_DAY_PREFIXES -> nextChar.isDigit() || nextChar.isLowerCase()
        lower in CONTINUATION_ABBREVIATIONS -> nextChar.isLowerCase() || nextChar.isDigit()
        else -> false
    }
}

private fun isProperNounPrefixContinuation(capitalized: Boolean, nextChar: Char, nextWord: String): Boolean =
    if (capitalized) {
        nextChar.isDigit() || nextChar.isLowerCase() || nextWord !in SENTENCE_STARTERS
    } else {
        nextChar.isDigit() || nextChar.isLowerCase()
    }

private fun nextNonWhitespaceIndex(text: String, from: Int): Int {
    var i = from
    while (i < text.length && text[i].isWhitespace()) i++
    return i
}

private fun findTokenStart(text: String, dotIndex: Int): Int {
    var i = dotIndex - 1
    while (i >= 0 && isTokenChar(text[i])) i--
    var start = i + 1
    while (start < dotIndex && !text[start].isLetterOrDigit()) start++
    return start
}

private fun isTokenChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '.' || ch == '\'' || ch == '’'

private fun extractLeadingWord(text: String, start: Int): String {
    var i = start
    while (i < text.length && text[i].isLetter()) i++
    return text.substring(start, i)
}

private fun extractPreviousWord(text: String, before: Int): String {
    var end = before - 1
    while (end >= 0 && text[end].isWhitespace()) end--
    if (end < 0) return ""
    var start = end
    while (start >= 0 && text[start].isLetter()) start--
    return text.substring(start + 1, end + 1)
}
