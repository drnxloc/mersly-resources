package com.mersly.tts.vieneu

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The sample-level steps after the codec: [trimAndFade] (`trim_and_fade`, `vieneu_utils/core_utils.py:193`), the pause
 * between chunks ([padSamples] is `pause_pad_samples`, `:215`) and [join] (`join_audio_chunks` with `silence_ps`, `:230`).
 * Constants are `core_utils.py:76-82`.
 */
object VieneuAudio {
    private const val THRESHOLD_DB = -45.0
    private const val KEEP_SECONDS = 0.04
    private const val FADE_SECONDS = 0.015
    private const val WINDOW_SECONDS = 0.01

    /** `V3_GAP_SILENCE` of `gaps_to_silence` (`core_utils.py:76`): an unknown class is a sentence pause; none means no pause. */
    fun pauseSeconds(gap: String?): Double = when (gap) {
        null -> 0.0
        "para" -> 0.70
        "minor" -> 0.30
        else -> 0.50
    }

    /** `(lead, tail)`: the silent samples at the start and the end, by the mean |x| of 10 ms windows (`edge_silence`, `:165`). */
    fun edgeSilence(wav: FloatArray, rate: Int): Pair<Int, Int> {
        val window = max(1, (WINDOW_SECONDS * rate).toInt())
        val windows = wav.size / window
        if (windows == 0) return wav.size to 0
        val threshold = 10.0.pow(THRESHOLD_DB / 20)
        var first = -1
        var last = -1
        for (w in 0 until windows) {
            var sum = 0.0
            for (i in w * window until (w + 1) * window) sum += abs(wav[i])
            if (sum / window > threshold) {
                if (first < 0) first = w
                last = w
            }
        }
        if (first < 0) return wav.size to 0
        return first * window to wav.size - (last + 1) * window
    }

    /** Cuts the silence at both ends down to 40 ms, then fades both edges with a 15 ms cosine ramp. */
    fun trimAndFade(wav: FloatArray, rate: Int): FloatArray {
        if (wav.isEmpty()) return wav
        val (lead, tail) = edgeSilence(wav, rate)
        val keep = (KEEP_SECONDS * rate).toInt()
        val out = wav.copyOfRange(max(0, lead - keep), wav.size - max(0, tail - keep))
        val n = min((FADE_SECONDS * rate).toInt(), out.size / 2)
        for (i in 0 until n) {
            val ramp = (0.5 - 0.5 * cos(if (n == 1) 0.0 else PI * i / (n - 1))).toFloat()
            out[i] *= ramp
            out[out.size - 1 - i] *= ramp
        }
        return out
    }

    /** Zeros to insert so that the silence of the two edges plus the pad reaches [pauseSeconds]; 0 when there is enough. */
    fun padSamples(previous: FloatArray, next: FloatArray, rate: Int, pauseSeconds: Double): Int {
        val (leadOfPrevious, silentTail) = edgeSilence(previous, rate)
        val tail = if (leadOfPrevious == previous.size) previous.size else silentTail
        val (lead, _) = edgeSilence(next, rate)
        return max(0, (pauseSeconds * rate).toInt() - tail - lead)
    }

    /** Joins [chunks]; [pauses] holds the minimum pause in seconds after each chunk. The chunks themselves stay whole. */
    fun join(chunks: List<FloatArray>, pauses: List<Double>, rate: Int): FloatArray {
        val pads = IntArray(chunks.size) { index ->
            if (index == 0) 0 else padSamples(chunks[index - 1], chunks[index], rate, pauses.getOrElse(index - 1) { 0.0 })
        }
        val out = FloatArray(chunks.sumOf { it.size } + pads.sum())
        var at = 0
        chunks.forEachIndexed { index, chunk ->
            at += pads[index]
            chunk.copyInto(out, at)
            at += chunk.size
        }
        return out
    }
}
