package app.whispr.speech

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Minutes of Hindi with a few English sentences in between: nothing is lost, and speaking never waits for long. */
class LongTest {
    private val models = File(System.getProperty("whispr.models")!!)
    private val clips = File(System.getProperty("whispr.clips")!!)

    @Test fun longRecordings() {
        assumeTrue(clips.isDirectory && runCatching { Native.kernelName() }.isSuccess)
        val names = listOf("hi_in_0", "hi_in_1", "hi_in_2", "hi_in_4", "hi_in_5", "hi_in_6", "hi_in_7", "hi_in_1", "hi_in_2", "en_us_3", "hi_in_4", "hi_in_5", "hi_in_6", "en_us_7", "en_us_1", "hi_in_7", "hi_in_0")
        val loaded = HashMap<String, SpeechModel>()
        VoiceDetector(File(models, "silero_vad.onnx").readBytes()).use { vad -> LanguageDetector(File(models, "tinylid.bin").readBytes(), 4).use { lid ->
            val packs = object : Packs {
                override fun model(path: String) = loaded.getOrPut(path) { SpeechModel(File(models, path), 4) }
                override fun hotWords(model: SpeechModel, lang: Int): HotWords? = null
                override val voiceDetector = vad
                override val languageDetector = lid
            }
            fun dictation(codes: List<String>, cancelled: () -> Boolean = { false }) = Dictation(packs, codes.map { it to if (it == "en") "en-ru-uk.tzf" else "hi-mr-ur.tzf" }, live = true, beam = 4, cancelled = cancelled)
            fun words(d: Dictation) = d.transcript.text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
            val pause = FloatArray(12_000)
            val sounds = names.map { readWav(File(clips, "$it.wav")) + pause }
            val alone = names.indices.flatMap { i -> dictation(listOf(names[i].take(2))).use { d -> d.push(sounds[i], sounds[i].size, false); d.finish(); words(d) } }
            val all = FloatArray(sounds.sumOf { it.size }).also { a -> var at = 0; for (s in sounds) { s.copyInto(a, at); at += s.size } }

            dictation(listOf("hi", "mr", "en")).use { d ->
                var total = 0L
                var longest = 0L
                for (at in all.indices step 2560) {
                    val n = minOf(2560, all.size - at)
                    val t = System.nanoTime()
                    d.push(all.copyOfRange(at, at + n), n, false)
                    (System.nanoTime() - t).let { total += it; longest = maxOf(longest, it) }
                }
                val t = System.nanoTime()
                d.finish()
                println("S ${all.size / 16_000} s of speech: ${total / 1_000_000} ms while speaking, at most ${longest / 1_000_000} ms at once, ${(System.nanoTime() - t) / 1_000_000} ms after it")
                val same = common(alone, words(d)).toDouble() / alone.size
                println("S languages ${d.parts.map { it.language }}, %.3f of ${alone.size} words as when dictated one by one, ${words(d).size} written".format(same))
                // one short sentence may count as part of what surrounds it, two in a row may not
                assertTrue("${d.parts.map { it.language }}", d.parts.size in listOf(3, 5) && d.parts.withIndex().all { (i, p) -> p.language == if (i % 2 == 0) "hi" else "en" })
                assertTrue("$same", same > 0.93)
            }

            // cancelled: the end comes at once
            var stop = false
            dictation(listOf("en", "hi", "mr")) { stop }.use { d ->
                for (at in 0 until 60 * 16_000 step 2560) d.push(all.copyOfRange(at, at + 2560), 2560, true)
                stop = true
                loaded.values.forEach { it.cancel(true) }
                val t = System.nanoTime()
                d.finish()
                val ms = (System.nanoTime() - t) / 1_000_000
                println("S cancelled: $ms ms")
                assertTrue("$ms ms", ms < 1000)
            }
        } }
        loaded.values.forEach { it.close() }
    }

    private fun common(a: List<String>, b: List<String>): Int {
        var row = IntArray(b.size + 1)
        for (x in a) {
            val next = IntArray(b.size + 1)
            for (j in b.indices) next[j + 1] = if (b[j] == x) row[j] + 1 else maxOf(row[j + 1], next[j])
            row = next
        }
        return row[b.size]
    }
}
