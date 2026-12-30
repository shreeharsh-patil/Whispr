package app.bolipi.speech

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** How often the spoken language is told apart, by seconds of speech heard. */
class DetectionTest {
    @Test fun languagesAreToldApart() {
        val models = File(System.getProperty("bolipi.models")!!)
        val clips = File(System.getProperty("bolipi.clips")!!)
        assumeTrue(clips.isDirectory && File(models, "tinylid.bin").exists() && runCatching { Native.kernelName() }.isSuccess)
        LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
            VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad ->
                for (seconds in listOf(1.5, 2.0, 3.0, 5.0)) {
                    var ok = 0; var ok2 = 0; var all = 0
                    val wrong = ArrayList<String>()
                    for (f in clips.listFiles { f -> f.name.endsWith(".wav") }!!) {
                        val pcm = readWav(f)
                        val speech = FloatArray((seconds * 16000).toInt() + 512)
                        var n = 0
                        vad.session().use { s ->
                            for (at in 0..pcm.size - 512 step 512) if (n + 512 <= speech.size && s.probability(pcm, at) > 0.5f) { pcm.copyInto(speech, n, at, at + 512); n += 512 }
                        }
                        val want = f.name.substring(0, 2)
                        val (code, p) = lid.detect(speech, n, listOf("en", "hi", "mr"))!!
                        all++
                        if (code == want) ok++ else wrong += "${f.name}>$code ${"%.2f".format(p)}"
                        if (lid.detect(speech, n, listOf("en", "hi"))!!.first == (if (want == "mr") "hi" else want)) ok2++
                    }
                    println("$seconds s: en/hi/mr $ok of $all, en/Indic $ok2 of $all  $wrong")
                }
            }
        }
    }
}
