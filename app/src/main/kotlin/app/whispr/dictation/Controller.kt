package app.whispr.dictation

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import app.whispr.data.DictionaryWord
import app.whispr.data.HistoryDao
import app.whispr.data.HistoryEntry
import app.whispr.data.Settings
import app.whispr.data.SettingsStore
import app.whispr.packs.Catalog
import app.whispr.packs.PackStore
import app.whispr.packs.Translations
import app.whispr.refine.CustomWord
import app.whispr.refine.FieldKind
import app.whispr.refine.RefineOptions
import app.whispr.refine.Refiner
import app.whispr.speech.SpeechEngine
import app.whispr.speech.SpeechFailure
import app.whispr.speech.SpeechLanguage
import app.whispr.speech.SpeechListener
import app.whispr.speech.SpeechRequest
import app.whispr.speech.SpeechResult
import app.whispr.speech.Transcript
import app.whispr.speech.TranslationStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Where a dictation goes: the field that had the cursor when it began. */
interface TextTarget {
    val field: FieldKind
    /** The app asked keyboards not to learn from this field, so nothing of it is kept here either. */
    val private: Boolean
    suspend fun deliver(text: String): Delivery
}

/** Runs one dictation at a time from the first sound to the inserted text. Main thread only. */
class DictationController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SettingsStore,
    private val packs: PackStore,
    private val words: StateFlow<List<DictionaryWord>>,
    private val history: HistoryDao,
    private val engine: SpeechEngine,
    private val refiner: Refiner,
) {
    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    val state: StateFlow<DictationState> = _state
    val level = LevelMeter()

    /** The last measured dictation, for the performance page. */
    private val _last = MutableStateFlow<SpeechResult?>(null)
    val last: StateFlow<SpeechResult?> = _last

    private var target: TextTarget? = null
    private var recording: SpeechEngine.Recording? = null
    private var mic: Microphone? = null
    private val music = MusicPause(context)
    private var result: SpeechResult? = null
    private var refined = ""
    private var heardAt = 0L
    private var watch: Job? = null
    private var show: Job? = null
    private var delivery: Job? = null
    private var idle: Job? = null

    fun start(to: TextTarget) {
        if (_state.value.let { it is DictationState.Listening || it is DictationState.Processing }) return
        target = to
        val initialLang = request(settings.now)?.languages?.firstOrNull()?.code.orEmpty()
        send(Event.Start(SystemClock.elapsedRealtime(), initialLang))
    }

    fun stop() = send(Event.Stop)
    fun cancel() = send(Event.Cancel)

    /** A dictation is likely: have the model in memory by the time it starts. */
    fun getReady() {
        val r = request(settings.now) ?: return
        engine.warmUp(r)
        restIfIdle()
    }

    private fun send(e: Event) {
        val (s, effects) = Machine.next(_state.value, e)
        _state.value = s
        effects.forEach(::run)
    }

    private fun run(effect: Effect) {
        when (effect) {
            Effect.BEGIN -> begin()
            Effect.END_AUDIO -> {
                closeMic()
                recording?.finish()
            }
            Effect.DELIVER -> deliver()
            Effect.DISCARD -> {
                closeMic()
                delivery?.cancel()
                recording?.cancel()
                finished()
            }
            Effect.SHOW_BRIEFLY, Effect.SHOW_LONGER -> {
                finished()
                show = scope.launch {
                    delay(if (effect == Effect.SHOW_BRIEFLY) 900 else 2600)
                    send(Event.Shown)
                }
            }
        }
    }

    private fun begin() {
        show?.cancel()
        idle?.cancel()
        result = null
        val request = request(settings.now) ?: return send(Event.Failed(Trouble.NO_PACK))
        RecordingService.start(context)
        if (settings.now.pauseMusic) music.begin()
        level.reset()
        val r = engine.start(request, listener)
        recording = r
        val m = Microphone(context, { pcm, n -> r.write(pcm, n); level.feed(pcm, n) }) {
            when (it) {
                MicProblem.NO_PERMISSION -> send(Event.Failed(Trouble.NO_MIC_PERMISSION))
                MicProblem.BUSY -> send(Event.Failed(Trouble.MIC_BUSY))
                MicProblem.BLOCKED -> send(Event.Failed(Trouble.MIC_BLOCKED))
                MicProblem.LOST -> stop()
            }
        }
        mic = m
        if (!m.start()) return
        heardAt = SystemClock.elapsedRealtime()
        val began = heardAt
        watch = scope.launch {
            while (true) {
                delay(1000)
                val now = SystemClock.elapsedRealtime()
                if (now - began > LONGEST_MS || now - heardAt > FORGOTTEN_MS) return@launch stop()
            }
        }
    }

    private fun closeMic() {
        watch?.cancel()
        mic?.stop()
        mic = null
        music.end()
        level.reset()
    }

    private fun finished() {
        recording = null
        target = null
        restIfIdle()
    }

    /** Gives the model's memory back when nobody has dictated for a while. */
    private fun restIfIdle() {
        idle?.cancel()
        if (settings.now.stayReady) return
        idle = scope.launch {
            delay(REST_MS)
            engine.release()
        }
    }

    private val listener = object : SpeechListener {
        override fun onText(transcript: Transcript, language: String) {
            heardAt = SystemClock.elapsedRealtime()
            send(Event.Heard(transcript, language))
        }
        override fun onResult(result: SpeechResult) {
            this@DictationController.result = result
            _last.value = result
            send(Event.Result(result.text))
        }
        override fun onFailure(code: Int, message: String) = send(Event.Failed(when (code) {
            SpeechFailure.PACK_MISSING -> Trouble.NO_PACK
            SpeechFailure.PACK_UNUSABLE -> Trouble.PACK_DAMAGED
            else -> Trouble.ENGINE
        }))
    }

    data class Processed(val text: String, val missedTranslation: Boolean)

    private fun deliver() {
        val r = result ?: return
        val to = target ?: return
        delivery = scope.launch {
            val processed = process(r, to.field)
            if (processed.text.isEmpty()) return@launch send(Event.Delivered(Delivery.NOTHING_HEARD))
            val how = to.deliver(processed.text)
            send(Event.Delivered(if (processed.missedTranslation && how == Delivery.INSERTED) Delivery.NOT_TRANSLATED else how))
            if (settings.now.keepHistory && !to.private) remember(r, processed.text)
        }
    }

    /** Refines each spoken part in its language, translates when configured, and formats the target output. */
    suspend fun process(r: SpeechResult, field: FieldKind): Processed {
        val target = settings.now.translateTo
        var missed = false
        val outputs = ArrayList<String>(r.parts.size)
        for (p in r.parts) {
            if (needsTranslation(p.text, p.language, target)) {
                // Keep sentence punctuation intact while refining source text so neural MT gets well-formed sentences.
                val source = withContext(Dispatchers.Default) {
                    refiner.refineFully(p.text, options(p.language, FieldKind.TEXT).copy(punctuation = true))
                }
                if (source.isEmpty()) continue
                val translated = translate(source, p.language)
                val out = if (translated != null) {
                    withContext(Dispatchers.Default) { refiner.refineTranslated(translated, options(target, field)) }
                } else {
                    missed = true
                    withContext(Dispatchers.Default) { refiner.refineFully(p.text, options(p.language, field)) }
                }
                if (out.isNotEmpty()) outputs += out
            } else {
                val refineLang = if (target == "en" && !Catalog.sameSpeech(p.language, "en")) "en" else p.language
                val out = withContext(Dispatchers.Default) { refiner.refineFully(p.text, options(refineLang, field)) }
                if (out.isNotEmpty()) outputs += out
            }
        }
        return Processed(if (outputs.isEmpty()) "" else joined(outputs), missed)
    }

    /** [text] itself if no translation is wanted, null if it could not be made. */
    private suspend fun translate(text: String, from: String): String? {
        val target = settings.now.translateTo
        if (target.isEmpty()) return text
        val path = Translations.path(from, target) ?: return null
        if (path.isEmpty()) return text
        if (!path.all(packs::isReady)) return null
        val steps = path.map { TranslationStep(packs.file(it.model).path, packs.file(it.vocabulary).path) }
        return withTimeoutOrNull(TRANSLATION_MS) {
            suspendCancellableCoroutine { c ->
                c.invokeOnCancellation { engine.cancelTranslation() }
                engine.translate(text, steps) { c.resume(it?.takeIf(String::isNotBlank)) }
            }
        }
    }

    private suspend fun remember(r: SpeechResult, text: String) {
        val now = System.currentTimeMillis()
        history.add(HistoryEntry(at = now, text = text, heard = r.text, language = r.language, words = text.split(Regex("\\s+")).count { w -> w.any { it.isLetterOrDigit() } }, audioMs = r.audioMs, waitMs = r.finishMs))
        val days = settings.now.historyDays
        if (days > 0) history.deleteBefore(now - days * 86_400_000L)
    }

    fun options(language: String, field: FieldKind): RefineOptions {
        val s = settings.now
        return RefineOptions(language, s.profile, field, s.punctuation, s.removeFillers, s.fixCorrections, s.spokenCommands, words.value.map { CustomWord(it.written, it.spoken) })
    }

    /** Null if no chosen language is installed. */
    fun request(s: Settings, only: String? = null): SpeechRequest? {
        val ready = orderedLanguages(s.languages, s.translateTo, only).mapNotNull(Catalog::language).filter { packs.isReady(it.pack) }
        if (ready.isEmpty()) return null
        return SpeechRequest(ready.map { SpeechLanguage(it.code, packs.file(it.pack).path) }, words.value.map { it.written }, s.livePreview, economy())
    }

    private fun economy(): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val hot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        return hot || power.isPowerSaveMode
    }

    private companion object {
        const val LONGEST_MS = 10 * 60_000L
        /** Nothing new was understood for this long: the recording was probably forgotten. */
        const val FORGOTTEN_MS = 60_000L
        const val TRANSLATION_MS = 30_000L
        const val REST_MS = 2 * 60_000L
    }
}

