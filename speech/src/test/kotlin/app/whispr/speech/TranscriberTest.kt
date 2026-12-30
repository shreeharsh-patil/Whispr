package app.whispr.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Real models and real recordings on the PC. Needs tools/build-host.sh, models-cache/ and -Pwhispr.clips=<dir>. */
class TranscriberTest {
    private val models = File(System.getProperty("whispr.models")!!)
    private val clips = File(System.getProperty("whispr.clips")!!)

    @Test fun pausesAreShortened() {
        // 30 silent, 10 voiced, 100 silent, 10 voiced, 50 silent
        val v = BooleanArray(200) { it in 30 until 40 || it in 140 until 150 }
        val kept = Transcriber.kept(200) { v[it] }
        assertEquals((5 until 60) + (120 until 170), kept) // 1 s before, 0.8 s on each side of the pause and at the end
        assertEquals((0 until 10).toList(), Transcriber.kept(10) { true })
    }

    @Test fun sentencesOfManyRecordings() = withEngine { vad ->
        val packs = HashMap<String, SpeechModel>()
        val report = File("build/host/transcripts.tsv").printWriter(Charsets.UTF_8) // the console may not know Devanagari
        try {
            for (f in clips.listFiles { f -> f.name.endsWith(".wav") }!!.sortedBy { it.name }) {
                val lang = when (f.name.substring(0, 2)) { "hi" -> "hi-Deva"; "mr" -> "mr-Deva"; else -> "en" }
                val m = packs.getOrPut(if (lang == "en") "en-ru-uk" else "hi-mr-ur") {
                    SpeechModel(File(models, if (lang == "en") "en-ru-uk.tzf" else "hi-mr-ur.tzf"), 4)
                }
                val pcm = readWav(f)
                val t = Transcriber(Voice(lang, m, m.language(lang), null), vad, 4, live = true)
                val shown = ArrayList<Transcript>()
                val t0 = System.nanoTime()
                val chunk = FloatArray(1600)
                for (at in 0..pcm.size - 1600 step 1600) {
                    pcm.copyInto(chunk, 0, at, at + 1600)
                    if (t.push(chunk, 1600)) shown += t.transcript
                }
                val t1 = System.nanoTime()
                val end = t.finish()
                val t2 = System.nanoTime()
                t.close()
                println("${f.name} ${pcm.size / 16000}s  recording ${(t1 - t0) / 1_000_000} ms, after stop ${(t2 - t1) / 1_000_000} ms")
                report.println("${f.name}\t${shown.lastOrNull()?.text}\t${end.text}")
                assertTrue("nothing recognised in ${f.name}", end.committed.length > 20)
                assertEquals("", end.provisional)
                shown.zipWithNext { a, b -> assertTrue("committed text changed", b.committed.startsWith(a.committed)) }
            }
        } finally {
            report.close()
            packs.values.forEach { it.close() }
        }
    }

    @Test fun silenceGivesNothing() = withEngine { vad ->
        SpeechModel(File(models, "en-ru-uk.tzf"), 4).use { m ->
            Transcriber(Voice("en", m, 0, null), vad, 4, live = true).use { t ->
                val noise = java.util.Random(1)
                repeat(200) { t.push(FloatArray(1600) { (noise.nextGaussian() * 0.001).toFloat() }, 1600) }
                assertEquals("", t.finish().text)
            }
        }
    }

    @Test fun longRecordingWithoutPauses() = withEngine { vad ->
        val one = clips.listFiles { f -> f.name.startsWith("en_us") }!!.sortedBy { it.name }.take(4).map { readWav(it) }
        val pcm = one.reduce { a, b -> a + b }
        SpeechModel(File(models, "en-ru-uk.tzf"), 4).use { m ->
            Transcriber(Voice("en", m, 0, null), vad, 4, live = false).use { t ->
                t.push(pcm, pcm.size)
                val text = t.finish().text
                println("joined: $text")
                for (w in listOf("communication", "capital letter", "fascinating", "cabbage")) assertTrue("missing $w", w in text)
            }
        }
    }

    private fun withEngine(block: (VoiceDetector) -> Unit) {
        assumeTrue("no clips", clips.isDirectory && File(models, "en-ru-uk.tzf").exists())
        assumeTrue("no host engine", runCatching { Native.kernelName() }.isSuccess)
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use(block)
    }
}
