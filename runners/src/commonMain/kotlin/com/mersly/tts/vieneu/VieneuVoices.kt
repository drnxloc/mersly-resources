package com.mersly.tts.vieneu

import com.mersly.tts.VietnameseVoiceNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One preset voice: the 192-float x-vector and the 50 x 256 style, flattened row by row. */
class VieneuVoice(val speaker: FloatArray, val style: FloatArray)

/**
 * The preset voices of `voices_v3_nano.json` (`vieneu` 3.8.3, `v3nano.py:341-345`). [names] lists the default voice
 * first and the others in file order.
 */
class VieneuVoices(val names: List<String>, private val voices: Map<String, VieneuVoice>) {
    val default: String = names.first()

    /** The voice [name], or the default voice for a name the file does not hold. */
    operator fun get(name: String): VieneuVoice = voices[name] ?: voices.getValue(default)

    companion object {
        const val DEFAULT_NAME = "Minh Quân"
        const val SPEAKER_SIZE = 192
        const val STYLE_SIZE = 50 * 256

        fun parseNames(json: String): List<String> {
            val root = Json.parseToJsonElement(json).jsonObject
            val presets = root.getValue("presets").jsonObject
            require(presets.isNotEmpty()) { "no preset voices" }
            val wanted = root["default_voice"]?.jsonPrimitive?.content ?: DEFAULT_NAME
            val first = if (wanted in presets) wanted else presets.keys.first()
            return (listOf(first) + presets.keys.filter { it != first }).map { VietnameseVoiceNames.normalize(it) }
        }

        fun parse(json: String): VieneuVoices {
            val root = Json.parseToJsonElement(json).jsonObject
            val presets = root.getValue("presets").jsonObject
            val voices = presets.mapValues { (_, value) ->
                val preset = value.jsonObject
                val speaker = preset.getValue("speaker_emb").jsonArray.map { it.jsonPrimitive.float }.toFloatArray()
                val style = preset.getValue("style").jsonArray
                    .flatMap { row -> row.jsonArray.map { it.jsonPrimitive.float } }.toFloatArray()
                require(speaker.size == SPEAKER_SIZE && style.size == STYLE_SIZE) { "unexpected preset size" }
                VieneuVoice(speaker, style)
            }
            require(voices.isNotEmpty()) { "no preset voices" }
            val wanted = root["default_voice"]?.jsonPrimitive?.content ?: DEFAULT_NAME
            val first = if (wanted in voices) wanted else voices.keys.first()
            val normalizedVoices = LinkedHashMap<String, VieneuVoice>(voices.size)
            val orderedNames = ArrayList<String>(voices.size)
            for (raw in listOf(first) + voices.keys.filter { it != first }) {
                val display = VietnameseVoiceNames.normalize(raw)
                normalizedVoices[display] = voices.getValue(raw)
                if (raw !in normalizedVoices) normalizedVoices[raw] = voices.getValue(raw)
                orderedNames += display
            }
            return VieneuVoices(orderedNames, normalizedVoices)
        }
    }
}
