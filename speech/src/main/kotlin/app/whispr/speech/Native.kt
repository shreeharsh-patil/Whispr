package app.whispr.speech

/** The engine refused a file or an argument; the message says why. */
class EngineException(message: String) : RuntimeException(message)

/** Entry points of the C engine (src/main/cpp/jni.c). Handles are native pointers: use the classes around them. */
internal object Native {
    init {
        System.loadLibrary("whispr_engine")
    }

    @JvmStatic external fun asrLoad(path: ByteArray, threads: Int): Long
    @JvmStatic external fun asrFree(model: Long)
    @JvmStatic external fun asrCancel(model: Long, on: Boolean)
    @JvmStatic external fun asrLangCount(model: Long): Int
    @JvmStatic external fun asrChunkMs(model: Long): Int
    @JvmStatic external fun asrHasHead(model: Long): Boolean
    @JvmStatic external fun asrText(model: Long, key: String): ByteArray?
    @JvmStatic external fun asrPieces(model: Long): ByteArray
    @JvmStatic external fun asrLangIds(model: Long, lang: Int): IntArray
    @JvmStatic external fun asrEncode(model: Long, pcm: FloatArray, n: Int, lang: Int): Int
    @JvmStatic external fun asrSearch(model: Long, beam: Int, nodes: IntArray?, scores: FloatArray?, edges: IntArray?, quiet: Float): IntArray
    @JvmStatic external fun asrHead(model: Long): Float

    @JvmStatic external fun streamNew(model: Long, lang: Int): Long
    @JvmStatic external fun streamAccept(stream: Long, pcm: FloatArray, off: Int, n: Int): IntArray
    @JvmStatic external fun streamFree(stream: Long)

    @JvmStatic external fun vadLoad(onnx: ByteArray): Long
    @JvmStatic external fun vadFree(vad: Long)
    @JvmStatic external fun vadStateNew(): Long
    @JvmStatic external fun vadStateFree(state: Long)
    @JvmStatic external fun vadChunk(vad: Long, state: Long, pcm: FloatArray, off: Int): Float

    @JvmStatic external fun lidLoad(model: ByteArray, threads: Int): Long
    @JvmStatic external fun lidFree(lid: Long)
    @JvmStatic external fun lidLanguages(lid: Long): ByteArray
    @JvmStatic external fun lidPredict(lid: Long, pcm: FloatArray, n: Int): FloatArray

    @JvmStatic external fun mtLoad(path: ByteArray, threads: Int): Long
    @JvmStatic external fun mtFree(model: Long)
    @JvmStatic external fun mtCancel(model: Long, on: Boolean)
    @JvmStatic external fun mtVocab(model: Long): Int
    @JvmStatic external fun mtTranslate(model: Long, ids: IntArray, reserved: Int, max: Int): IntArray?

    @JvmStatic external fun kernelName(): String
}
