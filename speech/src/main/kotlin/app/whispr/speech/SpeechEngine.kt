package app.whispr.speech

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

object SpeechFailure {
    const val PACK_MISSING = 1
    const val PACK_UNUSABLE = 2
    const val AUDIO_LOST = 3
    const val OUT_OF_MEMORY = 4
    /** The engine process died twice over the same recording. */
    const val ENGINE_DIED = 5
}

/** A language to listen for and the pack file that has it. */
data class SpeechLanguage(val code: String, val pack: String)

data class SpeechRequest(
    /** The first is the likeliest. */
    val languages: List<SpeechLanguage>,
    val hotWords: List<String> = emptyList(),
    val live: Boolean = true,
    val economy: Boolean = false,
)

/** [language] is the one most was said in; [parts] are cut where it changed. */
data class SpeechResult(val text: String, val parts: List<SpeechPart>, val language: String, val audioMs: Int, val finishMs: Int, val busyMs: Int, val loadMs: Int)

/** The files of one direction of translation. */
data class TranslationStep(val model: String, val vocabulary: String)

/** All on the main thread. After [onResult] or [onFailure] nothing more comes. */
interface SpeechListener {
    fun onText(transcript: Transcript, language: String)
    fun onResult(result: SpeechResult)
    fun onFailure(code: Int, message: String)
}

