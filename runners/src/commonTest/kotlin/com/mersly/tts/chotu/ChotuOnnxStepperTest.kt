package com.mersly.tts.chotu

import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChotuOnnxStepperTest {
    @Test
    fun `parses schema file and steps recurrent states with clamping`() = runTest {
        val schemaJson = """
            {
              "models": {
                "chotu_tts_v0_3_int8_mm.onnx": {
                  "inputs": [
                    { "name": "phoneme_chunk", "type": "int64", "shape": [1, null] },
                    { "name": "voice_vec", "type": "float", "shape": [1, 4] },
                    { "name": "commit_len", "type": "int64", "shape": [1] },
                    { "name": "kv_state", "type": "float", "shape": [1, 2] },
                    { "name": "pos_state", "type": "int64", "shape": [1] }
                  ],
                  "outputs": [
                    { "name": "audio_chunk", "type": "float", "shape": [1, null] },
                    { "name": "new_kv_state", "type": "float", "shape": [1, 2] },
                    { "name": "new_pos_state", "type": "int64", "shape": [1] }
                  ]
                }
              }
            }
        """.trimIndent()

        val schema = assertNotNull(OnnxIoSchema.parseSchemaFile(schemaJson, "chotu_tts_v0_3_int8_mm.onnx"))
        val recordedCalls = mutableListOf<Map<String, Tensor>>()
        var step = 0
        val session = object : ModelSession {
            override suspend fun run(inputs: Map<String, Tensor>, outputs: List<String>): Map<String, Tensor> {
                recordedCalls += inputs
                val prevPos = inputs.getValue("pos_state").longs!![0]
                val commit = inputs.getValue("commit_len").longs!![0]
                val audio = if (step == 0) floatArrayOf(0.5f, 2.0f, Float.NaN) else floatArrayOf(-2.0f, 0.25f)
                step++
                return mapOf(
                    "audio_chunk" to Tensor(longArrayOf(1L, audio.size.toLong()), floats = audio),
                    "new_kv_state" to Tensor(longArrayOf(1L, 2L), floats = floatArrayOf(step.toFloat(), step * 2f)),
                    "new_pos_state" to Tensor(longArrayOf(1L), longs = longArrayOf(prevPos + commit))
                )
            }

            override fun close() = Unit
        }

        val stepper = ChotuOnnxStepper(session, schema, chunkSize = 2, lookahead = 1, chunkGrowth = 2)
        val audio = stepper.synthesizeIds(longArrayOf(0, 10, 20, 30, 0), floatArrayOf(1f, 2f, 3f, 4f))

        assertEquals(4, stepper.voiceDim)
        assertEquals(2, recordedCalls.size)
        // First call starts with zeroed state tensors.
        assertEquals(0L, recordedCalls[0].getValue("pos_state").longs!![0])
        assertEquals(0f, recordedCalls[0].getValue("kv_state").floats!![0])
        assertEquals(listOf(0L, 10L, 20L), recordedCalls[0].getValue("phoneme_chunk").longs!!.toList())
        // Second call receives updated state tensors from step 0.
        assertEquals(2L, recordedCalls[1].getValue("pos_state").longs!![0])
        assertEquals(1f, recordedCalls[1].getValue("kv_state").floats!![0])
        assertEquals(listOf(20L, 30L, 0L), recordedCalls[1].getValue("phoneme_chunk").longs!!.toList())
        // Clamped finite audio output.
        assertEquals(listOf(0.5f, 1.0f, 0.0f, -1.0f, 0.25f), audio.toList())
        assertTrue(audio.all { it.isFinite() && it in -1f..1f })
    }
}
