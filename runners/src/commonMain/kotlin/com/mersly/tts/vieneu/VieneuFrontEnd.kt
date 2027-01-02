package com.mersly.tts.vieneu

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The text vocabulary of the model: the `vocab`, `bos_id`, `eos_id`, and `emotion_tags` of the pack's `config.json`. */
class VieneuVocab(
    val vocab: Map<String, Int>,
    val bos: Int,
    val eos: Int,
    val emotionTags: Map<String, String>
) {
    @Serializable
    private class Config(
        val vocab: Map<String, Int>,
        @SerialName("bos_id") val bos: Int,
        @SerialName("eos_id") val eos: Int,
        @SerialName("emotion_tags") val emotionTags: Map<String, String> = emptyMap()
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(configJson: String): VieneuVocab {
            val config = json.decodeFromString(Config.serializer(), configJson)
            return VieneuVocab(config.vocab, config.bos, config.eos, config.emotionTags)
        }
    }
}

/** The phoneme ids of one text chunk and the boundary after it (`para`, `sentence`, `minor`; null after the last). */
class VieneuChunk(val ids: LongArray, val gapAfter: String?)

/**
 * Text to model ids: chunks the text, phonemises each chunk through [g2p], and encodes the phonemes. A port of
 * `phonemize_text_with_emotions` (`vieneu_utils/phonemize_text.py:122-154`) and `encode_phones` (`vieneu/v3nano.py:227-243`)
 * of `vieneu` 3.8.3 (Apache-2.0).
 */
class VieneuFrontEnd(private val vocab: VieneuVocab, private val g2p: G2pEngine) {
    fun ids(text: String): List<VieneuChunk> {
        val chunks = VieneuChunker.normalizeToChunks(text, g2p)
        return chunks.chunks.mapIndexed { index, chunk ->
            VieneuChunk(encodePhones(phonemize(chunk)), chunks.gaps.getOrNull(index))
        }
    }

    /** Phonemes of one chunk; an inline cue (`[cười]`, `<|emotion_k|>`) stays an emotion token, not spelled out. */
    fun phonemize(text: String): String = phonemize(text, finalClause = true)

    /** Phonemes of one chunk; when [finalClause] is false, trailing period normalization is skipped to preserve flow. */
    fun phonemize(text: String, finalClause: Boolean): String {
        if (!VieneuChunker.containsCue(text)) return g2p.phonemize(text, puncNorm = finalClause) ?: g2p.fail("phonemize")
        var out = ""
        VieneuChunker.splitEmotionParts(text).forEachIndexed { index, part ->
            val token = if (index % 2 == 1) VieneuChunker.emotionTagToken(part) else null
            if (token != null) {
                out = if (out.isNotEmpty()) "$out $token" else token
                return@forEachIndexed
            }
            // A fragment between cues keeps its punctuation: no `.` is forced into the middle of a sentence.
            val phonemes = if (part.isNotBlank()) g2p.phonemize(part, puncNorm = false) ?: g2p.fail("phonemize") else ""
            if (phonemes.isEmpty()) return@forEachIndexed
            out = when {
                out.isEmpty() -> phonemes
                phonemes[0] in ATTACHING_PUNCT -> out + phonemes
                else -> "$out $phonemes"
            }
        }
        return if (finalClause) g2p.mustPuncNorm(out) else out
    }

    /** `[bos] + ids + [eos]`; a character outside the vocabulary is dropped. */
    fun encodePhones(phones: String): LongArray {
        var text = phones
        for ((tag, char) in vocab.emotionTags) text = text.replace(tag, char)
        val ids = mutableListOf(vocab.bos.toLong())
        var i = 0
        while (i < text.length) {
            val size = if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
            vocab.vocab[text.substring(i, i + size)]?.let { ids.add(it.toLong()) }
            i += size
        }
        ids.add(vocab.eos.toLong())
        return ids.toLongArray()
    }

    private companion object {
        const val ATTACHING_PUNCT = ".,!?;:…)]}\"'’”"
    }
}
