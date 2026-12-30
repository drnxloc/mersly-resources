package com.mersly.tts.supertonic

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Post-processing for synthesized Supertonic audio tails. Ported from upstream `audio_post.py`.
 * Removes detached trailing vocoder noise bursts and applies a short fade-out.
 */
object SupertonicAudioPost {
    private const val FRAME_SECONDS = 0.02
    private const val SEARCH_SECONDS = 0.6
    private const val GAP_RMS = 0.01
    private const val MIN_GAP_SECONDS = 0.05
    private const val MAX_BURST_SECONDS = 0.35
    private const val BURST_PEAK = 0.4f
    private const val SILENCE_PEAK = 0.05f
    private const val KEEP_PAUSE_SECONDS = 0.05
    private const val FADE_SECONDS = 0.03

    fun cleanTail(wav: FloatArray, sampleRate: Int): FloatArray {
        if (wav.isEmpty() || sampleRate <= 0) return wav
        val cut = detachedBurstStart(wav, sampleRate)
        val trimmedLen = if (cut != null) {
            minOf(wav.size, cut + (KEEP_PAUSE_SECONDS * sampleRate).toInt())
        } else {
            wav.size
        }
        val out = wav.copyOf(trimmedLen)
        val fadeSamples = minOf(out.size, (FADE_SECONDS * sampleRate).toInt())
        if (fadeSamples > 1) {
            val denom = (fadeSamples - 1).toFloat()
            val start = out.size - fadeSamples
            for (i in 0 until fadeSamples) {
                val gain = 1.0f - (i / denom)
                out[start + i] *= gain
            }
        } else if (fadeSamples == 1) {
            out[out.lastIndex] = 0f
        }
        return out
    }

    private fun detachedBurstStart(wav: FloatArray, sampleRate: Int): Int? {
        val frame = (FRAME_SECONDS * sampleRate).toInt().coerceAtLeast(1)
        val start = maxOf(0, wav.size - (SEARCH_SECONDS * sampleRate).toInt())
        val minGapSamples = MIN_GAP_SECONDS * sampleRate
        var gapStart: Int? = null
        var run = 0
        var best: Int? = null

        var i = start
        while (i < wav.size - frame) {
            var sumSq = 0.0
            for (j in i until i + frame) {
                val v = wav[j].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / frame)
            if (rms < GAP_RMS) {
                if (run == 0) gapStart = i
                run += frame
            } else {
                if (run >= minGapSamples) best = gapStart
                run = 0
            }
            i += frame
        }
        if (run >= minGapSamples) best = gapStart
        if (best == null) return null

        val afterStart = minOf(wav.size, best + minGapSamples.toInt())
        val afterLen = wav.size - afterStart
        var peak = 0f
        for (j in afterStart until wav.size) {
            val a = abs(wav[j])
            if (a > peak) peak = a
        }
        if (peak < SILENCE_PEAK) return best
        if (afterLen <= (MAX_BURST_SECONDS * sampleRate).toInt() && peak >= BURST_PEAK) {
            return best
        }
        return null
    }
}
