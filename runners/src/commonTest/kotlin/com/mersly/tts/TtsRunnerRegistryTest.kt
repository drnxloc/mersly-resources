package com.mersly.tts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TtsRunnerRegistryTest {
    @Test
    fun `registers all ten tts engine families and aliases without vifasttts`() {
        val registry = TtsRunnerRegistry()
        assertEquals(
            setOf(
                "piper", "kokoro", "piper-en", "kokoro-en", "chotu-en",
                "viettiny", "vieneu", "vieneu-turbo", "zerotts", "supertonic"
            ),
            registry.supportedFamilies
        )
        listOf(
            "piper", "piper-vi", "kokoro", "kokoro-vi", "piper-en", "kokoro-en",
            "chotu-en", "chotu", "viettiny",
            "vieneu", "vieneu-nano", "vieneu-turbo", "zerotts",
            "supertonic", "korva-vi"
        ).forEach { id ->
            assertTrue(registry.supports(id), "expected registry to support '$id'")
        }
        assertFalse(registry.supports("vifasttts"))
        assertFalse(registry.supports("vifasttts-vi"))
        assertFalse(registry.supports("supertonic-3"))
        assertFalse(registry.supports("unknown-engine"))
    }
}
