package com.mersly.tts

import kotlinx.coroutines.test.runTest
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end real ONNX synthesis check against downloaded `models-v7` zip archives.
 * Skipped automatically unless `MERSLY_TEST_MODELS_DIR` points to a folder containing
 * `korva-vi.zip`, `supertonic-3.zip`, and `vifasttts-vi.zip`.
 */
class RealModelSynthesisTest {
    @Test
    fun `synthesizes real finite non-silent audio for korva-vi, supertonic-3, and vifasttts-vi`() = runTest {
        val modelsDir = System.getenv("MERSLY_TEST_MODELS_DIR")?.takeIf { it.isNotBlank() }?.let(::File) ?: return@runTest
        if (!modelsDir.isDirectory) return@runTest

        val runtime = JvmOnnxRuntime(intraOpThreads = 2)
        val registry = TtsRunnerRegistry()
        val tempRoot = java.nio.file.Files.createTempDirectory("mersly-tts-real-").toFile()
        try {
            // 1. korva-vi (Supertonic architecture, Vietnamese + English code-switching)
            val korvaDir = unzipPack(File(modelsDir, "korva-vi.zip"), File(tempRoot, "korva-vi"))
            val korva = assertNotNull(registry.open("supertonic", "korva-vi", korvaDir.absolutePath, runtime))
            try {
                assertEquals(44100, korva.sampleRate)
                assertEquals(10, korva.speakers.size)
                val viWav = korva.synthesize("Xin chào Việt Nam, hôm nay trời đẹp lắm.", korva.speakers.first(), "vi")
                assertValidAudio("korva-vi (vi)", viWav, minSamples = 10_000)
                val enWav = korva.synthesize("Hello world, testing code switching.", korva.speakers.first(), "en")
                assertValidAudio("korva-vi (en)", enWav, minSamples = 10_000)
            } finally {
                korva.close()
            }

            // 2. supertonic-3 (Supertonic architecture, 31 languages)
            val st3Dir = unzipPack(File(modelsDir, "supertonic-3.zip"), File(tempRoot, "supertonic-3"))
            val st3 = assertNotNull(registry.open("supertonic", "supertonic-3", st3Dir.absolutePath, runtime))
            try {
                assertEquals(44100, st3.sampleRate)
                assertEquals(10, st3.speakers.size)
                val enWav = st3.synthesize("Hello from Supertonic three.", "F1", "en")
                assertValidAudio("supertonic-3 (en)", enWav, minSamples = 10_000)
            } finally {
                st3.close()
            }

            // 3. vifasttts-vi (ViFastTts Vietnamese syllable acoustic + Vocos iSTFT)
            val vfDir = unzipPack(File(modelsDir, "vifasttts-vi.zip"), File(tempRoot, "vifasttts-vi"))
            val vf = assertNotNull(registry.open("vifasttts", "vifasttts-vi", vfDir.absolutePath, runtime))
            try {
                assertEquals(24000, vf.sampleRate)
                val viWav = vf.synthesize("Xin chào mọi người, hôm nay là ngày đẹp trời.", vf.speakers.first(), "vi")
                assertValidAudio("vifasttts-vi (vi)", viWav, minSamples = 8_000)
            } finally {
                vf.close()
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun assertValidAudio(label: String, wav: FloatArray, minSamples: Int) {
        assertTrue(wav.size > minSamples, "$label too short: ${wav.size} samples")
        var sumSq = 0.0
        var peak = 0f
        for (s in wav) {
            assertTrue(s.isFinite(), "$label contains non-finite sample")
            val a = abs(s)
            if (a > peak) peak = a
            sumSq += s.toDouble() * s.toDouble()
        }
        val rms = sqrt(sumSq / wav.size)
        println("REAL_SYNTH $label: samples=${wav.size}, rms=%.5f, peak=%.4f".format(rms, peak))
        assertTrue(rms > 0.005, "$label audio is silent: rms=$rms")
        assertTrue(peak <= 1.0f, "$label peak exceeds 1.0: peak=$peak")
    }

    private fun unzipPack(zipFile: File, targetDir: File): File {
        require(zipFile.isFile) { "Missing test archive: ${zipFile.absolutePath}" }
        targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath + File.separator
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val outFile = File(targetDir, entry.name)
                require(outFile.canonicalPath.startsWith(canonicalTarget)) { "Zip slip: ${entry.name}" }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
        return targetDir
    }
}
