package app.whispr.speech

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A SentencePiece unigram vocabulary (.spm): cuts text into the pieces a translation model knows and back. */
internal class Vocabulary(file: ByteArray) {
    private val pieces = ArrayList<String>()
    private val scores = ArrayList<Float>()
    private val ids = HashMap<String, Int>()
    private val byteIds = IntArray(256) { -1 }
    private val bytes = HashMap<Int, Byte>()
    private var longest = 1
    private var lowest = 0f
    private var normalizer: Normalizer? = null

    /** Ids from 1 to this one are marks that never stand for text. */
    val reserved: Int
    val size get() = pieces.size

    init {
        var marks = 0
        Fields(file).forEach { field, data ->
            when (field) {
                1 -> {
                    var text = ""
                    var score = 0f
                    var type = NORMAL
                    Fields(data).forEach({ f, v -> if (f == 3) type = v.toInt() }, { f, v -> if (f == 2) score = v }) { f, v -> if (f == 1) text = String(v, Charsets.UTF_8) }
                    val id = pieces.size
                    pieces += text
                    scores += score
                    when (type) {
                        NORMAL -> {
                            ids[text] = id
                            longest = maxOf(longest, text.length)
                            lowest = minOf(lowest, score)
                        }
                        BYTE -> text.substring(3, 5).toInt(16).let { byteIds[it] = id; bytes[id] = it.toByte() }
                        else -> if (id == marks) marks++
                    }
                }
                3 -> Fields(data).forEach { f, v -> if (f == 2 && v.size > 4) normalizer = Normalizer(v) }
            }
        }
        reserved = marks
        if (pieces.isEmpty() || pieces[0] != "</s>") throw EngineException("unsupported translation vocabulary")
    }

    /** The ids of [text], without the end mark. */
    fun encode(text: String): IntArray {
        val clean = (normalizer?.apply(text) ?: text).split(' ', '\t', '\n', '\u00a0').filter { it.isNotEmpty() }
        if (clean.isEmpty()) return IntArray(0)
        val s = clean.joinToString("", postfix = "") { "$SPACE$it" }
        // the likeliest way to cut s into pieces; best[i] is for the first i characters
        val best = FloatArray(s.length + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(s.length + 1)
        val piece = IntArray(s.length + 1)
        best[0] = 0f
        for (i in s.indices) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            for (j in i + 1..minOf(s.length, i + longest)) {
                val id = ids[s.substring(i, j)] ?: continue
                if (best[i] + scores[id] > best[j]) {
                    best[j] = best[i] + scores[id]
                    from[j] = i
                    piece[j] = id
                }
            }
            val j = i + Character.charCount(s.codePointAt(i))
            if (best[i] + lowest - 10 > best[j]) {
                best[j] = best[i] + lowest - 10
                from[j] = i
                piece[j] = -1
            }
        }
        val out = ArrayList<Int>()
        var at = s.length
        while (at > 0) {
            if (piece[at] >= 0) out += piece[at]
            else s.substring(from[at], at).toByteArray().reversed().forEach { b -> out += byteIds[b.toInt() and 255].let { if (it < 0) UNKNOWN else it } }
            at = from[at]
        }
        return out.asReversed().toIntArray()
    }

    fun decode(tokens: IntArray): String {
        val out = ByteArrayOutputStream()
        for (t in tokens) {
            val b = bytes[t]
            if (b != null) {
                val u = b.toInt() and 0xff
                if (u >= 0x20 && u != 0x7f) out.write(u)
            } else {
                out.write(pieces[t].toByteArray())
            }
        }
        return out.toString("UTF-8").replace(SPACE, ' ').trim()
    }

    /** SentencePiece's own table of character replacements: a double-array trie over UTF-8 and the replacements. */
    private class Normalizer(blob: ByteArray) {
        private val trie: IntArray
        private val text: ByteArray

        init {
            val b = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
            val n = b.int
            if (n < 4 || n > blob.size - 4) throw EngineException("damaged translation vocabulary")
            trie = IntArray(n / 4) { b.int }
            text = blob.copyOfRange(4 + n, blob.size)
        }

        fun apply(s: String): String {
            val key = s.toByteArray()
            val out = ByteArrayOutputStream(key.size + 8)
            var i = 0
            while (i < key.size) {
                var node = offset(trie[0])
                var found = -1
                var length = 0
                for (j in i until key.size) {
                    val c = key[j].toInt() and 255
                    node = node xor c
                    if (node >= trie.size) break
                    val u = trie[node]
                    if (u and LABEL != c) break
                    node = node xor offset(u)
                    if (u ushr 8 and 1 == 1) {
                        found = trie[node] and 0x7fffffff
                        length = j + 1 - i
                    }
                }
                if (found >= 0) {
                    while (text[found] != 0.toByte()) out.write(text[found++].toInt())
                    i += length
                } else {
                    do out.write(key[i++].toInt()) while (i < key.size && key[i].toInt() and 0xc0 == 0x80)
                }
            }
            return out.toString("UTF-8")
        }

        private fun offset(u: Int) = (u ushr 10) shl ((u and (1 shl 9)) ushr 6)
        private companion object { const val LABEL = 0xff or (1 shl 31) }
    }

    /** Just enough of the protobuf format. */
    private class Fields(private val b: ByteArray) {
        private var i = 0

        private fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                val c = b[i++].toInt()
                v = v or ((c and 127).toLong() shl shift)
                if (c >= 0) return v
                shift += 7
            }
        }

        fun forEach(number: (Int, Long) -> Unit = { _, _ -> }, float: (Int, Float) -> Unit = { _, _ -> }, data: (Int, ByteArray) -> Unit) = try {
            while (i < b.size) {
                val key = varint().toInt()
                when (key and 7) {
                    0 -> number(key ushr 3, varint())
                    1 -> i += 8
                    2 -> varint().toInt().let { n -> data(key ushr 3, b.copyOfRange(i, i + n)); i += n }
                    5 -> { float(key ushr 3, ByteBuffer.wrap(b, i, 4).order(ByteOrder.LITTLE_ENDIAN).float); i += 4 }
                    else -> throw EngineException("damaged translation vocabulary")
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            throw EngineException("damaged translation vocabulary")
        }
    }

    private companion object {
        const val SPACE = '\u2581'
        const val UNKNOWN = 1
        const val NORMAL = 1
        const val BYTE = 6
    }
}
