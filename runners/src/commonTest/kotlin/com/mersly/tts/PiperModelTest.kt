package com.mersly.tts

import com.mersly.tts.OptionalVoiceInstall
import com.mersly.tts.piper.PiperModel
import com.mersly.tts.PackFileReader
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PiperModelTest {
    private val baseVoicesJson = """
        {
          "voices": [
            { "id": "default_bac", "name": "Hải Yến", "file": "default_bac.onnx", "region": "bac" }
          ]
        }
    """.trimIndent()

    private val baseConfigJson = """
        {
          "audio": { "sample_rate": 22050 },
          "inference": { "noise_scale": 0.667, "length_scale": 1.0, "noise_w": 0.8 },
          "phoneme_id_map": {
            "^": [1], "$": [2], "_": [0], " ": [3],
            "z": [10], "j": [11], "ˈ": [12], "a": [13], "ː": [14], "1": [15]
          }
        }
    """.trimIndent()

    private val optionalConfigJson = """
        {
          "audio": { "sample_rate": 24000 },
          "num_speakers": 4,
          "inference": { "noise_scale": 0.5, "length_scale": 1.1, "noise_w": 0.7 },
          "phoneme_id_map": {
            "^": [1], "$": [2], "_": [0], " ": [3],
            "z": [10], "j": [11], "ˈ": [12], "a": [13], "ː": [14], "1": [15]
          }
        }
    """.trimIndent()

    private class RecordingSession : ModelSession {
        var lastInputs: Map<String, Tensor>? = null
        var closed = false

        override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
            lastInputs = inputs
            return mapOf("output" to Tensor(longArrayOf(4L), floats = floatArrayOf(0.1f, -0.2f, 0.3f, 0f)))
        }

        override fun close() {
            closed = true
        }
    }

    private class RecordingRuntime : ModelRuntime {
        val openedPaths = mutableListOf<String>()
        val sessions = mutableMapOf<String, RecordingSession>()

        override fun available(): Boolean = true

        override suspend fun open(path: String): ModelSession {
            openedPaths += path
            return RecordingSession().also { sessions[path] = it }
        }
    }

    private fun packReader(files: Map<String, String>) = PackFileReader { rel ->
        files[rel]?.encodeToByteArray() ?: error("Missing file: $rel")
    }

    @Test
    fun `merges bundled and optional voices with per-voice config region sid and pack fallback`() =
        runTest {
            val optWithConfig = OptionalVoiceInstall(
                packId = "piper-vi",
                voiceId = "ngoc_huyen",
                name = "Ngọc Huyền",
                directory = "/voices/piper-vi-voices/ngoc_huyen",
                files = listOf("ngoc_huyen.onnx", "ngoc_huyen.onnx.json"),
                region = "nam"
            )
            val optFallback = OptionalVoiceInstall(
                packId = "piper-vi",
                voiceId = "minh_tuan",
                name = "Minh Tuấn",
                directory = "/voices/piper-vi-voices/minh_tuan",
                files = listOf("minh_tuan.onnx"),
                region = "bac"
            )
            val runtime = RecordingRuntime()
            val model = assertNotNull(
                PiperModel.open(
                    directory = "/voices/piper-vi-v1",
                    runtime = runtime,
                    nfc = { it },
                    reader = packReader(mapOf("voices.json" to baseVoicesJson, "config.json" to baseConfigJson)),
                    optionalVoices = listOf(optWithConfig, optFallback),
                    readExternalText = { path ->
                        val expected = "/voices/piper-vi-voices/ngoc_huyen/ngoc_huyen.onnx.json"
                        if (path == expected) optionalConfigJson else null
                    }
                )
            )

            assertEquals(listOf("Hải Yến", "Ngọc Huyền", "Minh Tuấn"), model.speakers)

            // Optional voice with sibling .onnx.json uses nam region ('d' -> 'j' = id 11), custom scales, and sid tensor
            val namAudio = model.synthesize("da", "Ngọc Huyền")
            assertEquals(4, namAudio.size)
            assertEquals(24_000, model.sampleRate)
            val namPath = "/voices/piper-vi-voices/ngoc_huyen/ngoc_huyen.onnx"
            val namInputs = assertNotNull(runtime.sessions[namPath]?.lastInputs)
            assertTrue(11L in namInputs.getValue("input").longs!!)
            assertEquals(0.5f, namInputs.getValue("scales").floats!![0])
            assertEquals(0L, namInputs.getValue("sid").longs!!.single())

            // Optional voice without sibling .onnx.json falls back to pack config.json ('d' -> 'z' = id 10, no sid)
            val bacAudio = model.synthesize("da", "Minh Tuấn")
            assertEquals(4, bacAudio.size)
            assertEquals(22_050, model.sampleRate)
            assertTrue(runtime.sessions[namPath]!!.closed)
            val bacPath = "/voices/piper-vi-voices/minh_tuan/minh_tuan.onnx"
            val bacInputs = assertNotNull(runtime.sessions[bacPath]?.lastInputs)
            assertTrue(10L in bacInputs.getValue("input").longs!!)
            assertEquals(0.667f, bacInputs.getValue("scales").floats!![0])
            assertNull(bacInputs["sid"])
        }

    @Test
    fun `loads optional nghitts csv dictionaries from pack directory when present`() =
        runTest {
            val runtime = RecordingRuntime()
            val model = assertNotNull(
                PiperModel.open(
                    directory = "/voices/piper-vi-v3",
                    runtime = runtime,
                    nfc = { it },
                    reader = packReader(
                        mapOf(
                            "voices.json" to baseVoicesJson,
                            "config.json" to baseConfigJson,
                            "acronyms.csv" to "acronym,transliteration\nXYZ,da\n",
                            "non-vietnamese-words.csv" to "original,transliteration\nwidget,da\n"
                        )
                    )
                )
            )

            // Both acronym XYZ and CSV loanword widget map to "da" -> IPA contains 'z' (10) and 'a' (13)
            val audio = model.synthesize("XYZ widget", "Hải Yến")
            assertEquals(4, audio.size)
            val inputs = assertNotNull(runtime.sessions["/voices/piper-vi-v3/default_bac.onnx"]?.lastInputs)
            val ids = inputs.getValue("input").longs!!
            assertTrue(10L in ids)
            assertTrue(13L in ids)
        }
}
