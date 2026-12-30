package com.mersly.tts.vifasttts

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IstftTest {
    /** Computes a reference forward STFT with the same periodic Hann window and `center=true` padding. */
    private fun forwardStft(signal: FloatArray, nFft: Int, hop: Int): Pair<FloatArray, FloatArray> {
        val pad = nFft / 2
        val padded = DoubleArray(signal.size + 2 * pad)
        for (i in signal.indices) padded[i + pad] = signal[i].toDouble()
        val window = Istft.hannWindow(nFft)
        val bins = nFft / 2 + 1
        val frames = signal.size / hop + 1
        val real = FloatArray(bins * frames)
        val imag = FloatArray(bins * frames)
        for (t in 0 until frames) {
            val start = t * hop
            for (k in 0 until bins) {
                var re = 0.0
                var im = 0.0
                for (n in 0 until nFft) {
                    val sample = padded[start + n] * window[n]
                    val angle = -2.0 * PI * k * n / nFft
                    re += sample * cos(angle)
                    im += sample * sin(angle)
                }
                real[k * frames + t] = re.toFloat()
                imag[k * frames + t] = im.toFloat()
            }
        }
        return real to imag
    }

    @Test
    fun `reconstructs constant dc signal accurately`() {
        val nFft = 64
        val hop = 16
        val bins = nFft / 2 + 1
        val length = 256
        val dc = 0.25f
        val input = FloatArray(length) { dc }
        val (real, imag) = forwardStft(input, nFft, hop)
        val frames = length / hop + 1

        val wav = Istft.istft(real, imag, bins = bins, frames = frames, nFft = nFft, hopLength = hop, center = true)
        assertEquals((frames - 1) * hop, wav.size)
        for (i in nFft until wav.size - nFft) {
            assertTrue(abs(wav[i] - dc) < 1e-4f, "mismatch at $i: ${wav[i]} vs $dc")
        }
    }

    @Test
    fun `reconstructs pure cosine signal accurately`() {
        val nFft = 64
        val hop = 16
        val bins = nFft / 2 + 1
        val length = 256
        val amp = 0.5f
        val input = FloatArray(length) { i -> (amp * cos(2.0 * PI * 4 * i / nFft)).toFloat() }
        val (real, imag) = forwardStft(input, nFft, hop)
        val frames = length / hop + 1

        val wav = Istft.istft(real, imag, bins = bins, frames = frames, nFft = nFft, hopLength = hop, center = true)
        assertEquals((frames - 1) * hop, wav.size)
        assertTrue(wav.all { it.isFinite() })
        for (i in nFft until wav.size - nFft) {
            assertTrue(abs(wav[i] - input[i]) < 1e-3f, "mismatch at $i: ${wav[i]} vs ${input[i]}")
        }
    }
}
