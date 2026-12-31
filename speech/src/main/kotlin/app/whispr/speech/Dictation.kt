package app.whispr.speech

import java.io.Closeable

/** The loaded models a [Dictation] works with. [model] may unload another model that is not in use. */
internal interface Packs {
    fun model(path: String): SpeechModel
    fun hotWords(model: SpeechModel, lang: Int): HotWords?
    val voiceDetector: VoiceDetector
    val languageDetector: LanguageDetector
}

/**
 * One recording in one or more languages.
 *
 * It is written in the language that seems to be spoken, so that there is text to see at once. [LanguageTrack] keeps
 * weighing what has been heard; where it comes to another view, that part is written again in the right language. The
 * end result therefore does not depend on what was thought at first.
 */
internal class Dictation(
    private val packs: Packs,
    private val languages: List<Pair<String, String>>, // code to pack
    private val live: Boolean,
    private val beam: Int,
    private val cancelled: () -> Boolean = { false }, // nobody waits for the text any more
) : Closeable {
    private val codes = languages.map { it.first }

    /** A finished stretch, with its words at frames of the whole recording. */
    private class Written(val at: Stretch, val words: List<Placed>) {
        val text get() = words.joinToString(" ") { it.text }
    }
    private class Placed(val text: String, val from: Int, val to: Int)

    private val before = ArrayList<Written>()
    // only one is ever open: loading a model may unload the one another works with
    private var now: Transcriber? = transcriber(codes[0], live)
    private var nowFrom = 0
    /** What the open stretch keeps of an earlier writing; [now] goes on after it, from frame [nowAt]. */
    private var kept = emptyList<Placed>()
    private var nowAt = 0
    private var again = 0 // frames written again while recording

    private val track: LanguageTrack? = if (codes.size < 2) null else LanguageTrack(codes, packs.languageDetector::areClose, { x, n -> packs.languageDetector.scores(x, n, codes) }) { held }
    private var held: FloatArray = FloatArray(if (track == null) 0 else Transcriber.SAMPLE_RATE * 30)
    private var size = 0
    private val ear = if (track == null) null else Ear(packs.voiceDetector, packs.model(languages[0].second))

    var language = codes[0]
        private set
    /** The text cut where the language changes. */
    val parts: List<SpeechPart> get() {
        val out = ArrayList<SpeechPart>()
        fun add(code: String, text: String) {
            if (text.isEmpty()) return
            val last = out.lastOrNull()
            if (last?.language == code) out[out.lastIndex] = SpeechPart(code, "${last.text} $text") else out += SpeechPart(code, text)
        }
        before.forEach { add(it.at.code, it.text) }
        now?.let { t ->
            add(t.language, kept.joinToString(" ") { it.text })
            add(t.language, t.transcript.committed)
        }
        return out
    }
    val transcript get() = Transcript(parts.joinToString(" ") { it.text }, now?.transcript?.provisional.orEmpty())
    val speechFrames get() = track?.speechFrames ?: now?.speechFrames ?: heard
    private var heard = 0

    fun push(pcm: FloatArray, n: Int, hurry: Boolean): Boolean {
        val changed = now!!.push(pcm, n, hurry)
        if (track == null) return changed
        if (size + n > held.size) held = held.copyOf(maxOf(held.size * 3 / 2, size + n))
        System.arraycopy(pcm, 0, held, size, n)
        size += n
        var news = false
        ear!!.listen(held, size) { if (track.add(it)) news = true }
        // what is still waiting to be heard comes first; the end puts everything right anyway
        if (!news || hurry) return changed
        return follow(track.stretches(size / Transcriber.FRAME, last = false), last = false) or changed
    }

    fun finish(): Transcript {
        if (cancelled()) return transcript
        if (track != null) {
            val rest = size % Transcriber.FRAME
            if (rest != 0) {
                val pad = FloatArray(Transcriber.FRAME - rest)
                push(pad, pad.size, hurry = true)
            }
            if (track.speechFrames > 0) follow(track.stretches(size / Transcriber.FRAME, last = true), last = true)
        }
        now?.let { t ->
            t.finish()
            heard = t.speechFrames
            before += opened(maxOf(nowFrom, size / Transcriber.FRAME))
            t.close()
            now = null
        }
        if (track != null) repair()
        parts.maxByOrNull { it.text.length }?.let { language = it.language }
        return transcript
    }

    /** Makes the text agree with [wanted]; returns true if something was written again. */
    private fun follow(wanted: List<Stretch>, last: Boolean): Boolean {
        if (cancelled()) return false
        val target = settled(wanted)
        val t = now!!
        val final = target.last()
        language = final.code
        val keep = t.language == final.code && nowFrom == final.from
        val past = target.dropLast(1)
        if (keep && before.map { it.at } == past) return false
        val old = before + opened(size / Transcriber.FRAME)
        // with the last stretch still open in another model there is no room for more: it is written again as well
        val missing = past.any { p -> old.none { it.at == p } }
        if (!last) {
            // The end puts everything right anyway. Until then speaking goes on, and must not wait for long.
            val cost = past.filter { p -> old.none { it.at == p } }.sumOf { it.to - reuse(it, old).second } +
                if (keep && !missing) 0 else size / Transcriber.FRAME - reuse(final, old).second
            if (cost > AT_ONCE || again + cost > maxOf(2 * AT_ONCE, size / Transcriber.FRAME / 2)) return false
            again += cost
        }
        before.clear()
        if (!keep) {
            t.close()
            now = null
        }
        if (keep && missing) {
            t.close()
            now = null
        }
        for (p in past) before += old.firstOrNull { it.at == p } ?: write(p, old)
        if (now == null) {
            val (words, at) = reuse(final, old)
            nowFrom = final.from
            nowAt = at
            kept = words
            val t2 = transcriber(final.code, live && !last)
            now = t2
            t2.hear(at * Transcriber.FRAME, size, catchUp = last)
        }
        return true
    }

    private fun opened(end: Int) = Written(Stretch(now!!.language, nowFrom, end), kept + now!!.spoken.placed(nowAt))

    /** Gives a transcriber [held] from sample [from] to [to], in pieces so that a long recording is not held twice more. */
    private fun Transcriber.hear(from: Int, to: Int, catchUp: Boolean = false) {
        for (at in from until to step SLICE) {
            if (cancelled()) return
            val n = minOf(SLICE, to - at)
            push(held.copyOfRange(at, at + n), n, catchUp)
        }
    }

    /** The whole sentences of [old] that can stay in [wanted], and the frame from where it has to be written. */
    private fun reuse(wanted: Stretch, old: List<Written>): Pair<List<Placed>, Int> {
        val had = old.firstOrNull { it.at.code == wanted.code && it.at.from == wanted.from } ?: return emptyList<Placed>() to wanted.from
        val same = had.words
        val end = minOf(wanted.to, had.at.to) - SAME
        val i = (0 until same.lastIndex).lastOrNull { same[it].text.lastOrNull()?.let { c -> c in ENDS } == true && same[it + 1].from - same[it].to >= PAUSE && same[it + 1].from <= end } ?: return emptyList<Placed>() to wanted.from
        val at = (same[i].to + same[i + 1].from) / 2
        return if (at - wanted.from < WORTH) emptyList<Placed>() to wanted.from else same.subList(0, i + 1).toList() to at
    }

    /** [wanted] with the cuts that were made already, where they are nearly the same. */
    private fun settled(wanted: List<Stretch>): List<Stretch> {
        val had = before.map { it.at } + Stretch(now!!.language, nowFrom, Int.MAX_VALUE)
        val out = ArrayList(wanted)
        for (i in 1 until out.size) {
            val k = (1 until had.size).firstOrNull { had[it].code == out[i].code && had[it - 1].code == out[i - 1].code && kotlin.math.abs(had[it].from - out[i].from) <= SAME } ?: continue
            out[i - 1] = out[i - 1].copy(to = had[k].from)
            out[i] = out[i].copy(from = had[k].from)
        }
        return out
    }

    private fun write(s: Stretch, old: List<Written> = emptyList(), insist: Boolean = false): Written {
        val (words, at) = if (old.isEmpty()) emptyList<Placed>() to s.from else reuse(s, old)
        val to = minOf(size, s.to * Transcriber.FRAME)
        if (to <= at * Transcriber.FRAME || cancelled()) return Written(s, words)
        return transcriber(s.code, live = false, insist).use {
            it.hear(at * Transcriber.FRAME, to)
            it.finish()
            Written(s, words + it.spoken.placed(at))
        }
    }

    /** Clear speech without a word written for it was most likely in another language after all. */
    private fun repair() {
        for (i in before.indices.reversed()) {
            if (cancelled()) return
            val w = before[i]
            val speech = track!!.speechIn(w.at.from, w.at.to)
            val all = w.words.isEmpty()
            val mute = longestMute(speech, w.words)
            var gap: List<Int>? = null
            var found: Written? = null
            if (mute.size >= if (all) MUTE_ALL else MUTE) {
                gap = mute
                found = track.besides(w.at.code, start(w, mute), end(w, mute))?.let { write(Stretch(it, start(w, mute), end(w, mute))) }
            }
            if (found == null || found.words.isEmpty()) {
                gap = if (all) speech.takeIf { it.size >= MUTE_ALL } else lonely(speech, w.words)
                found = gap?.let { write(Stretch(w.at.code, start(w, it), end(w, it)), insist = true) }
            }
            if (gap == null || found == null || found.words.isEmpty()) continue
            val from = start(w, gap)
            before.removeAt(i)
            before.addAll(i, listOf(
                Written(w.at.copy(to = from), w.words.filter { it.from < from }),
                found,
                Written(w.at.copy(from = end(w, gap)), w.words.filter { it.from >= from }),
            ).filter { it.words.isNotEmpty() })
        }
    }

    private fun start(w: Written, gap: List<Int>) = if (w.words.isEmpty()) w.at.from else maxOf(w.at.from, gap.first() - 3)
    private fun end(w: Written, gap: List<Int>) = if (w.words.isEmpty()) w.at.to else minOf(w.at.to, gap.last() + 4)

    /** The longest stretch of speech between two pauses that has no word in it or right beside it. */
    private fun lonely(speech: List<Int>, words: List<Placed>): List<Int>? {
        val said = ArrayList<MutableList<Int>>()
        for (f in speech) if (said.isNotEmpty() && f - said.last().last() <= PAUSE) said.last() += f else said += arrayListOf(f)
        return said.filter { s -> s.size >= MUTE_ALL && words.none { it.to >= s.first() - PAUSE && it.from <= s.last() + PAUSE } }.maxByOrNull { it.size }
    }

    private fun longestMute(speech: List<Int>, words: List<Placed>): List<Int> {
        var best = emptyList<Int>()
        var run = ArrayList<Int>()
        for (f in speech) {
            if (words.any { f >= it.from - REACH && f <= it.to + REACH }) run = ArrayList() else run += f
            if (run.size > best.size) best = run
        }
        return best
    }

    private fun List<Word>.placed(from: Int) = map { Placed(it.text, from + (it.start / FRAME_SECONDS).toInt(), from + (it.end / FRAME_SECONDS).toInt()) }

    // with several languages another one is tried before this one is made to find words, see [repair]
    private fun transcriber(code: String, live: Boolean, insist: Boolean = codes.size < 2): Transcriber {
        val model = packs.model(languages.first { it.first == code }.second)
        val lang = model.language(code)
        if (lang < 0) throw EngineException("this pack does not contain $code")
        return Transcriber(Voice(code, model, lang, packs.hotWords(model, lang)), packs.voiceDetector, beam, live, insist)
    }

    override fun close() {
        now?.close()
        now = null
        ear?.close()
    }

    /** Tells the frames with speech in a recording. */
    private class Ear(detector: VoiceDetector, model: SpeechModel) : Closeable {
        private val vad = detector.session()
        private val on = model.vadOn
        private val off = model.vadOff
        private var at = 0
        private var frame = 0
        private var speech = false

        fun listen(audio: FloatArray, size: Int, found: (Int) -> Unit) {
            while (at + VoiceDetector.CHUNK <= size) {
                val p = vad.probability(audio, at)
                speech = p > on || (speech && p > off)
                at += VoiceDetector.CHUNK
                while ((frame + 1) * Transcriber.FRAME <= at) {
                    if (speech) found(frame)
                    frame++
                }
            }
        }

        override fun close() = vad.close()
    }

    private companion object {
        const val AT_ONCE = 750 // frames: 30 s
        const val WORTH = 500   // 20 s: less is simply written again
        const val SLICE = 10 * Transcriber.SAMPLE_RATE
        const val ENDS = ".?!।؟۔"
        const val SAME = 25     // frames: cuts closer than 1 s are the same
        const val MUTE = 38     // 1.5 s of speech
        const val MUTE_ALL = 8
        const val PAUSE = 6
        const val REACH = 15    // a word may be written up to 0.6 s from its sound
    }
}
