package com.mersly.tts

import com.mersly.tts.chotu.ChotuEnModel
import com.mersly.tts.english.EnglishPhonemizer
import com.mersly.tts.english.NoEnglishPhonemizer
import com.mersly.tts.kokoro.KokoroEnModel
import com.mersly.tts.kokoro.KokoroModel
import com.mersly.tts.piper.PiperEnModel
import com.mersly.tts.piper.PiperModel
import com.mersly.tts.supertonic.SupertonicModel
import com.mersly.tts.vieneu.G2pLoader
import com.mersly.tts.vieneu.NoG2pLoader
import com.mersly.tts.vieneu.VieneuModel
import com.mersly.tts.vieneu.VieneuTurboModel
import com.mersly.tts.viettiny.VietTinyModel
import com.mersly.tts.zerotts.ZeroTtsModel

/**
 * Unified registry of all offline ONNX TTS runner families provided by `mersly-tts-runners`.
 *
 * Host apps delegate `open(...)` and `readSpeakerNames(...)` here by `family` (with fallback to `packId`)
 * so new model families shipped in this library work with minimal or zero host-app wiring.
 */
class TtsRunnerRegistry(
    private val normalizer: TextNormalizer = defaultTextNormalizer(),
    private val g2p: G2pLoader = NoG2pLoader,
    private val englishPhonemizer: EnglishPhonemizer = NoEnglishPhonemizer
) {
    private val nfc: (String) -> String = normalizer::nfc
    private val nfkd: (String) -> String = normalizer::nfkd

    private val openPiperVi: Opener = { directory, optionals, runtime, reader ->
        PiperModel.open(directory, runtime, nfc, reader, optionals)
    }
    private val openKokoroVi: Opener = { directory, optionals, runtime, reader ->
        KokoroModel.open(directory, runtime, nfc, reader, optionals)
    }
    private val openPiperEn: Opener = { directory, optionals, runtime, reader ->
        PiperEnModel.open(directory, runtime, reader, optionals, englishPhonemizer)
    }
    private val openKokoroEn: Opener = { directory, _, runtime, reader ->
        KokoroEnModel.open(directory, runtime, reader, englishPhonemizer)
    }
    private val openChotuEn: Opener = { directory, _, runtime, reader ->
        ChotuEnModel.open(directory, runtime, reader, englishPhonemizer)
    }
    private val openVietTiny: Opener = { directory, _, runtime, reader ->
        VietTinyModel.open(directory, runtime, nfc, nfkd, reader)
    }
    private val openVieneuNano: Opener = { directory, _, runtime, reader ->
        VieneuModel.open(directory, runtime, g2p, reader)
    }
    private val openVieneuTurbo: Opener = { directory, _, runtime, reader ->
        VieneuTurboModel.open(directory, runtime, g2p, nfc, reader)
    }
    private val openZeroTts: Opener = { directory, _, runtime, reader ->
        ZeroTtsModel.open(runtime, directory, nfc, reader)
    }
    private val openSupertonic: Opener = { directory, _, runtime, reader ->
        SupertonicModel.open(directory, runtime, nfkd, reader)
    }

    private val readPiperViSpeakers: SpeakerReader = { directory, optionals, reader ->
        PiperModel.readSpeakerNames(directory, reader, optionals)
    }
    private val readKokoroViSpeakers: SpeakerReader = { directory, optionals, reader ->
        KokoroModel.readSpeakerNames(directory, reader, optionals)
    }
    private val readPiperEnSpeakers: SpeakerReader = { directory, optionals, _ ->
        PiperEnModel.readSpeakerNames(directory, optionals)
    }
    private val readKokoroEnSpeakers: SpeakerReader = { directory, _, _ ->
        KokoroEnModel.readSpeakerNames(directory)
    }
    private val readChotuEnSpeakers: SpeakerReader = { directory, _, reader ->
        ChotuEnModel.readSpeakerNames(directory, reader)
    }
    private val readVietTinySpeakers: SpeakerReader = { directory, _, reader ->
        VietTinyModel.readSpeakerNames(directory, reader)
    }
    private val readVieneuNanoSpeakers: SpeakerReader = { directory, _, reader ->
        VieneuModel.readSpeakerNames(directory, reader)
    }
    private val readVieneuTurboSpeakers: SpeakerReader = { directory, _, reader ->
        VieneuTurboModel.readSpeakerNames(directory, reader)
    }
    private val readZeroTtsSpeakers: SpeakerReader = { _, _, reader ->
        ZeroTtsModel.readSpeakerNames(reader)
    }
    private val readSupertonicSpeakers: SpeakerReader = { directory, _, reader ->
        SupertonicModel.readSpeakerNames(directory, reader)
    }

    private val openers: Map<String, Opener> = mapOf(
        "piper" to openPiperVi,
        "piper-vi" to openPiperVi,
        "kokoro" to openKokoroVi,
        "kokoro-vi" to openKokoroVi,
        "piper-en" to openPiperEn,
        "kokoro-en" to openKokoroEn,
        "chotu-en" to openChotuEn,
        "chotu" to openChotuEn,
        "viettiny" to openVietTiny,
        "vieneu" to openVieneuNano,
        "vieneu-nano" to openVieneuNano,
        "vieneu-turbo" to openVieneuTurbo,
        "zerotts" to openZeroTts,
        "supertonic" to openSupertonic,
        "korva-vi" to openSupertonic
    )

    private val speakerReaders: Map<String, SpeakerReader> = mapOf(
        "piper" to readPiperViSpeakers,
        "piper-vi" to readPiperViSpeakers,
        "kokoro" to readKokoroViSpeakers,
        "kokoro-vi" to readKokoroViSpeakers,
        "piper-en" to readPiperEnSpeakers,
        "kokoro-en" to readKokoroEnSpeakers,
        "chotu-en" to readChotuEnSpeakers,
        "chotu" to readChotuEnSpeakers,
        "viettiny" to readVietTinySpeakers,
        "vieneu" to readVieneuNanoSpeakers,
        "vieneu-nano" to readVieneuNanoSpeakers,
        "vieneu-turbo" to readVieneuTurboSpeakers,
        "zerotts" to readZeroTtsSpeakers,
        "supertonic" to readSupertonicSpeakers,
        "korva-vi" to readSupertonicSpeakers
    )

    /** Canonical engine family names supported by this library. */
    val supportedFamilies: Set<String> = setOf(
        "piper",
        "kokoro",
        "piper-en",
        "kokoro-en",
        "chotu-en",
        "viettiny",
        "vieneu",
        "vieneu-turbo",
        "zerotts",
        "supertonic"
    )

    /** Returns true when either [family] or [packId] resolves to a registered runner. */
    fun supports(family: String, packId: String = family): Boolean =
        family in openers || packId in openers

    /** Opens a [VoiceModel] for the given [family] (or fallback [packId]). */
    suspend fun open(
        family: String,
        packId: String,
        directory: String,
        runtime: ModelRuntime,
        optionalVoices: List<OptionalVoiceInstall> = emptyList(),
        reader: PackFileReader = DirectoryPackFileReader(directory)
    ): VoiceModel? = (openers[family] ?: openers[packId])?.invoke(directory, optionalVoices, runtime, reader)

    /** Reads speaker names for the given [family] (or fallback [packId]) without loading ONNX sessions. */
    fun readSpeakerNames(
        family: String,
        packId: String,
        directory: String,
        optionalVoices: List<OptionalVoiceInstall> = emptyList(),
        reader: PackFileReader = DirectoryPackFileReader(directory)
    ): List<String>? = (speakerReaders[family] ?: speakerReaders[packId])?.invoke(directory, optionalVoices, reader)
}

private typealias Opener = suspend (String, List<OptionalVoiceInstall>, ModelRuntime, PackFileReader) -> VoiceModel?
private typealias SpeakerReader = (String, List<OptionalVoiceInstall>, PackFileReader) -> List<String>?
