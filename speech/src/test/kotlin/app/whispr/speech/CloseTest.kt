package app.whispr.speech

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Hindi and Marathi in one recording: a change is found, and a recording in one of them stays whole. */
class CloseTest {
    @Test fun hindiAndMarathi() {
        val models = File(System.getProperty("whispr.models")!!)
        val clips = File(System.getProperty("whispr.clips")!!)
        assumeTrue(clips.isDirectory && runCatching { Native.kernelName() }.isSuccess)
        var changes = 0
        var followed = 0
        var same = 0
        var whole = 0
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad -> LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
            val codes = listOf("en", "hi", "mr")
            fun run(name: String, pcm: FloatArray): List<String> {
                val t = LanguageTrack(codes, lid::areClose, { x, n -> lid.scores(x, n, codes) }) { pcm }
                vad.session().use { v ->
                    var on = false
                    var frame = 0
                    for (at in 0..pcm.size - 512 step 512) {
                        val p = v.probability(pcm, at)
                        on = p > 0.5f || (on && p > 0.35f)
                        while ((frame + 1) * Transcriber.FRAME <= at + 512) { if (on) t.add(frame); frame++ }
                    }
                }
                return t.stretches(pcm.size / Transcriber.FRAME, last = true).map { it.code }.also { if (it != name.split("+").map { n -> n.take(2) }.distinct()) println("C $name $it") }
            }
            fun clip(l: String, i: Int) = readWav(File(clips, "${l}_in_${i % 8}.wav"))
            for (i in 0..7) {
                for (l in listOf("hi", "mr")) {
                    same += 2
                    if (run("$l$i", clip(l, i)) == listOf(l)) whole++
                    if (run("$l$i+$l${i + 3}", clip(l, i) + FloatArray(8000) + clip(l, i + 3)) == listOf(l)) whole++
                }
                for ((a, b) in listOf("hi" to "mr", "mr" to "hi")) {
                    changes++
                    if (run("$a$i+$b${i + 3}", clip(a, i) + FloatArray(8000) + clip(b, i + 3)) == listOf(a, b)) followed++
                }
            }
        } }
        println("S Hindi and Marathi: $followed of $changes changes followed, $whole of $same in one language kept whole")
        assertTrue("$followed of $changes", followed >= 13)
        assertTrue("$whole of $same", whole >= 29)
    }
}
