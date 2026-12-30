package app.whispr.speech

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
    private val codes = languages.map { it.first }
    private var transcriber = transcriber(languages.first().first, live)
    val language get() = transcriber.language
    val parts get() = transcriber.parts
    private var undecided = languages.size > 1
    private var checks = 0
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
        if (undecided) {
            when {
                speech >= SURE -> return decideStreaming(final = true) or changed
                speech >= QUICK && checks < 2 -> { checks = 2; return decideStreaming(final = false, fast = false) or changed }
                speech >= FAST && checks < 1 -> { checks = 1; return decideStreaming(final = false, fast = true) or changed }
            }
        }
        return changed
    }

    fun finish(): Transcript {
        if (undecided && transcriber.speechFrames >= 5) decideFinal()
        undecided = false
        val t = transcriber.finish()
        val other = doubt
        doubt = null
        // speech in which the usual language finds no words at all was in the other one
        if (t.text.isEmpty() && other != null) {
            switch(other, finishing = true)
            transcriber.finish()
        }
        release()
        return transcriber.transcript
    }

    /** Streaming decision at [FAST], [QUICK], or [SURE]: compares top candidate directly against the current language. */
    private fun decideStreaming(final: Boolean, fast: Boolean = false): Boolean {
        val speech = transcriber.speech
        val scores = packs.languageDetector.scores(speech.data, speech.size, codes)
        val best = scores.maxByOrNull { it.value } ?: return false.also { release() }
        val found = best.key
        val pBest = best.value
        val pCurrent = scores[language] ?: 0f
        if (found == language) {
            // Only lock in the initial language early if it is overwhelmingly dominant (avoids locking on a borrowed word).
            if (final || (!fast && pCurrent >= 0.90f)) release()
            return false
        }
        val close = packs.languageDetector.areClose(language, found)
        val pairwise = if (pBest + pCurrent > 0f) pBest / (pBest + pCurrent) else 0f
        val confident = final || when {
            fast -> if (close) pairwise >= 0.90f && pBest >= 0.80f else pCurrent <= 0.10f && pairwise >= 0.90f
            else -> if (close) pairwise >= 0.85f && pBest >= 0.70f else pCurrent <= 0.18f && pairwise >= 0.82f
        }
        if (!confident) return false
        switch(found, finishing = false)
        release()
        return true
    }

    /** End-of-recording decision for short utterances: uses pairwise share vs usual language so 3-language splits don't force English. */
    private fun decideFinal(): Boolean {
        val speech = transcriber.speech
        val scores = packs.languageDetector.scores(speech.data, speech.size, codes)
        val best = scores.maxByOrNull { it.value } ?: return false.also { release() }
        val found = best.key
        val usual = languages.first().first
        val pFound = best.value
        val pUsual = scores[usual] ?: 0f
        val vsUsual = if (pFound + pUsual > 0f) pFound / (pFound + pUsual) else 0f
        val code = when {
            found == usual -> usual
            transcriber.speechFrames < 15 && vsUsual < 0.65f -> usual
            transcriber.speechFrames < QUICK && vsUsual < 0.58f -> usual
            else -> found
        }
        if (code == language) {
            if (found != code) doubt = found else release()
            undecided = false
            return false
        }
        switch(code, finishing = true)
        release()
        return true
    }

    /** Starts over in another language with all that was recorded. */
    private fun switch(code: String, finishing: Boolean) {
        val decidedSpeech = transcriber.speechFrames
        transcriber.close()
        transcriber = transcriber(code, live && !finishing)
        transcriber.push(held, heldSize, catchUp = finishing)
        if (decidedSpeech >= FAST) transcriber.markToldUpToSpeech()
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

    private fun tell(speech: FloatArray, n: Int, current: String): String? {
        val scores = packs.languageDetector.scores(speech, n, codes)
        return chooseSwitch(scores, current) { a, b -> packs.languageDetector.areClose(a, b) }
    }

    override fun close() = transcriber.close()

    private fun besides(speech: FloatArray, n: Int, code: String): String? =
        packs.languageDetector.detect(speech, n, codes - code)?.first

    internal companion object {
        const val FAST = 25  // frames: 1.0 s of speech
        const val QUICK = 38 // frames: 1.5 s of speech
        const val SURE = 75  // frames: 3.0 s

        /**
         * Decides whether a stretch of speech confirms [current] or clearly belongs to another language.
         * Uses pairwise confidence against [current] so probability splits between two other close languages
         * (e.g. Hindi + Marathi vs English) still switch out of English cleanly while avoiding Hindi/Marathi flicker.
         */
        internal fun chooseSwitch(scores: Map<String, Float>, current: String, areClose: (String, String) -> Boolean): String? {
            val best = scores.maxByOrNull { it.value } ?: return null
            if (best.key == current) return current
            val pBest = best.value
            val pCurrent = scores[current] ?: 0f
            val pairwise = if (pBest + pCurrent > 0f) pBest / (pBest + pCurrent) else 0f
            val switch = if (areClose(current, best.key)) {
                pairwise >= 0.88f && pBest >= 0.72f
            } else {
                pCurrent <= 0.18f && pairwise >= 0.80f
            }
            return if (switch) best.key else null
        }
    }
}
