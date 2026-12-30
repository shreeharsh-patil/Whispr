package app.whispr.speech

import java.io.Closeable
import java.io.File
import java.text.BreakIterator
import java.util.Locale

/** One direction of translation, for example Hindi to English. Single threaded except [cancel]. */
class TranslationModel(model: File, vocabulary: File, threads: Int) : Closeable {
    private val words = Vocabulary(vocabulary.readBytes())
    private var handle = Native.mtLoad(model.path.toByteArray(), threads)

    init {
        if (Native.mtVocab(handle) != words.size) {
            close()
            throw EngineException("the translation vocabulary does not fit the model")
        }
    }

    fun cancel(on: Boolean) = Native.mtCancel(handle, on)

    /** Null if cancelled. Line breaks and list marks stay where they are; the model sees one sentence at a time. */
    fun translate(text: String): String? = text.split('\n').map { line ->
        val mark = LIST_MARK.find(line)?.value.orEmpty()
        mark + sentences(line.substring(mark.length)).map { sentence(it) ?: return null }.filter { it.isNotEmpty() }.joinToString(" ")
    }.joinToString("\n")

    private fun sentence(s: String): String? {
        val ids = words.encode(s)
        if (ids.isEmpty()) return ""
        val out = Native.mtTranslate(handle, ids + 0, words.reserved, ids.size * 3 + 12) ?: return null
        return words.decode(out)
    }

    override fun close() {
        Native.mtFree(handle)
        handle = 0
    }

    internal companion object {
        private val LIST_MARK = Regex("^\\s*(?:[-•*]|\\p{Nd}+[.)])\\s+")
        /** The models were trained on sentences of ordinary length; Indic scripts expand into more subwords per char. */
        private const val LONGEST = 220

        fun sentences(line: String): List<String> {
            if (line.isBlank()) return emptyList()
            val b = BreakIterator.getSentenceInstance(Locale.ROOT)
            b.setText(line)
            val out = ArrayList<String>()
            var from = 0
            while (true) {
                val to = b.next()
                if (to == BreakIterator.DONE) break
                // the danda does not end a sentence for every version of the rules
                line.substring(from, to).split(DANDA).map { it.trim() }.filterTo(out) { it.isNotEmpty() }
                from = to
            }
            return out.flatMap(::shorten)
        }

        private val DANDA = Regex("(?<=[\u0964\u0965\u06d4])\\s*")

        private fun shorten(s: String): List<String> {
            if (s.length <= LONGEST) return listOf(s)
            val half = s.length / 2
            val at = s.indices.filter { s[it] in ",;:\u060c" && it in 40..s.length - 40 }.minByOrNull { kotlin.math.abs(it - half) }
                ?: s.indexOf(' ', half).takeIf { it > 0 } ?: return listOf(s)
            return shorten(s.substring(0, at + 1).trim()) + shorten(s.substring(at + 1).trim())
        }
    }
}
