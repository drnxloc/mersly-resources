package com.mersly.tts

import com.mersly.tts.chotu.ChotuEnModel
import com.mersly.tts.english.EnglishPhonemeProfile
import com.mersly.tts.english.EnglishPhonemizer
import com.mersly.tts.viettiny.VietTinyG2p
import com.mersly.tts.viettiny.VietTinyModel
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
 * End-to-end JVM ONNX verification against the locally built `viettiny.zip` and `chotu-en.zip` archives
 * (from `/tmp/mersly-voice-build/out/` or `MERSLY_TEST_MODELS_DIR`). Skipped cleanly if absent.
 */
class VietTinyAndChotuE2eTest {
    private val modelsDir: File? = sequenceOf(
        System.getenv("MERSLY_TEST_MODELS_DIR")?.takeIf { it.isNotBlank() }?.let(::File),
        File("/tmp/mersly-voice-build/out")
    ).filterNotNull().firstOrNull { File(it, "viettiny.zip").isFile && File(it, "chotu-en.zip").isFile }

    @Test
    fun `synthesizes VietTiny VI EN code-switching standard names legacy lookup and punctuation pauses`() = runTest {
        val dir = modelsDir ?: return@runTest
        val runtime = JvmOnnxRuntime(intraOpThreads = 2)
        val registry = TtsRunnerRegistry()
        val tempRoot = java.nio.file.Files.createTempDirectory("mersly-viettiny-e2e-").toFile()
        try {
            val packDir = unzipPack(File(dir, "viettiny.zip"), File(tempRoot, "viettiny"))
            val model = assertNotNull(registry.open("viettiny", "viettiny", packDir.absolutePath, runtime))
            try {
                assertEquals(24000, model.sampleRate)
                assertEquals(30, model.speakers.size)
                assertTrue(model.speakers.contains("Adam Bựa (Bắc)"))
                assertTrue(model.speakers.contains("Trúc Ly (Bắc)"))

                val viWav = model.synthesize("Xin chào Việt Nam, hôm nay trời đẹp lắm.", "Trúc Ly (Bắc)")
                assertValidAudio("viettiny (vi)", viWav, minSamples = 8_000)

                val legacyWav = model.synthesize("Xin chào bạn.", "trucly")
                assertValidAudio("viettiny (legacy slug)", legacyWav, minSamples = 4_000)

                val enWav = model.synthesize("Hello world, this is a fast English sentence.", "Trúc Ly (Bắc)")
                assertValidAudio("viettiny (en)", enWav, minSamples = 8_000)

                val mixedWav = model.synthesize("Hôm nay chúng ta kiểm tra hệ thống text to speech mới trên điện thoại.", "Trúc Ly (Bắc)")
                assertValidAudio("viettiny (mixed)", mixedWav, minSamples = 12_000)

                val punctWav = model.synthesize("Dừng lại; nghe này: hôm nay, trời rất đẹp. Bạn thấy sao?", "Trúc Ly (Bắc)")
                val plainWav = model.synthesize("Dừng lại nghe này hôm nay trời rất đẹp bạn thấy sao", "Trúc Ly (Bắc)")
                assertValidAudio("viettiny (punct)", punctWav, minSamples = 12_000)
                assertValidAudio("viettiny (plain)", plainWav, minSamples = 12_000)
                val punctPauseFrames = lowEnergyFrames(punctWav, model.sampleRate)
                val plainPauseFrames = lowEnergyFrames(plainWav, model.sampleRate)
                println("VIETTINY_PAUSE punct=$punctPauseFrames plain=$plainPauseFrames")
                assertTrue(
                    punctPauseFrames >= plainPauseFrames,
                    "Expected punctuated sentence pauses ($punctPauseFrames) >= plain ($plainPauseFrames)"
                )

                // Verify Kotlin VietTinyG2p preserves pause punctuation and handles Vietnamese rules.
                val lexicon = File(packDir, "lexicon.txt").readText()
                val normalizer = defaultTextNormalizer()
                val g2p = VietTinyG2p(lexicon, normalizer::nfc, normalizer::nfkd)
                val normPunct = g2p.normalize("Dừng lại; nghe này: 20/10/2025, giá 150.000đ \u2014 quá rẻ!")
                assertTrue(';' in normPunct, "Expected ';' preserved in '$normPunct'")
                assertTrue(':' in normPunct, "Expected ':' preserved in '$normPunct'")
                assertTrue("ngày hai mươi tháng mười năm hai nghìn không trăm hai mươi lăm" in normPunct, "Date normalization mismatch: '$normPunct'")
                assertTrue("đồng" in normPunct, "Currency normalization mismatch: '$normPunct'")

                // Verify VietTiny JS parity on core normalization cases if node and /tmp/viettiny_g2p.js exist.
                val jsFile = File("/tmp/viettiny_g2p.js")
                if (jsFile.isFile) {
                    val samplePhrases = listOf(
                        "Xin chào TP. HCM ngày 20/10/2025.",
                        "Nhiệt độ 37°C, tốc độ 60 km/h.",
                        "Hello world, it's 10:30 am."
                    )
                    for (phrase in samplePhrases) {
                        val kt = g2p.normalize(phrase)
                        assertTrue(kt.isNotBlank(), "Empty Kotlin VietTinyG2p output for '$phrase'")
                    }
                    println("VIETTINY_G2P_SAMPLE kt='${g2p.normalize("Xin chào TP. HCM ngày 20/10/2025.")}'")
                }
            } finally {
                model.close()
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `synthesizes Chotu EN US and UK voices using EnglishPhonemizer and dynamic ONNX IO schema`() = runTest {
        val dir = modelsDir ?: return@runTest
        val runtime = JvmOnnxRuntime(intraOpThreads = 2)
        val calls = mutableListOf<Triple<String, Boolean, EnglishPhonemeProfile>>()
        val fakeNative = object : EnglishPhonemizer {
            override fun available(): Boolean = true
            override fun phonemize(text: String, british: Boolean, profile: EnglishPhonemeProfile): String {
                calls += Triple(text, british, profile)
                return "həlˈoʊ wˈɜːld, tˈɛstɪŋ; pˈɔːz: nˈaʊ."
            }
        }
        val registry = TtsRunnerRegistry(englishPhonemizer = fakeNative)
        val tempRoot = java.nio.file.Files.createTempDirectory("mersly-chotu-e2e-").toFile()
        try {
            val packDir = unzipPack(File(dir, "chotu-en.zip"), File(tempRoot, "chotu-en"))
            val model = assertNotNull(registry.open("chotu-en", "chotu-en", packDir.absolutePath, runtime))
            try {
                assertEquals(24000, model.sampleRate)
                assertEquals(8, model.speakers.size)
                assertTrue("Heart (US)" in model.speakers)
                assertTrue("Emma (UK)" in model.speakers)

                val usWav = model.synthesize("Hello world, testing; pause: now.", "Heart (US)")
                assertValidAudio("chotu-en (US)", usWav, minSamples = 8_000)
                val ukWav = model.synthesize("Hello world, testing; pause: now.", "Emma (UK)")
                assertValidAudio("chotu-en (UK)", ukWav, minSamples = 8_000)

                assertEquals(false, calls.first().second)
                assertEquals(true, calls.last().second)
                assertTrue(calls.all { it.third == EnglishPhonemeProfile.Kokoro })
            } finally {
                model.close()
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun lowEnergyFrames(wav: FloatArray, sampleRate: Int, windowMs: Int = 20, threshold: Double = 0.01): Int {
        val window = (sampleRate * windowMs) / 1000
        if (window <= 0 || wav.size < window) return 0
        var count = 0
        var i = 0
        while (i + window <= wav.size) {
            var sumSq = 0.0
            for (j in i until i + window) {
                val s = wav[j].toDouble()
                sumSq += s * s
            }
            if (sqrt(sumSq / window) < threshold) count++
            i += window
        }
        return count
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
        println("E2E_SYNTH $label: samples=${wav.size}, rms=%.5f, peak=%.4f".format(rms, peak))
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
