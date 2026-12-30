package com.mersly.tts.vifasttts

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin inverse STFT (overlap-add with periodic Hann window) matching `torch.istft(center=True, hann)`
 * and upstream `vifasttts/runtime/istft.py`. Requires a power-of-two [nFft].
 */
object Istft {
    /** Builds the periodic Hann window matching `torch.hann_window(length, periodic=True)`. */
    fun hannWindow(length: Int): DoubleArray {
        val w = DoubleArray(length)
        val factor = 2.0 * PI / length
        for (i in 0 until length) {
            w[i] = 0.5 - 0.5 * cos(factor * i)
        }
        return w
    }

    /**
     * Converts a 2D complex spectrogram laid out row-major as `[bins, frames]` (where `bins = nFft / 2 + 1`)
     * into a mono float waveform. When [center] is true, trims `nFft / 2` samples on each side, yielding
     * `(frames - 1) * hopLength` samples.
     */
    fun istft(
        real: FloatArray,
        imag: FloatArray,
        bins: Int,
        frames: Int,
        nFft: Int = 1024,
        hopLength: Int = 256,
        winLength: Int = nFft,
        center: Boolean = true
    ): FloatArray {
        require(nFft > 0 && (nFft and (nFft - 1)) == 0) { "nFft must be a positive power of two, got $nFft" }
        require(bins == nFft / 2 + 1) { "expected bins=${nFft / 2 + 1}, got $bins" }
        require(frames >= 1) { "frames must be >= 1, got $frames" }
        require(real.size >= bins * frames && imag.size >= bins * frames) { "spectrogram buffer too small" }

        val window = hannWindow(winLength)
        val paddedWindow = DoubleArray(nFft)
        val winOffset = (nFft - winLength) / 2
        window.copyInto(paddedWindow, destinationOffset = winOffset)
        val windowSq = DoubleArray(nFft) { paddedWindow[it] * paddedWindow[it] }

        val total = (frames - 1) * hopLength + nFft
        val output = DoubleArray(total)
        val envelope = DoubleArray(total)

        val bufRe = DoubleArray(nFft)
        val bufIm = DoubleArray(nFft)
        val half = nFft / 2
        val plan = FftPlan(nFft)

        for (t in 0 until frames) {
            // Reconstruct Hermitian-symmetric full spectrum for complex inverse FFT.
            bufRe[0] = real[t].toDouble()
            bufIm[0] = 0.0
            bufRe[half] = real[half * frames + t].toDouble()
            bufIm[half] = 0.0
            for (k in 1 until half) {
                val idx = k * frames + t
                val re = real[idx].toDouble()
                val im = imag[idx].toDouble()
                bufRe[k] = re
                bufIm[k] = im
                val mirror = nFft - k
                bufRe[mirror] = re
                bufIm[mirror] = -im
            }
            plan.ifftInPlace(bufRe, bufIm)
            val start = t * hopLength
            for (n in 0 until nFft) {
                val w = paddedWindow[n]
                output[start + n] += bufRe[n] * w
                envelope[start + n] += windowSq[n]
            }
        }

        val trim = if (center) nFft / 2 else 0
        val outLen = (total - 2 * trim).coerceAtLeast(0)
        val result = FloatArray(outLen)
        for (i in 0 until outLen) {
            val idx = i + trim
            val denom = if (envelope[idx] > 1e-11) envelope[idx] else 1e-11
            result[i] = (output[idx] / denom).toFloat()
        }
        return result
    }

    private class FftPlan(val n: Int) {
        private val bitRev = IntArray(n)
        private val cosTable = DoubleArray(n / 2)
        private val sinTable = DoubleArray(n / 2)

        init {
            val bits = 31 - n.countLeadingZeroBits()
            for (i in 0 until n) {
                var r = 0
                var x = i
                for (b in 0 until bits) {
                    r = (r shl 1) or (x and 1)
                    x = x shr 1
                }
                bitRev[i] = r
            }
            val factor = 2.0 * PI / n
            for (k in 0 until n / 2) {
                cosTable[k] = cos(factor * k)
                sinTable[k] = sin(factor * k) // Positive angle for inverse FFT.
            }
        }

        fun ifftInPlace(re: DoubleArray, im: DoubleArray) {
            for (i in 0 until n) {
                val j = bitRev[i]
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var size = 2
            while (size <= n) {
                val half = size shr 1
                val step = n / size
                var base = 0
                while (base < n) {
                    for (k in 0 until half) {
                        val tw = k * step
                        val wr = cosTable[tw]
                        val wi = sinTable[tw]
                        val i1 = base + k
                        val i2 = i1 + half
                        val vr = re[i2] * wr - im[i2] * wi
                        val vi = re[i2] * wi + im[i2] * wr
                        re[i2] = re[i1] - vr
                        im[i2] = im[i1] - vi
                        re[i1] += vr
                        im[i1] += vi
                    }
                    base += size
                }
                size = size shl 1
            }
            val invN = 1.0 / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }
}
