package com.mersly.tts.vieneu

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VieneuAudioTest {
    private val rate = 24000

    @Test
    fun `silence at both ends is cut down to 40 ms and the edges fade`() {
        // 100 ms of silence, 200 ms of sound, 100 ms of silence: 2400 + 4800 + 2400 samples.
        val wav = FloatArray(2400) + FloatArray(4800) { 1f } + FloatArray(2400)
        val out = VieneuAudio.trimAndFade(wav, rate)
        // lead 2400 and tail 2400 keep 960 each: 9600 - 2 * (2400 - 960) samples.
        assertEquals(6720, out.size)
        assertEquals(0f, out[0])
        assertEquals(0f, out[out.size - 1])
        assertEquals(1f, out[3000])
    }

    @Test
    fun `a wave of only silence keeps the last 40 ms`() {
        assertEquals(960, VieneuAudio.trimAndFade(FloatArray(5000), rate).size)
    }

    @Test
    fun `an empty wave stays empty`() {
        assertEquals(0, VieneuAudio.trimAndFade(FloatArray(0), rate).size)
    }

    @Test
    fun `the fade is a cosine ramp over 15 ms`() {
        val out = VieneuAudio.trimAndFade(FloatArray(4800) { 1f }, rate)
        assertEquals(4800, out.size)
        // 360 samples: ramp[i] = 0.5 - 0.5 * cos(pi * i / 359).
        assertEquals(0f, out[0])
        assertTrue(out[180] in 0.45f..0.55f)
        assertEquals(1f, out[360])
        assertContentEquals(floatArrayOf(out[0]), floatArrayOf(out[out.size - 1]))
    }

    @Test
    fun `a pause is padded only by what the edges lack`() {
        // 0.5 s needs 12000 samples; the previous chunk ends in 2400 silent samples and the next starts with 1200.
        val prev = FloatArray(4800) { 1f } + FloatArray(2400)
        val next = FloatArray(1200) + FloatArray(4800) { 1f }
        assertEquals(12000 - 2400 - 1200, VieneuAudio.padSamples(prev, next, rate, 0.5))
        // Enough silence already: nothing is added.
        assertEquals(0, VieneuAudio.padSamples(FloatArray(20000), FloatArray(20000), rate, 0.5))
    }

    @Test
    fun `the gap classes map to their pauses`() {
        assertEquals(0.70, VieneuAudio.pauseSeconds("para"))
        assertEquals(0.50, VieneuAudio.pauseSeconds("sentence"))
        assertEquals(0.30, VieneuAudio.pauseSeconds("minor"))
        assertEquals(0.50, VieneuAudio.pauseSeconds("unknown"))
        assertEquals(0.0, VieneuAudio.pauseSeconds(null))
    }
}
