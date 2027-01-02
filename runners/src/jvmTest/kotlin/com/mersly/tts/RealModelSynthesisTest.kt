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
 * End-to-end real ONNX synthesis check against downloaded `models-v8` zip archives.
 * Skipped automatically unless `MERSLY_TEST_MODELS_DIR` points to a folder containing `korva-vi.zip`.
 */
class RealModelSynthesisTest {
    @Test
    fun `synthesizes real finite non-silent audio for korva-vi`() = runTest {
        val modelsDir = System.getenv("MERSLY_TEST_MODELS_DIR")?.takeIf { it.isNotBlank() }?.let(::File) ?: return@runTest
        if (!modelsDir.isDirectory) return@runTest

        val runtime = JvmOnnxRuntime(intraOpThreads = 2)
        val registry = TtsRunnerRegistry()
        val tempRoot = java.nio.file.Files.createTempDirectory("mersly-tts-real-").toFile()
        try {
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
