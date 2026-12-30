package com.mersly.tts.vieneu

import com.mersly.tts.splitSpeechSentences
import com.mersly.tts.DirectoryPackFileReader
import com.mersly.tts.ModelRuntime
import com.mersly.tts.ModelSession
import com.mersly.tts.NpzReader
import com.mersly.tts.Tensor
import com.mersly.tts.VoiceModel
import com.mersly.tts.PackFileReader
import com.mersly.tts.zerotts.ZeroTtsModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * VieNeu-TTS v3 Turbo preset-only ONNX INT8 runner (48 kHz Hi-Fi, 25 preset voices, zero voice-cloning graphs).
 * Mirrors `pnnbao97/VieNeu-TTS` `OnnxV3LiteEngine` (`vieneu_prefill`, `vieneu_decode_step`, `vieneu_acoustic_cached`,
 * `vieneu_v3_heads.npz`, and MOSS `codec/moss_audio_tokenizer_decode_full.onnx`).
 */
class VieneuTurboModel private constructor(
    private val g2p: G2pEngine,
    private val tokenizer: ByteLevelBpeTokenizer,
    private val graphs: Graphs,
    private val heads: Heads,
    private val config: Config,
    private val presets: Map<String, Preset>,
    private val random: Random
) : VoiceModel {

    private class Graphs(
        val prefill: ModelSession,
        val decodeStep: ModelSession,
        val acoustic: ModelSession,
        val codec: ModelSession
    ) {
        fun close() = listOf(prefill, decodeStep, acoustic, codec).forEach { it.close() }
    }

    private class Heads(
        val textEmb: FloatArray,
        val audioEmb: FloatArray,
        val textVocab: Int,
        val audioVocab: Int,
        val xvecW: FloatArray?,
        val xvecB: FloatArray?,
        val xvecLnW: FloatArray?,
        val xvecLnB: FloatArray?,
        val xvecLnEps: Float
    )

    private class Config(
        val nVq: Int,
        val hidden: Int,
        val layers: Int,
        val localLayers: Int,
        val localHeads: Int,
        val audioPad: Int,
        val tps: Int,
        val tpe: Int,
        val sgs: Int,
        val eosSpeech: Int,
        val refSlot: Int,
        val defaultStyleId: Int,
        val speakerDim: Int
    ) {
        val localHeadDim: Int get() = hidden / localHeads
    }

    private class Preset(
        val speakerEmb: FloatArray,
        val refCodes: Array<IntArray>
    )

    override val sampleRate: Int = SAMPLE_RATE
    override val speakers: List<String> = presets.keys.toList()

    override fun close() {
        graphs.close()
        g2p.close()
    }

    override suspend fun synthesize(text: String, speaker: String): FloatArray {
        val preset = presets[speaker] ?: presets.values.firstOrNull() ?: return FloatArray(0)
        val chunks = splitSentences(text)
        if (chunks.isEmpty()) return FloatArray(0)
        val anchor = speakerAnchor(preset.speakerEmb)
        val parts = mutableListOf<FloatArray>()
        for (chunk in chunks) {
            val part = synthesizeChunk(chunk, preset, anchor)
            if (part.isNotEmpty()) parts += part
        }
        if (parts.isEmpty()) return FloatArray(0)
        val gap = (GAP_SECONDS * SAMPLE_RATE).toInt()
        val out = FloatArray(parts.sumOf { it.size } + gap * (parts.size - 1))
        var at = 0
        parts.forEachIndexed { i, p ->
            if (i > 0) at += gap
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private suspend fun synthesizeChunk(text: String, preset: Preset, anchor: FloatArray?): FloatArray {
        val phonemes = g2p.phonemize(text, true)?.trim().orEmpty()
        if (phonemes.isEmpty()) return FloatArray(0)
        val phoneIds = tokenizer.encode(phonemes)
        if (phoneIds.isEmpty()) return FloatArray(0)

        val textIds = IntArray(phoneIds.size + 3)
        textIds[0] = config.defaultStyleId
        textIds[1] = config.tps
        for (i in phoneIds.indices) textIds[i + 2] = phoneIds[i]
        textIds[textIds.lastIndex] = config.tpe

        val refFrames = preset.refCodes.size
        val promptLen = textIds.size + refFrames
        val rows = Array(promptLen) { IntArray(config.nVq + 1) { config.audioPad } }
        for (i in textIds.indices) rows[i][0] = textIds[i]
        for (r in 0 until refFrames) {
            rows[textIds.size + r][0] = config.refSlot
            val src = preset.refCodes[r]
            for (ch in 0 until minOf(config.nVq, src.size)) rows[textIds.size + r][ch + 1] = src[ch]
        }

        val promptEmbeds = embedRows(rows, anchor)
        val preOutNames = buildList {
            add("hidden")
            repeat(config.layers) { add("present_k_$it") }
            repeat(config.layers) { add("present_v_$it") }
        }
        val pre = graphs.prefill.run(
            mapOf("inputs_embeds" to Tensor(longArrayOf(1L, promptLen.toLong(), config.hidden.toLong()), floats = promptEmbeds)),
            preOutNames
        )
        var pastK = Array(config.layers) { i -> pre.getValue("present_k_$i") }
        var pastV = Array(config.layers) { i -> pre.getValue("present_v_$i") }
        val preHidden = pre.getValue("hidden").floats!!
        var h = preHidden.copyOfRange((promptLen - 1) * config.hidden, promptLen * config.hidden)

        val maxFrames = minOf(MAX_NEW_FRAMES, maxOf(MIN_FRAMES, phoneIds.size * 4))
        val frames = mutableListOf<IntArray>()
        val history = Array(config.nVq) { ArrayDeque<Int>(REP_WINDOW) }
        val decOutNames = preOutNames
        for (t in 0 until maxFrames) {
            val (codes, eos) = acousticFrame(h, history)
            frames += codes
            if (eos) break
            val slotRow = IntArray(config.nVq + 1) { config.audioPad }
            slotRow[0] = config.sgs
            for (ch in 0 until config.nVq) slotRow[ch + 1] = codes[ch]
            val se = embedRows(arrayOf(slotRow), anchor)
            val feed = LinkedHashMap<String, Tensor>(2 + config.layers * 2)
            feed["inputs_embeds"] = Tensor(longArrayOf(1L, 1L, config.hidden.toLong()), floats = se)
            feed["position_ids"] = Tensor(longArrayOf(1L, 1L), longs = longArrayOf((promptLen + t).toLong()))
            for (i in 0 until config.layers) {
                feed["past_k_$i"] = pastK[i]
                feed["past_v_$i"] = pastV[i]
            }
            val dec = graphs.decodeStep.run(feed, decOutNames)
            h = dec.getValue("hidden").floats!!.copyOfRange(0, config.hidden)
            pastK = Array(config.layers) { i -> dec.getValue("present_k_$i") }
            pastV = Array(config.layers) { i -> dec.getValue("present_v_$i") }
        }
        if (frames.isEmpty()) return FloatArray(0)
        return decodeFrames(frames)
    }

    private suspend fun acousticFrame(cond: FloatArray, history: Array<ArrayDeque<Int>>): Pair<IntArray, Boolean> {
        val hDim = config.hidden
        val tok = FloatArray(2 * hDim)
        cond.copyInto(tok, 0, 0, hDim)
        heads.textEmb.copyInto(tok, hDim, config.sgs * hDim, (config.sgs + 1) * hDim)

        val emptyPast = Tensor(longArrayOf(1L, config.localHeads.toLong(), 0L, config.localHeadDim.toLong()), floats = FloatArray(0))
        val outNames = buildList {
            add("hidden")
            repeat(config.localLayers) { add("present_k_$it") }
            repeat(config.localLayers) { add("present_v_$it") }
        }
        val initFeed = LinkedHashMap<String, Tensor>(2 + config.localLayers * 2)
        initFeed["token_emb"] = Tensor(longArrayOf(1L, 2L, hDim.toLong()), floats = tok)
        initFeed["position_ids"] = Tensor(longArrayOf(1L, 2L), longs = longArrayOf(0L, 1L))
        repeat(config.localLayers) { i ->
            initFeed["past_k_$i"] = emptyPast
            initFeed["past_v_$i"] = emptyPast
        }
        var out = graphs.acoustic.run(initFeed, outNames)
        var hidden = out.getValue("hidden").floats!!
        val slot0 = hidden.copyOfRange(0, hDim)
        var pk = Array(config.localLayers) { i -> out.getValue("present_k_$i") }
        var pv = Array(config.localLayers) { i -> out.getValue("present_v_$i") }

        val codes = IntArray(config.nVq)
        codes[0] = sampleCode(0, hidden, hDim, history[0])
        for (ch in 1 until config.nVq) {
            val prevOffset = ((ch - 1) * heads.audioVocab + codes[ch - 1]) * hDim
            val emb = heads.audioEmb.copyOfRange(prevOffset, prevOffset + hDim)
            val feed = LinkedHashMap<String, Tensor>(2 + config.localLayers * 2)
            feed["token_emb"] = Tensor(longArrayOf(1L, 1L, hDim.toLong()), floats = emb)
            feed["position_ids"] = Tensor(longArrayOf(1L, 1L), longs = longArrayOf((ch + 1).toLong()))
            repeat(config.localLayers) { i ->
                feed["past_k_$i"] = pk[i]
                feed["past_v_$i"] = pv[i]
            }
            out = graphs.acoustic.run(feed, outNames)
            hidden = out.getValue("hidden").floats!!
            pk = Array(config.localLayers) { i -> out.getValue("present_k_$i") }
            pv = Array(config.localLayers) { i -> out.getValue("present_v_$i") }
            codes[ch] = sampleCode(ch, hidden, 0, history[ch])
        }
        val eos = argmaxText(slot0) == config.eosSpeech
        return codes to eos
    }

    private fun sampleCode(ch: Int, hidden: FloatArray, offset: Int, recent: ArrayDeque<Int>): Int {
        val hDim = config.hidden
        val vocab = heads.audioVocab
        val base = ch * vocab * hDim
        val logits = FloatArray(vocab)
        for (v in 0 until vocab) {
            val row = base + v * hDim
            var acc = 0f
            for (j in 0 until hDim) acc += hidden[offset + j] * heads.audioEmb[row + j]
            logits[v] = acc
        }
        // Repetition penalty (1.2) matching OnnxV3LiteEngine._sample
        for (prev in recent) {
            if (prev in 0 until vocab) {
                val cur = logits[prev]
                logits[prev] = if (cur < 0f) cur * REP_PENALTY else cur / REP_PENALTY
            }
        }
        for (v in 0 until vocab) logits[v] = logits[v] / TEMPERATURE

        // Top-k (k = 25) + top-p (0.95) sampling
        val topIdx = IntArray(TOP_K) { -1 }
        val topVal = FloatArray(TOP_K) { Float.NEGATIVE_INFINITY }
        for (v in 0 until vocab) {
            val score = logits[v]
            if (score <= topVal[TOP_K - 1]) continue
            var pos = TOP_K - 1
            while (pos > 0 && score > topVal[pos - 1]) {
                topVal[pos] = topVal[pos - 1]
                topIdx[pos] = topIdx[pos - 1]
                pos--
            }
            topVal[pos] = score
            topIdx[pos] = v
        }
        val maxV = topVal[0]
        var sum = 0.0
        val probs = DoubleArray(TOP_K)
        for (i in 0 until TOP_K) {
            if (topIdx[i] < 0) continue
            val e = exp((topVal[i] - maxV).toDouble())
            probs[i] = e
            sum += e
        }
        var keptSum = 0.0
        var cumulative = 0.0
        for (i in 0 until TOP_K) {
            if (topIdx[i] < 0) continue
            val p = probs[i] / sum
            if (i > 0 && cumulative >= TOP_P) {
                probs[i] = 0.0
            } else {
                probs[i] = p
                keptSum += p
            }
            cumulative += p
        }
        var draw = random.nextDouble() * keptSum
        var chosen = topIdx[0].coerceAtLeast(0)
        for (i in 0 until TOP_K) {
            if (probs[i] <= 0.0 || topIdx[i] < 0) continue
            draw -= probs[i]
            if (draw <= 0.0) {
                chosen = topIdx[i]
                break
            }
        }
        if (recent.size >= REP_WINDOW) recent.removeFirst()
        recent.addLast(chosen)
        return chosen
    }

    private fun argmaxText(vec: FloatArray): Int {
        val hDim = config.hidden
        var bestId = 0
        var bestVal = Float.NEGATIVE_INFINITY
        for (v in 0 until heads.textVocab) {
            val row = v * hDim
            var acc = 0f
            for (j in 0 until hDim) acc += vec[j] * heads.textEmb[row + j]
            if (acc > bestVal) {
                bestVal = acc
                bestId = v
            }
        }
        return bestId
    }

    /** MOSS codec expects `(1, T, nVq)` int32 codes and outputs stereo `(1, 2, L)` float32 audio + int32 lengths. */
    private suspend fun decodeFrames(frames: List<IntArray>): FloatArray {
        val tLen = frames.size
        val k = config.nVq
        val codes = IntArray(tLen * k)
        frames.forEachIndexed { t, frame -> frame.copyInto(codes, t * k) }
        val out = graphs.codec.run(
            mapOf(
                "audio_codes" to Tensor(longArrayOf(1L, tLen.toLong(), k.toLong()), ints = codes),
                "audio_code_lengths" to Tensor(longArrayOf(1L), ints = intArrayOf(tLen))
            ),
            listOf("audio", "audio_lengths")
        )
        val raw = out.getValue("audio").floats ?: return FloatArray(0)
        val len = out["audio_lengths"]?.ints?.firstOrNull()?.coerceAtLeast(0) ?: (raw.size / 2)
        val perChannel = raw.size / 2
        if (perChannel > 0 && len <= perChannel) {
            return FloatArray(len) { i ->
                val v = (raw[i] + raw[perChannel + i]) / 2f
                if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
            }
        }
        val clamped = len.coerceAtMost(raw.size)
        return FloatArray(clamped) { i ->
            val v = raw[i]
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
    }

    private fun speakerAnchor(spk: FloatArray): FloatArray? {
        val w = heads.xvecW ?: return null
        val b = heads.xvecB ?: return null
        val lnW = heads.xvecLnW ?: return null
        val lnB = heads.xvecLnB ?: return null
        val hDim = config.hidden
        val sDim = config.speakerDim
        if (spk.size < sDim) return null
        val out = FloatArray(hDim)
        var mean = 0.0
        for (r in 0 until hDim) {
            var acc = b[r]
            val row = r * sDim
            for (c in 0 until sDim) acc += spk[c] * w[row + c]
            out[r] = acc
            mean += acc
        }
        mean /= hDim
        var variance = 0.0
        for (r in 0 until hDim) {
            val d = out[r] - mean
            variance += d * d
        }
        val invStd = (1.0 / sqrt(variance / hDim + heads.xvecLnEps)).toFloat()
        val meanF = mean.toFloat()
        for (r in 0 until hDim) {
            out[r] = (out[r] - meanF) * invStd * lnW[r] + lnB[r]
        }
        return out
    }

    private fun embedRows(rows: Array<IntArray>, anchor: FloatArray?): FloatArray {
        val hDim = config.hidden
        val out = FloatArray(rows.size * hDim)
        for (t in rows.indices) {
            val dst = t * hDim
            val textId = rows[t][0].coerceIn(0, heads.textVocab - 1)
            heads.textEmb.copyInto(out, dst, textId * hDim, (textId + 1) * hDim)
            for (ch in 0 until config.nVq) {
                val aid = rows[t][ch + 1]
                if (aid != config.audioPad && aid in 0 until heads.audioVocab) {
                    val src = (ch * heads.audioVocab + aid) * hDim
                    for (j in 0 until hDim) out[dst + j] += heads.audioEmb[src + j]
                }
            }
            if (anchor != null) {
                for (j in 0 until hDim) out[dst + j] += anchor[j]
            }
        }
        return out
    }

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val DICTIONARY = "sea_g2p_vi_en.bin"
        private const val VOICES_FILE = "voices_v3_turbo.json"
        private const val HEADS_FILE = "vieneu_v3_heads.npz"
        private const val TEMPERATURE = 0.8f
        private const val TOP_K = 25
        private const val TOP_P = 0.95
        private const val REP_PENALTY = 1.2f
        private const val REP_WINDOW = 16
        private const val MIN_FRAMES = 24
        private const val MAX_NEW_FRAMES = 300
        private const val GAP_SECONDS = 0.12

        private fun splitSentences(text: String): List<String> = splitSpeechSentences(text)

        /** Lists preset voice names from `voices_v3_turbo.json` without opening g2p or any ONNX session. */
        fun readSpeakerNames(
            directory: String,
            reader: PackFileReader = DirectoryPackFileReader(directory)
        ): List<String>? = try {
            val root = Json.parseToJsonElement(reader.read(VOICES_FILE).decodeToString()).jsonObject
            root["presets"]?.jsonObject?.keys?.toList()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        suspend fun open(
            directory: String,
            runtime: ModelRuntime,
            g2pLoader: G2pLoader,
            nfc: (String) -> String,
            reader: PackFileReader = DirectoryPackFileReader(directory),
            random: Random = Random.Default
        ): VieneuTurboModel? {
            val g2p = g2pLoader.open("$directory/$DICTIONARY") ?: return null
            val sessions = mutableListOf<ModelSession>()
            return try {
                val cfgRoot = Json.parseToJsonElement(reader.read("config.json").decodeToString()).jsonObject
                val config = Config(
                    nVq = cfgRoot.getValue("n_vq").jsonPrimitive.int,
                    hidden = cfgRoot.getValue("hidden_size").jsonPrimitive.int,
                    layers = cfgRoot.getValue("num_hidden_layers").jsonPrimitive.int,
                    localLayers = cfgRoot["local_num_hidden_layers"]?.jsonPrimitive?.int ?: 1,
                    localHeads = cfgRoot["local_num_attention_heads"]?.jsonPrimitive?.int ?: 8,
                    audioPad = cfgRoot.getValue("audio_pad_token_id").jsonPrimitive.int,
                    tps = cfgRoot.getValue("text_prompt_start_token_id").jsonPrimitive.int,
                    tpe = cfgRoot.getValue("text_prompt_end_token_id").jsonPrimitive.int,
                    sgs = cfgRoot.getValue("speech_generation_start_token_id").jsonPrimitive.int,
                    eosSpeech = cfgRoot.getValue("speech_generation_end_token_id").jsonPrimitive.int,
                    refSlot = cfgRoot.getValue("audio_ref_slot_token_id").jsonPrimitive.int,
                    defaultStyleId = cfgRoot["default_style_token_id"]?.jsonPrimitive?.int ?: 16,
                    speakerDim = cfgRoot["speaker_embedding_dim"]?.jsonPrimitive?.int ?: 192
                )
                val unkId = cfgRoot["unk_token_id"]?.jsonPrimitive?.int ?: 43
                val tokenizer = ByteLevelBpeTokenizer.parse(reader.read("tokenizer.json").decodeToString(), unkId)
                val presets = parsePresets(reader.read(VOICES_FILE).decodeToString())
                if (presets.isEmpty()) return null
                val npz = reader.read(HEADS_FILE)
                val textEmb = parseRawNpy(NpzReader.entry(npz, "text_emb"))
                val audioEmb = parseRawNpy(NpzReader.entry(npz, "audio_emb"))
                val textVocab = textEmb.size / config.hidden
                val audioVocab = audioEmb.size / (config.nVq * config.hidden)
                val xvecW = runCatching { parseRawNpy(NpzReader.entry(npz, "xvec_w")) }.getOrNull()
                val xvecB = runCatching { parseRawNpy(NpzReader.entry(npz, "xvec_b")) }.getOrNull()
                val xvecLnW = runCatching { parseRawNpy(NpzReader.entry(npz, "xvec_ln_w")) }.getOrNull()
                val xvecLnB = runCatching { parseRawNpy(NpzReader.entry(npz, "xvec_ln_b")) }.getOrNull()
                val xvecLnEps = runCatching { parseRawNpy(NpzReader.entry(npz, "xvec_ln_eps")).firstOrNull() }.getOrNull() ?: 1e-5f
                val heads = Heads(textEmb, audioEmb, textVocab, audioVocab, xvecW, xvecB, xvecLnW, xvecLnB, xvecLnEps)

                suspend fun openSess(rel: String) = runtime.open("$directory/$rel").also { sessions += it }
                val graphs = Graphs(
                    prefill = openSess("vieneu_prefill.onnx"),
                    decodeStep = openSess("vieneu_decode_step.onnx"),
                    acoustic = openSess("vieneu_acoustic_cached.onnx"),
                    codec = openSess("codec/moss_audio_tokenizer_decode_full.onnx")
                )
                VieneuTurboModel(g2p, tokenizer, graphs, heads, config, presets, random)
            } catch (cancelled: CancellationException) {
                sessions.forEach { it.close() }
                g2p.close()
                throw cancelled
            } catch (_: Exception) {
                sessions.forEach { it.close() }
                g2p.close()
                null
            }
        }

        private fun parsePresets(json: String): Map<String, Preset> {
            val root = Json.parseToJsonElement(json).jsonObject
            val map = LinkedHashMap<String, Preset>()
            root["presets"]?.jsonObject?.forEach { (name, el) ->
                val obj = el.jsonObject
                val spk = obj["speaker_emb"]?.jsonArray?.map { it.jsonPrimitive.float }?.toFloatArray() ?: return@forEach
                val codes = obj["codes"]?.jsonArray?.map { row ->
                    row.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
                }?.toTypedArray() ?: emptyArray()
                map[name] = Preset(spk, codes)
            }
            return map
        }

        private fun parseRawNpy(bytes: ByteArray): FloatArray {
            val major = bytes[6].toInt() and 0xFF
            val headerStart = if (major == 1) 10 else 12
            var headerLen = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
            if (major != 1) {
                headerLen = headerLen or ((bytes[10].toInt() and 0xFF) shl 16) or ((bytes[11].toInt() and 0xFF) shl 24)
            }
            val dataOffset = headerStart + headerLen
            val count = (bytes.size - dataOffset) / 4
            return ZeroTtsModel.parseNpy(bytes, count)
        }
    }
}