private val NON_LATIN_LANGUAGES = setOf("hi", "mr", "ur", "ar", "fa", "ru", "uk")

/**
 * When translating into a target language (e.g. English), try the non-target spoken languages first so short
 * utterances and live previews start in the language being translated from, while still keeping the target available.
 */
internal fun orderedLanguages(languages: List<String>, translateTo: String, only: String? = null): List<String> {
    if (only != null) return listOf(only)
    if (translateTo.isEmpty() || languages.size <= 1) return languages
    val (same, other) = languages.partition { Catalog.sameSpeech(it, translateTo) }
    return other + same
}

/**
 * Whether [text] spoken in [from] actually needs translation to [to].
 * Mixed-script modes (e.g. Hindi/Marathi with English words kept in Latin) can produce pure-English segments;
 * skipping a non-Latin-to-English MT model on pure-Latin text avoids corrupting English words.
 */
internal fun needsTranslation(text: String, from: String, to: String): Boolean {
    if (to.isEmpty() || Catalog.sameSpeech(from, to)) return false
    if (to == "en" && from.substringBefore('-').lowercase() in NON_LATIN_LANGUAGES) {
        val hasNonLatin = text.any { ch ->
            (Character.isLetter(ch) || Character.isDigit(ch)) &&
                Character.UnicodeScript.of(ch.code).let { it != Character.UnicodeScript.LATIN && it != Character.UnicodeScript.COMMON }
        }
        if (!hasNonLatin) return false
    }
    return true
}

/** Parts one after the other, with a space where there is no line break. */
internal fun joined(parts: List<String>): String = parts.reduce { a, b -> if (a.last() == '\n' || b.first() == '\n') a + b else "$a $b" }
