package com.mersly.tts

import okio.FileSystem
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.precomposedStringWithCanonicalMapping

internal actual fun systemFileSystem(): FileSystem = FileSystem.SYSTEM

@Suppress("CAST_NEVER_SUCCEEDS")
private object IosTextNormalizer : TextNormalizer {
    override fun nfc(text: String): String = (text as NSString).precomposedStringWithCanonicalMapping

    override fun nfkd(text: String): String = (text as NSString).decomposedStringWithCompatibilityMapping
}

actual fun defaultTextNormalizer(): TextNormalizer = IosTextNormalizer
