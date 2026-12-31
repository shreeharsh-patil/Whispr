package app.whispr.speech

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Runs recognition in its own process, one recording at a time on one thread. */
class EngineService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var shelf: Shelf

    @Volatile private var job = 0      // number of the recording that may still report
    @Volatile private var hurry = false
    private var next = 0

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("engine", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        worker = Handler(thread.looper)
        shelf = Shelf()
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        stopCurrent()
        worker.post { shelf.clear() }
        thread.quitSafely()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION") // still the only levels sent to a process before Android 14
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND) worker.post { shelf.clear() }
    }

    private fun stopCurrent() {
        synchronized(this) { job = 0 }
        shelf.cancel(true)
    }

    private val binder = object : IEngine.Stub() {
        override fun start(request: EngineRequest, audio: ParcelFileDescriptor, listener: IEngineListener) {
            stopCurrent()
            hurry = false
            val id = synchronized(this@EngineService) { (++next).also { job = it } }
            worker.post { run(id, request, audio, listener) }
        }

        override fun hurry() { hurry = true }
        override fun cancel() = stopCurrent()
        override fun warmUp(request: EngineRequest) {
            worker.post {
                try {
                    shelf.prepare(request)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "warm-up failed: ${e.message}")
                }
            }
        }
        override fun translate(text: String, models: Array<String>, vocabularies: Array<String>, listener: ITranslationListener) {
            stopCurrent()
            val id = synchronized(this@EngineService) { (++next).also { job = it } }
            worker.post { translate(id, text, models.zip(vocabularies), listener) }
        }
        override fun unload() { worker.post { shelf.clear() } }
    }

    private fun run(id: Int, request: EngineRequest, audio: ParcelFileDescriptor, listener: IEngineListener) {
        try {
            audio.use { recognise(id, request, it, listener) }
        } catch (_: RemoteException) {
            Log.i(TAG, "the app went away")
        } catch (e: MissingPack) {
            fail(id, listener, SpeechFailure.PACK_MISSING, e)
        } catch (e: EngineException) {
            fail(id, listener, SpeechFailure.PACK_UNUSABLE, e)
        } catch (e: IOException) {
            fail(id, listener, SpeechFailure.AUDIO_LOST, e)
        } catch (e: OutOfMemoryError) {
            shelf.clear()
            fail(id, listener, SpeechFailure.OUT_OF_MEMORY, e)
        }
    }

    private fun fail(id: Int, listener: IEngineListener, code: Int, e: Throwable) {
        Log.w(TAG, "recognition failed", e)
        if (job == id) try { listener.onFailure(code, e.message.orEmpty()) } catch (_: RemoteException) {}
    }

    private fun recognise(id: Int, request: EngineRequest, audio: ParcelFileDescriptor, listener: IEngineListener) {
        if (job != id) return
        shelf.cancel(false)
        val t0 = SystemClock.elapsedRealtime()
        shelf.prepare(request)
        val loadMs = SystemClock.elapsedRealtime() - t0
        val languages = request.languages.zip(request.packs)
        var samples = 0L
        var busy = 0L
        var peak = 0f
        Dictation(shelf, languages, request.live && !request.economy, if (request.economy) 1 else 4, cancelled = { job != id }).use { d ->
            val bytes = ByteArray(CHUNK * 2)
            val pcm = FloatArray(CHUNK)
            FileInputStream(audio.fileDescriptor).use { input ->
                while (job == id) {
                    val n = input.readChunk(bytes) / 2
                    if (n == 0) break
                    for (i in 0 until n) pcm[i] = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)) / 32768f
                    val t = SystemClock.elapsedRealtime()
                    val changed = d.push(pcm, n, hurry)
                    busy += SystemClock.elapsedRealtime() - t
                    samples += n
                    for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(pcm[i]))
                    if (changed && job == id) d.transcript.let { listener.onText(it.committed, it.provisional, d.language) }
                }
            }
            if (job != id) return
            val t = SystemClock.elapsedRealtime()
            val text = d.finish().text
            val finish = SystemClock.elapsedRealtime() - t
            // numbers only: what was said never goes to the log
            Log.i(TAG, "heard ${samples / 16} ms, peak %.3f, speech ${d.speechFrames * 40} ms, ${d.language}, ${text.length} letters, load $loadMs ms, busy ${busy + finish} ms".format(peak))
            if (job != id) return
            listener.onResult(EngineResult().also {
                it.text = text
                it.partTexts = d.parts.map { p -> p.text }.toTypedArray()
                it.partLanguages = d.parts.map { p -> p.language }.toTypedArray()
                it.language = d.language
                it.audioMs = (samples * 1000 / Transcriber.SAMPLE_RATE).toInt()
                it.finishMs = finish.toInt()
                it.busyMs = (busy + finish).toInt()
                it.loadMs = loadMs.toInt()
            })
        }
    }

    private fun translate(id: Int, text: String, steps: List<Pair<String, String>>, listener: ITranslationListener) {
        if (job != id) return
        shelf.cancel(false)
        fun runOnce(): String? = steps.fold(text as String?) { t, (model, vocabulary) ->
            if (t == null || job != id) null else shelf.translation(model, vocabulary).translate(t)
        }
        val done = try {
            runOnce()
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "translation ran out of memory, clearing cache and retrying", e)
            shelf.clear()
            if (job != id) null else try {
                runOnce()
            } catch (e2: Throwable) {
                Log.w(TAG, "translation retry failed", e2)
                if (e2 is OutOfMemoryError) shelf.clear()
                null
            }
        } catch (e: RuntimeException) { // a file is missing or damaged
            Log.w(TAG, "translation failed", e)
            null
        } catch (e: IOException) {
            Log.w(TAG, "translation failed", e)
            null
        }
        if (job == id) try { listener.onTranslated(done) } catch (_: RemoteException) {}
    }

    /** Fills [b] unless the stream ends first. */
    private fun FileInputStream.readChunk(b: ByteArray): Int {
        var n = 0
        while (n < b.size) {
            val k = read(b, n, b.size - n)
            if (k < 0) break
            n += k
        }
        return n
    }

    private class MissingPack(path: String) : RuntimeException("no language pack at $path")

    /** The loaded models. Worker thread only, except [cancel]. */
    private inner class Shelf : Packs {
        private val loaded = LinkedHashMap<String, SpeechModel>()
        private var vad: VoiceDetector? = null
        private var lid: LanguageDetector? = null
        private val translations = LinkedHashMap<String, TranslationModel>()
        private var phrases = emptyList<String>()
        private var stopped = false // guarded by `loaded`, as [cancel] comes from other threads
        private val automata = HashMap<Pair<SpeechModel, Int>, HotWords?>()

        fun prepare(request: EngineRequest) {
            val words = request.hotWords.toList()
            if (words != phrases) {
                phrases = words
                automata.clear()
            }
            voiceDetector
            val wanted = request.packs.distinct()
            // more than two packs at once costs more memory than a reload costs time
            for (old in loaded.keys.filter { it !in wanted }) if (loaded.size > 1 || wanted.size > 1) drop(old)
            for (path in wanted.take(2)) model(path)
            if (request.languages.size > 1) languageDetector
        }

        override fun model(path: String): SpeechModel = loaded[path] ?: run {
            val file = File(path)
            if (!file.isFile) throw MissingPack(path)
            while (loaded.size >= 2) drop(loaded.keys.first())
            SpeechModel(file, THREADS).also { synchronized(loaded) { loaded[path] = it; it.cancel(stopped) } }
        }

        private fun drop(path: String) {
            val m = synchronized(loaded) { loaded.remove(path) } ?: return
            automata.keys.removeAll { it.first === m }
            m.close()
        }

        fun translation(model: String, vocabulary: String): TranslationModel = synchronized(loaded) { translations[model] } ?: run {
            // two: Hindi to Marathi goes through English, and loading both anew for every part of a text takes longer than the work
            while (translations.size >= 2) synchronized(loaded) { translations.remove(translations.keys.first()) }?.close()
            TranslationModel(File(model), File(vocabulary), THREADS).also { synchronized(loaded) { translations[model] = it; it.cancel(stopped) } }
        }

        override fun hotWords(model: SpeechModel, lang: Int): HotWords? =
            automata.getOrPut(model to lang) { HotWords.build(phrases, model.pieces, model.ids(lang)) }

        override val voiceDetector get() = vad ?: VoiceDetector(asset("silero_vad.onnx")).also { vad = it }
        override val languageDetector get() = lid ?: LanguageDetector(asset("tinylid.bin"), THREADS).also { lid = it }

        fun cancel(on: Boolean) = synchronized(loaded) {
            stopped = on
            loaded.values.forEach { it.cancel(on) }
            translations.values.forEach { it.cancel(on) }
        }

        fun clear() {
            loaded.keys.toList().forEach(::drop)
            synchronized(loaded) { translations.values.toList().also { translations.clear() } }.forEach { it.close() }
            vad?.close()
            vad = null
            lid?.close()
            lid = null
        }

        private fun asset(name: String) = assets.open(name).use { it.readBytes() }
    }

    internal companion object {
        private const val TAG = "WhisprEngine"
        private const val CHUNK = 2560 // 160 ms

        /** The fast cores and two of the slower ones: the work is handed out in small pieces, so they do not hold it up. */
        val THREADS: Int by lazy {
            val speeds = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { cpu ->
                runCatching { File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
            }
            val slowest = speeds.minOrNull() ?: 0
            val fast = speeds.count { it > slowest }
            (if (fast == 0) speeds.size / 2 else if (fast < 4) fast + 2 else fast).coerceIn(2, 4)
        }
    }
}
