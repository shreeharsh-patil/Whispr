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
 * People change language while they talk. So at each pause [tell] is asked what the stretch since the last one was in;
 * if that is another language, the text is cut there and goes on in that one.
 *
 * The rules for cutting audio follow TinyASR's file transcription (Apache-2.0).
 */
internal class Transcriber(
    private var voice: Voice,
    detector: VoiceDetector,
    private val beam: Int,
    live: Boolean,
    /** The language of so many samples of speech given the current language, or null if unsure. */
    private val tell: ((FloatArray, Int, String) -> String?)? = null,
    /** The likeliest language of so many samples of speech apart from the one given. */
    private val besides: (FloatArray, Int, String) -> String? = { _, _, _ -> null },
    private val voiceOf: (String) -> Voice = { voice },
    private val nanos: () -> Long = System::nanoTime,
) : Closeable {
    private val model get() = voice.model
    private val lang get() = voice.lang
    private val hotWords get() = voice.hotWords
    private val info get() = model.languages[lang]
    val language get() = voice.code
    /** The language has changed since the start. */
    var switched = false
        private set
    private val vad = detector.session()
    private var stream: SpeechModel.LiveStream? = if (live) model.stream(lang) else null
    private var streamed = ArrayList<Token>()
    private var streamFrom = 0      // frame of the recording where the live pass began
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
    private var told = 0            // up to this frame the language is known to be the current one
    private var retried = 0         // up to this frame another language was tried because the current one found no words
    private var sentenceEnded = true
    private var tail = emptyList<Word>() // the last few committed words, to spot the live pass repeating them
    private var guess: Guess? = null
    private var guessNanos = 0.0    // what decoding a frame ahead of time has cost lately
    private var wanted: Change? = null // the language to go on in once the piece before it is written
    private val done = StringBuilder()
    private val written = ArrayList<SpeechPart>()
    private var ended = false

    /** Frames of speech heard so far. */
    var speechFrames = 0
        private set

    /** The first seconds of speech without the pauses, to tell the language by. */
    val speech = Speech()

    class Speech {
        val data = FloatArray(3 * SAMPLE_RATE)
        var size = 0
            internal set
    }

    val transcript get() = Transcript(done.toString(), provisional())
    val parts: List<SpeechPart> get() = written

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
            while (voiced.size < size / FRAME) voiced.add(inSpeech)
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
                voiced.add(inSpeech)
                if (inSpeech) {
                    speechFrames++
                    val at = (voiced.size - 1) * FRAME
                    if (speech.size + FRAME <= speech.data.size) {
                        System.arraycopy(audio, at, speech.data, speech.size, FRAME)
                        speech.size += FRAME
                    }
                }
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
        new.mapTo(streamed) { it.copy(frame = it.frame + streamFrom) }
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
            val text = ws.joinToString(" ") { it.text }
            done.append(text)
            val last = written.lastOrNull()
            if (last?.language == language) written[written.lastIndex] = last.copy(text = "${last.text} $text") else written += SpeechPart(language, text)
            tail = ws.takeLast(3)
            wanted?.let {
                wanted = null
                switchTo(it.code)
                told = maxOf(told, it.until)
            }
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
        return search(encode(a, b, silence = false, lead = SAMPLE_RATE / FRAME)).ifEmpty { search(encode(a, b, silence = false)) }
    }

    private fun search(map: IntArray): List<Word> {
        if (map.isEmpty()) return emptyList()
        val tokens = model.search(beam, hotWords).map { it.copy(frame = map[minOf(it.frame, map.size - 1)]) }
        return words(model.pieces, tokens).filter { it.start >= open * FRAME_SECONDS - 0.02 }
    }

    /** Marks frames heard so far as already judged in the current language (used right after an initial switch). */
    fun markToldUpToSpeech() {
        told = maxOf(told, frames)
    }

    /** Another language than the current one, spoken from frame [at] on, confirmed up to [until]. */
    private class Change(val code: String, val at: Int, val until: Int)

    /** Looks for a change of language in frames [told, b), if there is enough speech in them to tell. */
    private fun change(b: Int): Change? {
        tell ?: return null
        val from = maxOf(told, open)
        val spoken = (from until b).filter { flag(it) }
        if (spoken.size < TELLING) return null
        if (spoken.size <= LISTEN) {
            val code = languageOf(spoken) ?: return null
            if (code != language) return Change(code, from, b)
        } else {
            // long enough for a change without a pause: go through it in steps
            var step = 0
            while (step + WINDOW <= spoken.size) {
                val code = languageOf(spoken.subList(step, step + WINDOW))
                // one odd window may be a name or a borrowed phrase
                val next = step + HOP
                if (code != null && code != language && (next + WINDOW > spoken.size || languageOf(spoken.subList(next, next + WINDOW)) == code)) {
                    val until = spoken[step + WINDOW - 1] + 1
                    if (step == 0) return Change(code, from, until)
                    val near = maxOf(1, step - HOP / 2) until minOf(step + HOP, spoken.size)
                    return Change(code, spoken[near.minBy { loudness(spoken[it - 1]) + loudness(spoken[it]) }], until)
                }
                step = next
            }
            // Also inspect the trailing window so a language switch near the end is never skipped and marked as `told`.
            val tailStart = spoken.size - WINDOW
            if (tailStart > 0 && tailStart != step - HOP) {
                val code = languageOf(spoken.subList(tailStart, spoken.size))
                if (code != null && code != language) {
                    val near = maxOf(1, tailStart - HOP / 2) until minOf(tailStart + HOP, spoken.size)
                    return Change(code, spoken[near.minBy { loudness(spoken[it - 1]) + loudness(spoken[it]) }], b)
                }
            }
        }
        told = b
        return null
    }

    private fun languageOf(frames: List<Int>): String? = sound(frames).let { tell?.invoke(it, it.size, language) }

    private fun sound(frames: List<Int>): FloatArray {
        val pcm = FloatArray(frames.size * FRAME)
        frames.forEachIndexed { i, f -> System.arraycopy(audio, (f - base) * FRAME, pcm, i * FRAME, FRAME) }
        return pcm
    }

    /** Speech before frame [b] of which nothing was written: most likely it is in another language. */
    private fun unwritten(ws: List<Word>, b: Int): Change? {
        if (tell == null || b <= retried) return null
        val from = ws.lastOrNull()?.let { (it.end / FRAME_SECONDS).roundToInt() + 8 } ?: open
        val spoken = (maxOf(from, open) until b).filter { flag(it) }
        if (spoken.size < if (ws.isEmpty()) RETRY_EMPTY else UNWRITTEN) return null
        retried = b
        val pcm = sound(spoken.takeLast(LISTEN))
        return besides(pcm, pcm.size, language)?.let { Change(it, if (ws.isEmpty()) open else spoken.first(), b) }
    }

    private fun loudness(frame: Int): Float {
        var sum = 0f
        for (i in (frame - base) * FRAME until (frame - base + 1) * FRAME) sum += audio[i] * audio[i]
        return sum
    }

    /** Goes on in another language from [open]. */
    private fun switchTo(code: String) {
        val live = stream != null
        closeStream() // before its model may be unloaded
        voice = voiceOf(code)
        switched = true
        guess = null
        context = 0
        asked = 0
        tail = emptyList()
        if (!live) return
        streamFrom = open
        stream = model.stream(lang).also { s ->
            val from = (open - base) * FRAME
            s.accept(audio, from, size - from).mapTo(streamed) { it.copy(frame = it.frame + streamFrom) }
        }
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
        var pendingChange: Change? = null
        while (b < n && b < cap && quiet < LONG_SILENCE) {
            quiet = if (flag(b)) 0 else quiet + 1
            b++
            if (quiet != PAUSE || b <= asked) continue
            if (!ended && b + PAUSE > n) return null // hear the pause out first
            if ((b until minOf(b + PAUSE, n)).any { flag(it) }) continue
            asked = b
            val other = change(b)
            if (other != null) {
                if ((open until other.at).none { flag(it) }) {
                    switchTo(other.code)
                    told = maxOf(told, other.until)
                    return emptyList()
                }
                b = other.at // first write what was said before
                pendingChange = other
                finished = true
                break
            }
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
        if (!finished && (b >= cap || ended && b == n)) change(b)?.let { other -> // no pause after the last words
            if ((open until other.at).none { flag(it) }) {
                switchTo(other.code)
                told = maxOf(told, other.until)
                return emptyList()
            }
            b = other.at
            pendingChange = other
            finished = true
        }
        var sentence = finished || quiet >= LONG_SILENCE
        if (!ended && !sentence && b < cap) return null
        val cut = !sentence && b >= cap && (b < n || !ended)

        val ready = guess?.takeIf { g -> g.open == open && !cut && (g.end until b).none { flag(it) } }
        val ws = (ready?.words ?: decode(b, encoded)).toMutableList()
        guess = null
        val heard = b
        val lost = if (cut || pendingChange != null) null else unwritten(ws, b)
        if (lost != null) {
            if (ws.isEmpty()) {
                switchTo(lost.code)
                told = heard
                return ws
            }
            b = lost.at
            sentence = true
        }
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
        if (ws.isEmpty()) {
            pendingChange?.let {
                switchTo(it.code)
                told = maxOf(told, it.until)
            }
            return ws
        }
        if (lost != null) wanted = Change(lost.code, lost.at, heard)
        else if (pendingChange != null) wanted = pendingChange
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
        val frames = if (keep.isEmpty()) 0 else model.encode(pcm, pcm.size, lang)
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
        var size = 0
            private set
        fun add(v: Boolean) {
            if (size == a.size) a = a.copyOf(size * 2)
            a[size++] = v
        }
        fun getOrFalse(i: Int) = i in 0 until size && a[i]
        fun drop(n: Int) {
            a.copyInto(a, 0, n, size)
            size -= n
        }
    }

    companion object {
        private const val TELLING = 25              // 1 s of speech: less does not tell the language
        private const val RETRY_EMPTY = 12          // 0.48 s: retry another language if current one heard nothing
        private const val LISTEN = 75
        private const val UNWRITTEN = 38            // 1.5 s
        private const val WINDOW = 50               // 2 s
        private const val HOP = 25
        const val SAMPLE_RATE = 16_000
        const val FRAME = 640                       // 40 ms
        private const val PAUSE = 6                 // 0.24 s: the pause the end-of-turn head was trained on
        private const val LONG_SILENCE = 40         // 1.6 s ends a sentence whatever the head says
        private const val CAP = 20 * SAMPLE_RATE / FRAME
        private const val TAIL = 12_800
        private const val SHORT = 4 * SAMPLE_RATE / FRAME
        private const val SPOKEN = 8                // 0.3 s: less may be a click or a cough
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
