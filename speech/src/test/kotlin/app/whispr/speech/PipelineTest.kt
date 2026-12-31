package app.whispr.speech

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** From sound to translated text; writes build/host/pipeline.tsv to be compared with human translations. */
class PipelineTest {
    private val models = File(System.getProperty("whispr.models")!!)
    private val clips = File(System.getProperty("whispr.clips")!!)

    @Test fun speechToOtherLanguage() {
        assumeTrue(clips.isDirectory && File(models, "translate/hien").isDirectory && runCatching { Native.kernelName() }.isSuccess)
        val loaded = HashMap<String, SpeechModel>()
        val mt = HashMap<String, TranslationModel>()
        val mixed = ArrayList<String>()
        val out = File("build/host/pipeline.tsv").printWriter(Charsets.UTF_8)
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad -> LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
            val packs = object : Packs {
                override fun model(path: String) = loaded.getOrPut(path) { SpeechModel(File(models, path), 4) }
                override fun hotWords(model: SpeechModel, lang: Int): HotWords? = null
                override val voiceDetector = vad
                override val languageDetector = lid
            }
            for (order in listOf(listOf("en", "hi", "mr"), listOf("en", "hi-Deva", "mr-Deva"), listOf("hi", "en"), listOf("hi-Deva", "en"))) for (l in listOf("hi", "mr")) if (order.any { it.startsWith(l) }) for (i in 0..7) {
                val pcm = readWav(File(clips, "${l}_in_$i.wav"))
                Dictation(packs, order.map { it to if (it == "en") "en-ru-uk.tzf" else "hi-mr-ur.tzf" }, live = true, beam = 4).use { d ->
                    for (at in pcm.indices step 2560) { val n = minOf(2560, pcm.size - at); d.push(pcm.copyOfRange(at, at + n), n, false) }
                    d.finish()
                    val en = d.parts.joinToString(" ") { p ->
                        val from = p.language.take(2)
                        if (from == "en") p.text else mt.getOrPut(from) { TranslationModel(File(models, "translate/${from}en/model"), File(models, "translate/${from}en/vocab"), 4) }.translate(p.text)!!
                    }
                    if (d.parts.map { it.language.take(2) } != listOf(l)) mixed += "$order ${l}_in_$i"
                    out.println("${order.joinToString(",")}\t${l}_in_$i\t${d.parts.joinToString(" | ") { "[${it.language}] ${it.text}" }}\t$en")
                }
            }
        } }
        out.close()
        assertTrue("written in more than its own language: $mixed", mixed.size <= 2)
        (loaded.values + mt.values).forEach { it.close() }
    }
}
