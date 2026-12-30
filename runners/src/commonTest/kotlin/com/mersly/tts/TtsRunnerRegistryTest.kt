package com.mersly.tts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TtsRunnerRegistryTest {
    @Test
    fun `registers all nine tts engine families and aliases`() {
        val registry = TtsRunnerRegistry()
        assertEquals(
            setOf("piper", "kokoro", "piper-en", "kokoro-en", "vieneu", "vieneu-turbo", "zerotts", "supertonic", "vifasttts"),
            registry.supportedFamilies
        )
        listOf(
            "piper", "piper-vi", "kokoro", "kokoro-vi", "piper-en", "kokoro-en",
            "vieneu", "vieneu-nano", "vieneu-turbo", "zerotts",
            "supertonic", "korva-vi", "supertonic-3", "vifasttts", "vifasttts-vi"
        ).forEach { id ->
            assertTrue(registry.supports(id), "expected registry to support '$id'")
        }
        assertFalse(registry.supports("unknown-engine"))
    }
}
