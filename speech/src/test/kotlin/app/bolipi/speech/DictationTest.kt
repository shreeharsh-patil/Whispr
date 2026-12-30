package app.bolipi.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Starting in the wrong language must not matter. */
class DictationTest {
    private val models = File(System.getProperty("bolipi.models")!!)
    private val clips = File(System.getProperty("bolipi.clips")!!)

    @Test fun switchesToTheSpokenLanguage() {
        assumeTrue(clips.isDirectory && File(models, "tinylid.bin").exists() && runCatching { Native.kernelName() }.isSuccess)
        val loaded = HashMap<String, SpeechModel>()
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad ->
            LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
                val packs = object : Packs {
                    override fun model(path: String) = loaded.getOrPut(path) { SpeechModel(File(models, path), 4) }
                    override fun hotWords(model: SpeechModel, lang: Int) = HotWords.build(listOf("Sintra"), model.pieces, model.ids(lang))
                    override val voiceDetector = vad
                    override val languageDetector = lid
                }
                var shown = ""
                var frames = 0
                fun run(clip: String, vararg order: String, seconds: Float = 99f): Pair<String, String> {
                    val d = Dictation(packs, order.map { it to if (it == "en") "en-ru-uk.tzf" else "hi-mr-ur.tzf" }, live = true, beam = 4)
                    val all = readWav(File(clips, clip))
                    val pcm = if (seconds < 99f) phrase(vad, all, seconds) else all
                    shown = ""
                    d.use {
                        for (at in pcm.indices step 2560) { val n = minOf(2560, pcm.size - at); d.push(pcm.copyOfRange(at, at + n), n, false); d.transcript.text.let { if (it.isNotEmpty()) shown = it } }
                        return (d.finish().text to d.language).also { frames = d.speechFrames }
                    }
                }
                val (hi, l1) = run("hi_in_7.wav", "en", "hi")
                assertEquals("hi", l1)
                assertTrue(hi, "\u0915\u0939\u093E" in hi && "pH" in hi)
                val (en, l2) = run("en_us_2.wav", "hi", "en")
                assertEquals("en", l2)
                assertTrue(en, "Sintra" in en) // written "Centra" without the custom word
                // a few words, spoken in the language that is not the usual one: they may be misheard, but never vanish
                var right = 0
                var of = 0
                var empty = 0
                val report = File("build/host/short.tsv").printWriter(Charsets.UTF_8)
                for (i in 0..7) for (seconds in listOf(0.8f, 1.1f, 1.4f)) for ((clip, own, other) in listOf(Triple("hi_in_$i.wav", "hi", "en"), Triple("en_us_$i.wav", "en", "hi"))) {
                    val (text, l) = run(clip, other, own, seconds = seconds)
                    report.println("$clip\t$seconds\t$l\t${frames * 40} ms\t$text\t$shown")
                    of++
                    if (l == own) right++
                    if (text.isEmpty() && frames >= 8) empty++ // in less than 0.3 s there is nothing to find
                }
                report.close()
                println("short phrases in the second language: $right of $of recognised as such, $empty without words though something was said")
                assertTrue("$right of $of", right >= 42)
                assertTrue("$empty empty", empty <= 6)
            }
        }
        loaded.values.forEach { it.close() }
    }

    /** About the last [seconds] of speech of a clip, from the quietest moment near there, and some silence. */
    private fun phrase(vad: VoiceDetector, all: FloatArray, seconds: Float): FloatArray {
        val flags = vad.session().use { v -> (0..all.size - 512 step 512).map { v.probability(all, it) > 0.5f } }
        val end = (flags.lastIndexOf(true) + 1) * 512
        val about = end - (seconds * 16000).toInt()
        val from = (about - 4000..about + 4000 step 80).filter { it >= 0 }.minBy { a -> (a until a + 640).sumOf { kotlin.math.abs(all[it]).toDouble() } }
        return FloatArray(4000) + all.copyOfRange(from, minOf(all.size, end + 1600)) + FloatArray(6400)
    }
}