/** The app's side of [EngineService]. Main thread only, except [Recording.write]. */
class SpeechEngine(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var engine: IEngine? = null
    private var bound = false
    private val waiting = ArrayList<(IEngine) -> Unit>()
    private var current: Recording? = null

    /** Starts recognising at once; audio may be written before the engine is up. */
    fun start(request: SpeechRequest, listener: SpeechListener): Recording {
        require(request.languages.isNotEmpty())
        current?.cancel()
        return Recording(request, listener).also {
            current = it
            it.connect()
        }
    }

    /** Loads what [request] needs, so that the first words appear sooner. */
    fun warmUp(request: SpeechRequest) {
        if (request.languages.isNotEmpty()) withEngine { it.warmUp(request.parcel()) }
    }

    private class PendingTranslation(val text: String, val steps: List<TranslationStep>, val onDone: (String?) -> Unit, var attempt: Int = 0)
    private var translation: PendingTranslation? = null

    /** Translates through all [steps]; null if that failed. Starting a recording gives up on it. */
    fun translate(text: String, steps: List<TranslationStep>, onDone: (String?) -> Unit) {
        val pending = PendingTranslation(text, steps, onDone)
        translation = pending
        startTranslation(pending)
    }

    private fun startTranslation(pending: PendingTranslation) {
        val id = ++pending.attempt
        withEngine { e ->
            if (translation !== pending || pending.attempt != id) return@withEngine
            e.translate(
                pending.text,
                pending.steps.map { it.model }.toTypedArray(),
                pending.steps.map { it.vocabulary }.toTypedArray(),
                object : ITranslationListener.Stub() {
                    override fun onTranslated(text: String?) { main.post { if (translation === pending && pending.attempt == id) translated(text) } }
                },
            )
        }
    }

    fun cancelTranslation() {
        if (translation == null) return
        translation = null
        engine?.let { e -> call(e) { it.cancel() } }
    }

    private fun translated(text: String?) {
        val done = translation?.onDone ?: return
        translation = null
        done(text)
    }

    /** Frees the engine's memory (its whole process, if nothing is being recognised). */
    fun release() {
        if (current != null || translation != null || !bound) return
        try { engine?.unload() } catch (_: RemoteException) {}
        waiting.clear()
        app.unbindService(connection)
        bound = false
        engine = null
    }

    private fun withEngine(block: (IEngine) -> Unit) {
        val e = engine
        if (e != null) return call(e, block)
        waiting += block
        if (!bound) {
            bound = true
            app.bindService(Intent(app, EngineService::class.java), connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        }
    }

    private fun call(e: IEngine, block: (IEngine) -> Unit) {
        try { block(e) } catch (_: RemoteException) {} // onServiceDisconnected follows
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val e = IEngine.Stub.asInterface(service)
            engine = e
            val todo = waiting.toList()
            waiting.clear()
            todo.forEach { call(e, it) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            engine = null // Android restarts the service and connects again
            current?.engineDied()
            val pending = translation
            if (pending != null) {
                if (pending.attempt >= 2) translated(null) else startTranslation(pending)
            }
        }
    }

    inner class Recording internal constructor(private val request: SpeechRequest, private val listener: SpeechListener) {
        private val tape = Tape()
        private var attempt = 0
        private var open = true

        /** Adds 16 kHz mono samples. From the recording thread; never waits for the engine. */
        fun write(pcm: ShortArray, n: Int) = tape.write(pcm, n)

        /** No more audio: the result follows. */
        fun finish() {
            tape.end()
            engine?.let { e -> call(e) { it.hurry() } }
        }

        fun cancel() {
            if (!close()) return
            engine?.let { e -> call(e) { it.cancel() } }
        }

        private fun close(): Boolean {
            if (!open) return false
            open = false
            tape.discard()
            if (current === this) current = null
            return true
        }

        internal fun connect() {
            val id = ++attempt
            withEngine { e ->
                if (!open || id != attempt) return@withEngine
                val (read, write) = ParcelFileDescriptor.createPipe()
                read.use { e.start(request.parcel(), it, Callback(id)) }
                if (tape.ended) e.hurry()
                thread(name = "speech-feed") {
                    try {
                        FileOutputStream(write.fileDescriptor).use { out -> tape.play { b, n -> out.write(b, 0, n) } }
                    } catch (_: IOException) {
                        // the engine stopped reading: it reports why, or its death is noticed
                    } finally {
                        try { write.close() } catch (_: IOException) {}
                    }
                }
            }
        }

        internal fun engineDied() {
            if (!open) return
            if (attempt >= 2) fail(SpeechFailure.ENGINE_DIED, "the speech engine stopped unexpectedly") else connect()
        }

        private fun fail(code: Int, message: String) {
            if (close()) listener.onFailure(code, message)
        }

        private inner class Callback(private val id: Int) : IEngineListener.Stub() {
            private fun post(block: () -> Unit) { main.post { if (open && id == attempt) block() } }
            override fun onText(committed: String, provisional: String, language: String) =
                post { listener.onText(Transcript(committed, provisional), language) }
            override fun onFailure(code: Int, message: String) = post { fail(code, message) }
            override fun onResult(r: EngineResult) = post {
                if (close()) listener.onResult(r.partLanguages.zip(r.partTexts, ::SpeechPart).let { parts -> SpeechResult(r.text, parts, parts.maxByOrNull { it.text.length }?.language ?: r.language, r.audioMs, r.finishMs, r.busyMs, r.loadMs) })
            }
        }
    }

    private fun SpeechRequest.parcel() = EngineRequest().also { r ->
        r.languages = languages.map { it.code }.toTypedArray()
        r.packs = languages.map { it.pack }.toTypedArray()
        r.hotWords = hotWords.toTypedArray()
        r.live = live
        r.economy = economy
    }
}

/** The recording so far, in memory only, kept until the result is there so that it can be played to a second engine. */
internal class Tape {
    private val lock = ReentrantLock()
    private val more = lock.newCondition()
    private val blocks = ArrayList<ByteArray>()
    private var size = 0
    var ended = false
        private set
    private var discarded = false

    fun write(pcm: ShortArray, n: Int) = lock.withLock {
        if (ended) return@withLock
        for (i in 0 until n) {
            if (size == blocks.size * BLOCK) blocks += ByteArray(BLOCK)
            val b = blocks[size / BLOCK]
            val at = size % BLOCK
            b[at] = pcm[i].toByte()
            b[at + 1] = (pcm[i].toInt() shr 8).toByte()
            size += 2
        }
        more.signalAll()
    }

    fun end() = lock.withLock {
        ended = true
        more.signalAll()
    }

    fun discard() = lock.withLock {
        ended = true
        discarded = true
        blocks.clear()
        size = 0
        more.signalAll()
    }

    /** Hands everything from the start to [out], waiting for more until [end]. */
    fun play(out: (ByteArray, Int) -> Unit) {
        val copy = ByteArray(8192)
        var at = 0
        while (true) {
            val n = lock.withLock {
                while (!discarded && !ended && at == size) more.await()
                if (discarded || at == size) return
                minOf(copy.size, size - at, BLOCK - at % BLOCK).also { blocks[at / BLOCK].copyInto(copy, 0, at % BLOCK, at % BLOCK + it) }
            }
            out(copy, n)
            at += n
        }
    }

    private companion object {
        const val BLOCK = 32_000 // 1 s
    }
}
