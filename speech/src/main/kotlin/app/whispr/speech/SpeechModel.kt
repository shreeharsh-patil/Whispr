package app.whispr.speech

import java.io.Closeable
import java.io.File

/** A loaded language pack. Everything except [cancel] must be called from one thread at a time. */
internal class SpeechModel(file: File, threads: Int) : Closeable {
    private var handle = Native.asrLoad(file.path.toByteArray(), threads)

    val pieces: List<String> = String(Native.asrPieces(handle), Charsets.UTF_8).split('\u0000').dropLast(1)
    val languages: List<LangInfo> = (0 until Native.asrLangCount(handle)).map { k ->
        LangInfo(
            code = text("lang.$k") ?: "",
            fullStop = text("lang.$k.full_stop")?.firstOrNull() ?: '.',
            quotes = text("lang.$k.quotes")?.takeIf { it.length >= 2 }?.let { it[0] to it[1] },
            ends = text("lang.$k.ends").orEmpty(),
            trim = text("lang.$k.trim").orEmpty(),
        )
    }
    val hasEndOfTurn = Native.asrHasHead(handle)

    /** Speech starts above the first probability and ends at or below the second. */
    val vadOn = text("vad_on")?.toFloatOrNull() ?: 0.5f
    val vadOff = text("vad_off")?.toFloatOrNull() ?: if (text("vad_on") != null) vadOn * 0.7f else 0.35f

    private fun text(key: String) = Native.asrText(handle, key)?.toString(Charsets.UTF_8)

    fun language(code: String): Int = languages.indexOfFirst { it.code.equals(code, ignoreCase = true) }

    /** Vocabulary ids the language may write, ascending. */
    fun ids(lang: Int): IntArray = Native.asrLangIds(handle, lang)

    /** Runs the encoder over a finished stretch of audio and keeps its output for [search] and [finished]. */
    fun encode(pcm: FloatArray, n: Int, lang: Int): Int = Native.asrEncode(handle, pcm, n, lang)

    /** [quiet]: how much likelier (in nats) than any words it must be that nothing was said for the answer to be empty. */
    fun search(beam: Int, hotWords: HotWords?, quiet: Float = 0f): List<Token> =
        tokens(Native.asrSearch(handle, beam, hotWords?.nodes, hotWords?.scores, hotWords?.edges, quiet))

    /** How sure the model is that the speaker had finished at the end of the encoded audio, or null if it cannot say. */
    fun finished(): Float? = Native.asrHead(handle).takeIf { it >= 0 }

    /** From any thread: a running [encode] or [search] returns early with nothing. */
    fun cancel(on: Boolean) = synchronized(this) { if (handle != 0L) Native.asrCancel(handle, on) }

    fun stream(lang: Int) = LiveStream(Native.streamNew(handle, lang))

    override fun close() = synchronized(this) {
        Native.asrFree(handle)
        handle = 0
    }

    /** Low-latency recognition of audio as it arrives. Must be closed before its model. */
    class LiveStream internal constructor(private var handle: Long) : Closeable {
        fun accept(pcm: FloatArray, off: Int, n: Int): List<Token> = tokens(Native.streamAccept(handle, pcm, off, n))
        override fun close() {
            if (handle != 0L) Native.streamFree(handle)
            handle = 0
        }
    }

    private companion object {
        fun tokens(raw: IntArray) = List(raw.size / 3) { Token(raw[it * 3], raw[it * 3 + 1]) }
    }
}

/** Silero voice activity detection. */
internal class VoiceDetector(onnx: ByteArray) : Closeable {
    private var handle = Native.vadLoad(onnx)
    fun session() = Session(handle)
    override fun close() {
        if (handle != 0L) Native.vadFree(handle)
        handle = 0
    }

    class Session internal constructor(private val vad: Long) : Closeable {
        private var state = Native.vadStateNew()
        /** Speech probability of the next [CHUNK] samples. */
        fun probability(pcm: FloatArray, off: Int): Float = Native.vadChunk(vad, state, pcm, off)
        override fun close() {
            if (state != 0L) Native.vadStateFree(state)
            state = 0
        }
    }

    companion object {
        const val CHUNK = 512
    }
}
