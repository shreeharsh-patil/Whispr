package app.whispr.speech

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** A word or two must not vanish, and a cough must not become one. Noises: 16 kHz WAV files in ../noise/wav beside the clips. */
class ShortTest {
    @Test fun shortPhrasesAreWritten() {
        val models = File(System.getProperty("whispr.models")!!)
        val clips = File(System.getProperty("whispr.clips")!!)
        assumeTrue(clips.isDirectory && File(models, "hi-mr-ur.tzf").isFile && runCatching { Native.kernelName() }.isSuccess)
        val loaded = HashMap<String, SpeechModel>()
        val report = File("build/host/shortest.tsv").printWriter(Charsets.UTF_8)
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad -> LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
            val packs = object : Packs {
                override fun model(path: String) = loaded.getOrPut(path) { SpeechModel(File(models, path), 4) }
                override fun hotWords(model: SpeechModel, lang: Int): HotWords? = null
                override val voiceDetector = vad
                override val languageDetector = lid
            }
            fun run(pcm: FloatArray, vararg order: String) = Dictation(packs, order.map { it to if (it == "en") "en-ru-uk.tzf" else "hi-mr-ur.tzf" }, live = false, beam = 4).use { d ->
                for (at in pcm.indices step 2560) { val n = minOf(2560, pcm.size - at); d.push(pcm.copyOfRange(at, at + n), n, false) }
                d.finish()
                Triple(d.parts.toList(), d.transcript.text, d.speechFrames)
            }
            val rnd = Random(7)
            val empty = IntArray(2)
            var of = 0
            for (f in clips.listFiles { f -> f.name.endsWith(".wav") }!!.sorted()) {
                val code = f.name.take(2)
                val all = readWav(f)
                fun quiet(at: Int) = (at - 3200..at + 3200 step 80).filter { it in 0..all.size - 640 }.minBy { a -> (a until a + 640).sumOf { kotlin.math.abs(all[it]).toDouble() } } + 320
                for (s in listOf(0.5f, 0.8f, 1.1f, 1.4f)) repeat(4) {
                    val a = quiet(rnd.nextInt(8000, all.size - 16000 - (s * 16000).toInt()))
                    val b = quiet(a + (s * 16000).toInt())
                    if (b - a < 4800) return@repeat
                    val pcm = FloatArray(4000) + all.copyOfRange(a, b) + FloatArray(6400)
                    val (_, one, frames) = run(pcm, code)
                    if (frames < 8) return@repeat
                    val (parts, three, _) = run(pcm, "en", "hi", "mr")
                    of++
                    if (one.isEmpty()) empty[0]++
                    if (three.isEmpty()) empty[1]++
                    report.println("${f.name}@$a\t$code\t${frames * 40}\t$one\t${parts.joinToString(" | ") { "[${it.language}] ${it.text}" }}")
                }
            }
            println("S short phrases without text: ${empty[0]} of $of with one language, ${empty[1]} with three")
            val noise = File(clips.parentFile, "noise/wav").listFiles().orEmpty().sorted()
            var written = 0
            for (f in noise) for (code in listOf("en", "hi")) {
                val t = run(readWav(f), code).second
                if (t.isNotEmpty()) { written++; report.println("NOISE ${f.name}\t$code\t0\t$t\t") }
            }
            println("S noises written as words: $written of ${noise.size * 2}")
            assertTrue("only $of phrases", of > 300)
            assertTrue("${empty.toList()} of $of", empty.all { it * 100 <= of * 6 })
            assertTrue("$written noises", written * 100 <= noise.size * 2 * 9)
        } }
        report.close()
        loaded.values.forEach { it.close() }
    }
}
