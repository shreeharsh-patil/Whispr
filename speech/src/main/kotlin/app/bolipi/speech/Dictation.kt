package app.bolipi.speech

import java.io.Closeable

/** Supplies loaded packs; a pack may serve several languages. */
internal interface Packs {
    fun model(path: String): SpeechModel
    fun hotWords(model: SpeechModel, lang: Int): HotWords?
    val voiceDetector: VoiceDetector
    val languageDetector: LanguageDetector
}

/**
 * One recording in one of several possible languages. It starts in the first language at once; when enough speech has
 * been heard to know better, the audio so far is decoded again in the right one.
 */
internal class Dictation(
    private val packs: Packs,
    private val languages: List<Pair<String, String>>, // code to pack
    private val live: Boolean,
    private val beam: Int,
) : Closeable {
    private var transcriber = transcriber(languages.first().first, live)
    val language get() = transcriber.language
    val parts get() = transcriber.parts
    private var undecided = languages.size > 1
    private var asked = 0
    private var held = FloatArray(if (undecided) Transcriber.SAMPLE_RATE * 10 else 0)
    private var heldSize = 0
    private var doubt: String? = null // what a few words sounded like when the usual language was preferred

    val transcript get() = transcriber.transcript
    val speechFrames get() = transcriber.speechFrames

    fun push(pcm: FloatArray, n: Int, hurry: Boolean): Boolean {
        if (undecided) {
            if (heldSize + n > held.size) held = held.copyOf(maxOf(held.size * 2, heldSize + n))
            System.arraycopy(pcm, 0, held, heldSize, n)
            heldSize += n
        }
        val changed = transcriber.push(pcm, n, hurry)
        if (undecided && transcriber.switched) release() // clear enough to change at a pause
        val speech = transcriber.speechFrames
        if (undecided && speech >= QUICK && (asked == 0 || speech >= SURE)) return decide(if (asked++ == 0 && speech < SURE) 0.9f else 0f) or changed
        return changed
    }

    fun finish(): Transcript {
        if (undecided && transcriber.speechFrames >= 5) decide(0f)
        undecided = false
        val t = transcriber.finish()
        val other = doubt
        doubt = null
        // speech in which the usual language finds no words at all was in the other one
        if (t.text.isEmpty() && other != null) {
            switch(other)
            transcriber.finish()
        }
        release()
        return transcriber.transcript
    }

    /** Settles on the detected language if it is at least this sure of it; returns true if the text started over. */
    private fun decide(sure: Float): Boolean {
        val speech = transcriber.speech
        val (found, share) = packs.languageDetector.detect(speech.data, speech.size, languages.map { it.first }) ?: return false.also { release() }
        if (share < sure) return false
        // a word or two says little: then the usual language wins unless another is clearly likelier
        val code = if (transcriber.speechFrames < QUICK && share < 0.75f) languages.first().first else found
        if (code == language) {
            if (found != code) doubt = found else release()
            undecided = false
            return false
        }
        switch(code)
        release()
        return true
    }

    /** Starts over in another language with all that was recorded. */
    private fun switch(code: String) {
        transcriber.close()
        transcriber = transcriber(code, live)
        transcriber.push(held, heldSize)
    }

    private fun release() {
        undecided = false
        held = FloatArray(0)
        heldSize = 0
    }

    private fun voice(code: String): Voice {
        val model = packs.model(languages.first { it.first == code }.second)
        val lang = model.language(code)
        if (lang < 0) throw EngineException("this pack does not contain $code")
        return Voice(code, model, lang, packs.hotWords(model, lang))
    }

    private fun transcriber(code: String, live: Boolean) =
        Transcriber(voice(code), packs.voiceDetector, beam, live, if (languages.size > 1) ::tell else null, ::besides, ::voice)

    private fun tell(speech: FloatArray, n: Int): String? =
        packs.languageDetector.detect(speech, n, languages.map { it.first })?.takeIf { it.second >= CLEAR }?.first

    override fun close() = transcriber.close()

    private fun besides(speech: FloatArray, n: Int, code: String): String? =
        packs.languageDetector.detect(speech, n, languages.map { it.first } - code)?.first

    private companion object {
        const val CLEAR = 0.9f
        const val QUICK = 38 // frames: 1.5 s of speech
        const val SURE = 75  // 3 s
    }
}
