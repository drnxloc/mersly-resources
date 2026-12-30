package com.mersly.tts

import okio.FileSystem
import java.text.Normalizer

internal actual fun systemFileSystem(): FileSystem = FileSystem.SYSTEM

private object JvmTextNormalizer : TextNormalizer {
    override fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    override fun nfkd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)
}

actual fun defaultTextNormalizer(): TextNormalizer = JvmTextNormalizer
