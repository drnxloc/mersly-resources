package com.mersly.tts.chotu

import com.mersly.tts.ModelSession
import com.mersly.tts.Tensor

/**
 * Streaming-chunked ONNX inference stepper shared by Chotu-TTS v0.3 and VietTiny-TTS.
 *
 * Initializes all recurrent state tensors dynamically from [schema] (zero-filled), runs adaptive chunking
 * (`commit` tokens + `lookahead` halo), optionally slices rhythm-network `hint` and `log_dur` tensors per window,
 * and hands each `new_<state>` output forward to the next step.
 */
class ChotuOnnxStepper(
    private val session: ModelSession,
    private val schema: OnnxIoSchema,
    val chunkSize: Int = 2,
    val lookahead: Int = 2,
    val chunkGrowth: Int = 8
) {
    val voiceDim: Int = schema.input("voice_vec")
        ?.shape
        ?.lastOrNull()
        ?.takeIf { it > 0L }
        ?.toInt()
        ?: DEFAULT_VOICE_DIM

    private val stateInputs: List<TensorSpec> = schema.inputs.filter { it.name !in FIXED_INPUTS }
    private val audioOutputName: String = schema.outputs.firstOrNull()?.name ?: "audio_chunk"
    private val outputNames: List<String> = schema.outputs.map { it.name }.ifEmpty { listOf(audioOutputName) }

    /** Synthesizes phoneme token IDs (including BOS/EOS `0`) with [voiceVec] and optional rhythm tensors. */
    suspend fun synthesizeIds(
        ids: LongArray,
        voiceVec: FloatArray,
        hint: Tensor? = null,
        logDur: Tensor? = null
    ): FloatArray {
        require(chunkSize > 0) { "chunkSize must be > 0" }
        require(lookahead >= 0) { "lookahead must be >= 0" }
        require(chunkGrowth >= 0) { "chunkGrowth must be >= 0" }
        if (ids.isEmpty()) return FloatArray(0)

        var states = initStates()
        val voiceTensor = Tensor(longArrayOf(1L, voiceVec.size.toLong()), floats = voiceVec)
        val hintDim = hint?.shape?.getOrNull(2)?.toInt() ?: 0
        val chunks = mutableListOf<FloatArray>()
        var totalSamples = 0
        var pos = 0
        var chunk = chunkSize

        while (pos < ids.size) {
            val commit = minOf(chunk, ids.size - pos)
            check(commit > 0) { "Streaming chunker made no progress (commit == 0)." }
            val windowEnd = minOf(ids.size, pos + commit + lookahead)
            val windowLen = windowEnd - pos
            val window = ids.copyOfRange(pos, windowEnd)

            val feed = LinkedHashMap<String, Tensor>(4 + states.size + 2)
            feed["phoneme_chunk"] = Tensor(longArrayOf(1L, windowLen.toLong()), longs = window)
            feed["voice_vec"] = voiceTensor
            feed["commit_len"] = Tensor(longArrayOf(1L), longs = longArrayOf(commit.toLong()))

            if (hint != null && hintDim > 0 && schema.input("hint") != null) {
                val hintFloats = checkNotNull(hint.floats) { "hint tensor is not float32" }
                val startOffset = pos * hintDim
                val endOffset = windowEnd * hintDim
                feed["hint"] = Tensor(
                    longArrayOf(1L, windowLen.toLong(), hintDim.toLong()),
                    floats = hintFloats.copyOfRange(startOffset, endOffset)
                )
            }
            if (logDur != null && schema.input("log_dur") != null) {
                val logDurFloats = checkNotNull(logDur.floats) { "log_dur tensor is not float32" }
                feed["log_dur"] = Tensor(
                    longArrayOf(1L, windowLen.toLong()),
                    floats = logDurFloats.copyOfRange(pos, windowEnd)
                )
            }
            feed.putAll(states)

            val out = session.run(feed, outputNames)
            val audio = out[audioOutputName]?.floats ?: out.values.firstOrNull()?.floats
            if (audio != null && audio.isNotEmpty()) {
                chunks += audio
                totalSamples += audio.size
            }

            val nextStates = LinkedHashMap<String, Tensor>(states.size)
            for ((name, prev) in states) {
                nextStates[name] = out["new_$name"] ?: prev
            }
            states = nextStates
            pos += commit
            chunk += chunkGrowth
        }

        if (totalSamples == 0) return FloatArray(0)
        val merged = FloatArray(totalSamples)
        var offset = 0
        for (piece in chunks) {
            for (i in piece.indices) {
                val v = piece[i]
                merged[offset + i] = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
            }
            offset += piece.size
        }
        return merged
    }

    private fun initStates(): Map<String, Tensor> {
        val map = LinkedHashMap<String, Tensor>(stateInputs.size)
        for (spec in stateInputs) {
            val shape = spec.resolvedShape
            val count = spec.elementCount
            map[spec.name] = when {
                spec.isInt64 -> Tensor(shape, longs = LongArray(count))
                spec.isInt32 -> Tensor(shape, ints = IntArray(count))
                spec.isBool -> Tensor(shape, bools = BooleanArray(count))
                else -> Tensor(shape, floats = FloatArray(count))
            }
        }
        return map
    }

    companion object {
        private const val DEFAULT_VOICE_DIM = 224
        private val FIXED_INPUTS = setOf("phoneme_chunk", "voice_vec", "commit_len", "hint", "log_dur")
    }
}
