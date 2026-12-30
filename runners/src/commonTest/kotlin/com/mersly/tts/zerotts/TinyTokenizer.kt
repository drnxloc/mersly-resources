package com.mersly.tts.zerotts

/** A small `tokenizer.json` in the format of the real one: the eight reserved ids, `<unk>` as 8, then characters. */
internal object TinyTokenizer {
    private const val SPECIALS = "<pad>,<bos>,<eot>,<soa>,<slot>,<eoa>,<en>,<vi>,<unk>"
    private const val CHARACTERS = " !,.0123456789abcdefghijklmnopqrstuvwxyz"
    private val merges = listOf("t" to "h", "th" to "e", "a" to "n", "an" to "d")

    private fun quoted(value: String) = "\"$value\""

    val json: String by lazy {
        val tokens = SPECIALS.split(',') + CHARACTERS.map { it.toString() } + merges.map { it.first + it.second }
        val vocab = tokens.withIndex().joinToString(",") { "${quoted(it.value)}:${it.index}" }
        val added = SPECIALS.split(',').withIndex()
            .joinToString(",") { "{\"id\":${it.index},\"content\":${quoted(it.value)}}" }
        val mergeList = merges.joinToString(",") { "[${quoted(it.first)},${quoted(it.second)}]" }
        """{"added_tokens":[$added],"model":{"type":"BPE","vocab":{$vocab},"merges":[$mergeList]}}"""
    }

    /** The id of [token] in [json]. */
    fun id(token: String): Int =
        (SPECIALS.split(',') + CHARACTERS.map { it.toString() } + merges.map { it.first + it.second }).indexOf(token)
}
