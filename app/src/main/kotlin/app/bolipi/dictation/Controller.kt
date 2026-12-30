package app.bolipi.dictation

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import app.bolipi.data.DictionaryWord
import app.bolipi.data.HistoryDao
import app.bolipi.data.HistoryEntry
import app.bolipi.data.Settings
import app.bolipi.data.SettingsStore
import app.bolipi.packs.Catalog
import app.bolipi.packs.PackStore
import app.bolipi.packs.Translations
import app.bolipi.refine.CustomWord
import app.bolipi.refine.FieldKind
import app.bolipi.refine.RefineOptions
import app.bolipi.refine.Refiner
import app.bolipi.speech.SpeechEngine
import app.bolipi.speech.SpeechFailure
import app.bolipi.speech.SpeechLanguage
import app.bolipi.speech.SpeechListener
import app.bolipi.speech.SpeechRequest
import app.bolipi.speech.SpeechResult
import app.bolipi.speech.Transcript
import app.bolipi.speech.TranslationStep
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
        send(Event.Start(SystemClock.elapsedRealtime()))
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

    private fun deliver() {
        val r = result ?: return
        val to = target ?: return
        delivery = scope.launch {
            // each language has its own rules, and its own way to the one that is wanted
            val parts = withContext(Dispatchers.Default) {
                r.parts.map { it.copy(text = refiner.refineFully(it.text, options(it.language, to.field))) }.filter { it.text.isNotEmpty() }
            }
            if (parts.isEmpty()) return@launch send(Event.Delivered(Delivery.NOTHING_HEARD))
            var missed = false
            val final = joined(parts.map { p -> translate(p.text, p.language) ?: p.text.also { missed = true } })
            val how = to.deliver(final)
            send(Event.Delivered(if (missed && how == Delivery.INSERTED) Delivery.NOT_TRANSLATED else how))
            if (settings.now.keepHistory && !to.private) remember(r, final)
        }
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
        val ready = (if (only != null) listOf(only) else s.languages).mapNotNull(Catalog::language).filter { packs.isReady(it.pack) }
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

/** Parts one after the other, with a space where there is no line break. */
internal fun joined(parts: List<String>): String = parts.reduce { a, b -> if (a.last() == '\n' || b.first() == '\n') a + b else "$a $b" }
