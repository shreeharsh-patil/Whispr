package app.whispr.speech

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Changing language in the middle of a recording. */
class SwitchTest {
    private val models = File(System.getProperty("whispr.models")!!)
    private val clips = File(System.getProperty("whispr.clips")!!)

    @Test fun followsTheSpeaker() {
        assumeTrue(clips.isDirectory && File(models, "tinylid.bin").exists() && runCatching { Native.kernelName() }.isSuccess)
        val loaded = HashMap<String, SpeechModel>()
        val report = File("build/host/switch.tsv").printWriter(Charsets.UTF_8)
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad -> LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
            val packs = object : Packs {
                override fun model(path: String) = loaded.getOrPut(path) { SpeechModel(File(models, path), 4) }
                override fun hotWords(model: SpeechModel, lang: Int): HotWords? = null
                override val voiceDetector = vad
                override val languageDetector = lid
            }
            fun voiced(f: String): FloatArray { // without the silence around it
                val all = readWav(File(clips, f))
                val on = vad.session().use { v -> (0..all.size - 512 step 512).map { v.probability(all, it) > 0.5f } }
                val loud = all.maxOf { kotlin.math.abs(it) }
                return FloatArray((on.lastIndexOf(true) + 2 - maxOf(0, on.indexOf(true) - 3)) * 512) { i -> all.getOrElse(maxOf(0, on.indexOf(true) - 3) * 512 + i) { 0f } * 0.5f / loud }
            }
            fun run(pcm: FloatArray, vararg order: String): List<SpeechPart> =
                Dictation(packs, order.map { it to if (it == "en") "en-ru-uk.tzf" else "hi-mr-ur.tzf" }, live = true, beam = 4).use { d ->
                    for (at in pcm.indices step 2560) { val n = minOf(2560, pcm.size - at); d.push(pcm.copyOfRange(at, at + n), n, false) }
                    d.finish()
                    d.parts.toList()
                }
            for (gap in listOf(0.1f, 0.6f)) {
                var right = 0
                for (i in 0..7) for ((a, b) in listOf("hi_in" to "en_us", "en_us" to "hi_in")) {
                    val p = run(voiced("${a}_$i.wav") + FloatArray((gap * 16000).toInt()) + voiced("${b}_${(i + 3) % 8}.wav"), "en", "hi")
                    val ok = p.map { it.language } == listOf(a.take(2), b.take(2))
                    if (ok) right++
                    report.println("$gap\t$a$i\t${if (ok) "ok" else "WRONG"}\t" + p.joinToString("\t") { "[${it.language}] ${it.text}" })
                }
                assertTrue("only $right of 16 at $gap s", right >= 14)
                println("S pause $gap s: $right of 16 changes followed exactly")
            }
            for (order in listOf(arrayOf("en", "hi", "mr"))) {
                var same = 0
                var of = 0
                for (l in listOf("en_us", "hi_in", "mr_in")) if (l.take(2) in order) for (i in 0..7) {
                    val p = run(voiced("${l}_$i.wav"), *order)
                    of++
                    if (p.map { it.language } == listOf(l.take(2))) same++ else report.println("single ${order.toList()}\t$l$i\tWRONG\t" + p.joinToString("\t") { "[${it.language}] ${it.text}" })
                }
                assertTrue("only $same of $of", same >= of - 3)
                println("S one language only, ${order.toList()}: $same of $of stay in it")
            }
        } }
        report.close()
        loaded.values.forEach { it.close() }
    }
}
