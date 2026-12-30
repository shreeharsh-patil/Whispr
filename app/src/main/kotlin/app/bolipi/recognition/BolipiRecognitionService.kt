package app.bolipi.recognition

import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import app.bolipi.dictation.MicProblem
import app.bolipi.dictation.Microphone
import app.bolipi.graph
import app.bolipi.packs.Catalog
import app.bolipi.packs.Language
import app.bolipi.refine.FieldKind
import app.bolipi.refine.Refiner
import app.bolipi.speech.SpeechEngine
import app.bolipi.speech.SpeechFailure
import app.bolipi.speech.SpeechListener
import app.bolipi.speech.SpeechResult
import app.bolipi.speech.Transcript
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.log10
import kotlin.math.sqrt

/** Android's own speech interface, for apps and keyboards that let the user choose the recogniser. */
class BolipiRecognitionService : RecognitionService() {
    private val scope = MainScope()
    private var mic: Microphone? = null
    private var recording: SpeechEngine.Recording? = null
    private var wait: Job? = null
    @Volatile private var loudness = 0f

    override fun onDestroy() {
        end()
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartListening(intent: Intent, callback: Callback) {
        end()
        val language = language(intent)
        val request = graph.controller.request(graph.settings.now, language?.code)
        if (request == null || (language == null && intent.hasExtra(RecognizerIntent.EXTRA_LANGUAGE))) {
            return callback.tell { error(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE else SpeechRecognizer.ERROR_CLIENT) }
        }
        val partial = intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        val silence = intent.getIntExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800).coerceIn(500, 10_000)
        var begun = false
        var changed = System.nanoTime()
        var text = ""

        val r = graph.engine.start(request, object : SpeechListener {
            override fun onText(transcript: Transcript, language: String) {
                if (transcript.text == text) return
                text = transcript.text
                changed = System.nanoTime()
                callback.tell {
                    if (!begun) beginningOfSpeech()
                    begun = true
                    if (partial) partialResults(bundle(text))
                }
            }

            override fun onResult(result: SpeechResult) {
                recording = null
                end()
                scope.launch {
                    val clean = result.parts.map { Refiner().refineFully(it.text, graph.controller.options(it.language, FieldKind.SINGLE_LINE)) }.filter { it.isNotEmpty() }.joinToString(" ")
                    callback.tell { if (clean.isEmpty()) error(SpeechRecognizer.ERROR_NO_MATCH) else results(bundle(clean)) }
                }
            }

            override fun onFailure(code: Int, message: String) {
                recording = null
                end()
                callback.tell { error(if (code == SpeechFailure.AUDIO_LOST) SpeechRecognizer.ERROR_AUDIO else SpeechRecognizer.ERROR_CLIENT) }
            }
        })
        recording = r
        // the calling app is the one that listens, so its permission counts and is what the privacy page shows
        val context: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) createContext(ContextParams.Builder().setNextAttributionSource(callback.callingAttributionSource).build()) else this
        val m = Microphone(context, { pcm, n -> r.write(pcm, n); loudness = decibels(pcm, n) }) { p ->
            if (p == MicProblem.LOST) return@Microphone onStopListening(callback)
            end()
            callback.tell { error(when (p) { MicProblem.NO_PERMISSION -> SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS; else -> SpeechRecognizer.ERROR_AUDIO }) }
        }
        mic = m
        if (!m.start()) return
        callback.tell { readyForSpeech(Bundle()) }
        wait = scope.launch {
            while (true) {
                delay(100)
                callback.tell { rmsChanged(loudness) }
                val quiet = (System.nanoTime() - changed) / 1_000_000
                if (text.isEmpty() && quiet > NO_SPEECH_MS) {
                    end()
                    callback.tell { error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }
                    break
                }
                if (text.isNotEmpty() && quiet > silence) {
                    onStopListening(callback)
                    break
                }
            }
        }
    }

    override fun onStopListening(callback: Callback) {
        val r = recording ?: return
        if (mic == null) return
        closeMic()
        callback.tell { endOfSpeech() }
        r.finish()
    }

    override fun onCancel(callback: Callback) = end()

    private fun closeMic() {
        wait?.cancel()
        wait = null
        mic?.stop()
        mic = null
    }

    private fun end() {
        closeMic()
        recording?.cancel()
        recording = null
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCheckRecognitionSupport(recognizerIntent: Intent, supportCallback: SupportCallback) {
        val (here, not) = Catalog.languages.filter { '-' !in it.code }.partition { graph.packs.isReady(it.pack) }
        val b = RecognitionSupport.Builder()
        here.forEach { b.addInstalledOnDeviceLanguage(it.code) }
        not.forEach { b.addSupportedOnDeviceLanguage(it.code) }
        supportCallback.onSupportResult(b.build())
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onTriggerModelDownload(recognizerIntent: Intent) { language(recognizerIntent)?.let { graph.packs.fetch(it.pack) } }

    /** "en-IN" is English. The user's own spelling of a language wins ("hi-Deva"). Null: not said, or not known. */
    private fun language(intent: Intent): Language? {
        val base = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)?.replace('_', '-')?.substringBefore('-')?.lowercase() ?: return null
        return Catalog.language(graph.settings.now.languages.firstOrNull { it.substringBefore('-') == base } ?: base)
    }

    private fun bundle(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }

    private fun Callback.tell(block: Callback.() -> Unit) = try { block() } catch (_: RemoteException) { end() }

    private fun decibels(pcm: ShortArray, n: Int): Float {
        var sum = 1.0
        for (i in 0 until n) sum += pcm[i].toDouble() * pcm[i]
        return (20 * log10(sqrt(sum / maxOf(n, 1))) - 30).toFloat().coerceIn(-2f, 10f)
    }

    private companion object { const val NO_SPEECH_MS = 7000L }
}
