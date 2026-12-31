package app.whispr.speech

import java.io.Closeable
import kotlin.math.roundToInt

/** Text so far: [committed] never changes any more, [provisional] is the live guess for what follows it. */
data class Transcript(val committed: String = "", val provisional: String = "") {
    val text get() = listOf(committed, provisional).filter { it.isNotEmpty() }.joinToString(" ")
}

/** One of the languages that may be spoken, ready to use. */
internal class Voice(val code: String, val model: SpeechModel, val lang: Int, val hotWords: HotWords?)

/** Text in one language. */
data class SpeechPart(val language: String, val text: String)

/**
 * Turns one recording into text while it is being made.
 *
 * Two passes over the same audio: a quick causal one gives [Transcript.provisional], and each time a sentence ends
 * (or 20 s pass) a slower one that sees the whole sentence replaces it. Only the second ever reaches the user's text,
 * so when the recording stops just the last sentence is left to decode.
 *
 * The rules for cutting audio follow TinyASR's file transcription (Apache-2.0).
 */
internal class Transcriber(
    private val voice: Voice,
    detector: VoiceDetector,
    private val beam: Int,
    live: Boolean,
    private val insist: Boolean = false, // clear speech gets words even if the model would rather write nothing
    private val nanos: () -> Long = System::nanoTime,
) : Closeable {
    private val model = voice.model
    private val hotWords = voice.hotWords
    private val info = model.languages[voice.lang]
    val language = voice.code
    private val vad = detector.session()
    private var stream: SpeechModel.LiveStream? = if (live) model.stream(voice.lang) else null
    private var streamed = ArrayList<Token>()
    private var streamNanos = 0L
    private var streamSamples = 0L

    private var audio = FloatArray(SAMPLE_RATE * 30)
    private var size = 0            // samples held, from frame `base` on
    private var base = 0
    private val voiced = FlagList() // one per frame, from `base` on
    private var vadAt = 0L          // samples the detector has heard
    private var inSpeech = false

    private var open = 0            // frame where the undecoded audio starts
    private var context = 0         // frames before it that help the next piece
    private var asked = 0           // pauses before this frame were already judged
    private var sentenceEnded = true
    private var tail = emptyList<Word>() // the last few committed words, to spot the live pass repeating them
    private var guess: Guess? = null
    private var guessNanos = 0.0    // what decoding a frame ahead of time has cost lately
    private val done = StringBuilder()
    /** The words of the text with their times, to see which speech was not understood. */
    val spoken = ArrayList<Word>()
    private var ended = false

    /** Frames of speech heard so far. */
    var speechFrames = 0
        private set

    val transcript get() = Transcript(done.toString(), provisional())

    /** Adds audio; returns true if [transcript] may have changed. [catchUp]: audio is waiting, so skip the live pass. */
    fun push(pcm: FloatArray, n: Int, catchUp: Boolean = false): Boolean {
        check(!ended)
        reserve(n)
        System.arraycopy(pcm, 0, audio, size, n)
        size += n
        listen()
        val heard = live(pcm, n, catchUp)
        return decodeReady() or heard
    }

    /** No more audio: decodes what is left. */
    fun finish(): Transcript {
        if (!ended) {
            ended = true
            val rest = size % FRAME
            if (rest != 0) { reserve(FRAME - rest); audio.fill(0f, size, size + FRAME - rest); size += FRAME - rest }
            closeStream()
            while (voiced.size < size / FRAME) voiced.add(inSpeech, 0f)
            decodeReady()
        }
        return transcript
    }

    override fun close() {
        closeStream()
        vad.close()
    }

    private fun closeStream() {
        stream?.close()
        stream = null
        streamed.clear()
    }

    private fun reserve(n: Int) {
        if (size + n > audio.size) audio = audio.copyOf(maxOf(size + n, audio.size * 3 / 2))
    }

    /** Voice flags for the frames that have been heard in full. */
    private fun listen() {
        val start = base.toLong() * FRAME
        while (vadAt + VoiceDetector.CHUNK <= start + size) {
            val p = vad.probability(audio, (vadAt - start).toInt())
            inSpeech = p > model.vadOn || (inSpeech && p > model.vadOff)
            vadAt += VoiceDetector.CHUNK
            while ((base + voiced.size + 1L) * FRAME <= vadAt) {
                voiced.add(inSpeech, p)
                if (inSpeech) speechFrames++
            }
        }
    }

    private fun live(pcm: FloatArray, n: Int, catchUp: Boolean): Boolean {
        val s = stream ?: return false
        if (catchUp) { // the causal pass cannot skip audio: without it the text simply comes sentence by sentence
            closeStream()
            return true
        }
        val t0 = nanos()
        val new = s.accept(pcm, 0, n)
        streamNanos += nanos() - t0
        streamSamples += n
        streamed += new
        if (streamSamples > 2 * SAMPLE_RATE && streamNanos / 1e9 > MAX_LIVE_SHARE * streamSamples / SAMPLE_RATE) {
            closeStream()
            return true
        }
        return new.isNotEmpty()
    }

    private fun provisional(): String {
        val better = guess?.takeIf { it.open == open }
        val from = (better?.end ?: open) * FRAME_SECONDS
        val tail = better?.words?.takeLast(3)?.ifEmpty { null } ?: tail
        var ws = words(model.pieces, streamed).filter { it.start >= from - 0.02 }
        // the live pass writes a word a little later than the sentence pass: drop its copies of committed words
        val last = tail.lastOrNull()
        if (last != null) {
            val known = tail.map { normalized(it.text) }
            var k = 0
            var j = 0
            while (k < ws.size && ws[k].start < last.end + 0.8) {
                val w = normalized(ws[k].text)
                val i = (j until known.size).firstOrNull { known[it] == w || (w.length >= 2 && known[it].isNotEmpty() && (known[it].startsWith(w) || w.startsWith(known[it]))) } ?: break
                j = i + 1
                k++
            }
            ws = ws.drop(k)
        }
        ws = better?.words.orEmpty() + ws.dropWhile { w -> w.text.none { it.isLetterOrDigit() } }
        return ws.withIndex().joinToString(" ") { (i, w) -> if (i == 0 && sentenceEnded) capitalized(w.text) else w.text }
    }

    private fun decodeReady(): Boolean {
        var any = false
        while (true) {
            val ws = nextPiece() ?: return any
            any = true
            if (ws.isEmpty()) continue
            if (done.isNotEmpty()) done.append(' ')
            ws.joinTo(done, " ") { it.text }
            spoken += ws
            tail = ws.takeLast(3)
        }
    }

    private fun flag(frame: Int) = voiced.getOrFalse(frame - base)
    private val frames get() = base + minOf(size / FRAME, voiced.size)

    /**
     * The open sentence as decoded at its latest pause, up to frame [end]. Better than the live pass on screen, and if
     * the recording stops before anything else is said it is the result, ready without a wait.
     */
    private class Guess(val open: Int, val end: Int, val words: List<Word>)

    private fun guessAhead(b: Int) {
        val fresh = b - (guess?.takeIf { it.open == open }?.end ?: open)
        // only with the time that recording leaves over: long sentences with many pauses would be decoded again and again
        if (guessNanos * (b - open) > MAX_GUESS_SHARE * fresh * FRAME_SECONDS * 1e9) return
        val t0 = nanos()
        val ws = decode(b)
        guessNanos = (nanos() - t0).toDouble() / (b - open)
        guess = Guess(open, b, ws)
    }

    /** The words of frames [open, b), as the model writes them. */
    private fun decode(b: Int, encoded: IntArray? = null): List<Word> {
        val a = maxOf(open - context, base)
        val ws = search(encoded ?: encode(a, b, silence = true))
        // The model sometimes writes nothing for a word or two. The same audio with other silence around it mostly helps.
        // (A narrower search finds words more often, but also ones that were never said.)
        if (ws.isNotEmpty() || b - a > SHORT || (open until b).count { flag(it) } < SPOKEN) return ws
        val again = search(encode(a, b, silence = false, lead = SAMPLE_RATE / FRAME)).ifEmpty { search(encode(a, b, silence = false)) }
        if (again.isNotEmpty() || !insist) return again
        // Nothing still: how sure the detector is of a voice tells a short word from a cough.
        val quiet = when (certainty(b)) {
            in SURE..1f -> 4f
            in LIKELY..SURE -> 3f
            else -> return again
        }
        return search(encode(a, b, silence = true), quiet)
            .ifEmpty { search(encode(a, b, silence = false, lead = SAMPLE_RATE / FRAME), quiet) }
            .ifEmpty { search(encode(a, b, silence = false), quiet) }
    }

    /** How clearly frames [open, b) are speech where they are. */
    private fun certainty(b: Int): Float {
        val p = (open until b).map { voiced.chance(it - base) }.filter { it > model.vadOn }
        return if (p.isEmpty()) 0f else p.average().toFloat()
    }

    // a search that keeps only the best of each step cannot weigh "nothing" against words
    private fun search(map: IntArray, quiet: Float = 0f): List<Word> {
        if (map.isEmpty()) return emptyList()
        val tokens = model.search(if (quiet > 0f) maxOf(beam, 4) else beam, hotWords, quiet).map { it.copy(frame = map[minOf(it.frame, map.size - 1)]) }
        return words(model.pieces, tokens).filter { it.start >= open * FRAME_SECONDS - 0.02 }
    }

    /** The next stretch of speech decoded, empty if it held no words, or null if more audio is needed. */
    private fun nextPiece(): List<Word>? {
        val n = frames
        val first = (open until n).firstOrNull { flag(it) }
        if (first == null) {
            if (!ended && context == 0) { // silence only: forget it, but keep a moment before the next word
                open = maxOf(open, n - LEAD)
                asked = 0
                forget()
            }
            return null
        }
        val cap = first + CAP
        var b: Int = first
        var quiet = 0
        var finished = false
        var encoded: IntArray? = null
        while (b < n && b < cap && quiet < LONG_SILENCE) {
            quiet = if (flag(b)) 0 else quiet + 1
            b++
            if (quiet != PAUSE || b <= asked) continue
            if (!ended && b + PAUSE > n) return null // hear the pause out first
            if ((b until minOf(b + PAUSE, n)).any { flag(it) }) continue
            asked = b
            if (!model.hasEndOfTurn) {
                if (!ended) guessAhead(b)
                continue
            }
            val map = encode(maxOf(open - context, base), b, silence = false)
            if ((model.finished() ?: 0f) > 0.5f) {
                b = minOf(b + PAUSE, n)
                finished = true
                if (context == 0) encoded = map
                break
            }
            if (!ended) guessAhead(b)
        }
        val sentence = finished || quiet >= LONG_SILENCE
        if (!ended && !sentence && b < cap) return null
        val cut = !sentence && b >= cap && (b < n || !ended)

        val ready = guess?.takeIf { g -> g.open == open && !cut && (g.end until b).none { flag(it) } }
        val ws = (ready?.words ?: decode(b, encoded)).toMutableList()
        guess = null
        var next = b
        context = 0
        if (cut && ws.size >= 2) { // mid-sentence: keep up to its last full stop, else up to its longest pause
            var j = (0 until ws.size - 1).lastOrNull { isEnd(ws[it].text, info) }
            context = if (j != null) SAMPLE_RATE / FRAME else 4 * SAMPLE_RATE / FRAME
            if (j == null) j = (0 until ws.size - 1).maxByOrNull { ws[it + 1].start - ws[it].end } ?: (ws.size - 2)
            next = ((ws[j].end + ws[j + 1].start) / 2 / FRAME_SECONDS).roundToInt()
            ws.subList(j + 1, ws.size).clear()
        } else if (sentence && ws.isNotEmpty()) {
            ws[ws.lastIndex] = ws.last().let { it.copy(text = closed(it.text, info)) }
        }
        open = maxOf(next, open + 1)
        asked = 0
        streamed.removeAll { it.frame < open - FORGET }
        forget()
        if (ws.isEmpty()) return ws
        if (sentenceEnded) ws[0] = ws[0].let { it.copy(text = capitalized(it.text)) }
        sentenceEnded = isEnd(ws.last().text, info)
        return balancedQuotes(ws, info)
    }

    /**
     * Encodes frames [a, b) with long pauses shortened (the model loses its way in them) and returns the original frame
     * of each one kept. [silence]: 0.8 s of it after the audio, without which the last word may not be written.
     * [lead]: frames of silence before it.
     */
    private fun encode(a: Int, b: Int, silence: Boolean, lead: Int = 0): IntArray {
        val keep = kept(b - a) { flag(a + it) }
        val pcm = FloatArray((lead + keep.size) * FRAME + if (silence) TAIL else 0)
        keep.forEachIndexed { i, f -> System.arraycopy(audio, (a - base + f) * FRAME, pcm, (lead + i) * FRAME, FRAME) }
        val frames = if (keep.isEmpty()) 0 else model.encode(pcm, pcm.size, voice.lang)
        return if (frames == 0) IntArray(0) else IntArray(lead + keep.size) { a + if (it < lead) keep[0] else keep[it - lead] }
    }

    /** Drops audio no later piece can need. */
    private fun forget() {
        val drop = minOf(open - maxOf(context, KEEP) - base, voiced.size, size / FRAME)
        if (drop < SAMPLE_RATE / FRAME) return
        System.arraycopy(audio, drop * FRAME, audio, 0, size - drop * FRAME)
        size -= drop * FRAME
        voiced.drop(drop)
        base += drop
    }

    private class FlagList {
        private var a = BooleanArray(1024)
        private var p = FloatArray(1024) // how likely the detector found it
        var size = 0
            private set
        fun add(v: Boolean, chance: Float) {
            if (size == a.size) {
                a = a.copyOf(size * 2)
                p = p.copyOf(size * 2)
            }
            p[size] = chance
            a[size++] = v
        }
        fun chance(i: Int) = if (i in 0 until size) p[i] else 0f
        fun getOrFalse(i: Int) = i in 0 until size && a[i]
        fun drop(n: Int) {
            a.copyInto(a, 0, n, size)
            p.copyInto(p, 0, n, size)
            size -= n
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME = 640                       // 40 ms
        private const val PAUSE = 6                 // 0.24 s: the pause the end-of-turn head was trained on
        private const val LONG_SILENCE = 40         // 1.6 s ends a sentence whatever the head says
        private const val CAP = 20 * SAMPLE_RATE / FRAME
        private const val TAIL = 12_800
        private const val SHORT = 4 * SAMPLE_RATE / FRAME
        private const val SPOKEN = 8                // 0.3 s: less may be a click or a cough
        // measured on 354 phrases of 0.3 to 1.4 s and 230 coughs, laughs, sneezes and other noises
        private const val SURE = 0.9f
        private const val LIKELY = 0.83f
        private const val KEEP = 4 * SAMPLE_RATE / FRAME
        private const val LEAD = 12                 // the detector notices speech a little late
        private const val FORGET = 2
        private const val MAX_LIVE_SHARE = 0.55
        private const val MAX_GUESS_SHARE = 0.35

        /** Which of [n] frames a decoding hears: at most 1 s of silence before the first speech, 1.6 s inside, 0.8 s after. */
        internal fun kept(n: Int, voiced: (Int) -> Boolean): List<Int> {
            val out = ArrayList<Int>(n)
            var i = 0
            var lead = true
            while (i < n) {
                if (voiced(i)) { out += i++; lead = false; continue }
                var j = i
                while (j < n && !voiced(j)) j++
                for (k in i until j) {
                    val near = when {
                        lead -> j - k <= 25
                        j == n -> k - i < 20
                        else -> j - i <= 40 || k - i < 20 || j - k <= 20
                    }
                    if (near) out += k
                }
                i = j
            }
            return out
        }
    }
}
