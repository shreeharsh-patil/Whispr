package app.whispr.speech

/** How a language of a model writes its sentences, from the model file. */
internal data class LangInfo(
    val code: String,
    val fullStop: Char = '.',
    val quotes: Pair<Char, Char>? = null,
    /** Sentence ends besides the usual ones. */
    val ends: String = "",
    /** Trailing marks dropped before a full stop is added, besides the usual ones. */
    val trim: String = "",
)

/** A token of the model with its output frame (40 ms). */
internal data class Token(val id: Int, val frame: Int)

/** A word with the times (s) of its first and last token. */
internal data class Word(val text: String, val start: Double, val end: Double)

/** The model's end-of-utterance token: not text. */
private const val EOU_TOKEN = 12
private const val WORD_START = '\u2581'
internal const val FRAME_SECONDS = 0.04

/** Pieces to words: the word mark starts one, anything else joins the word before it. */
internal fun words(pieces: List<String>, tokens: List<Token>): List<Word> {
    val out = ArrayList<Word>()
    for (t in tokens) {
        if (t.id == EOU_TOKEN) continue
        val piece = pieces.getOrElse(t.id) { "" }
        val at = t.frame * FRAME_SECONDS
        val last = out.lastOrNull()
        if (last == null || piece.startsWith(WORD_START)) out += Word(piece.replace(WORD_START.toString(), ""), at, at)
        else out[out.lastIndex] = last.copy(text = last.text + piece, end = at)
    }
    return out.filter { it.text.isNotEmpty() }
}

internal fun isEnd(word: String, lang: LangInfo): Boolean {
    val c = (if (word.endsWith('"') || word.endsWith('»')) word.dropLast(1) else word).lastOrNull() ?: return false
    return c in ".?!\u2026\u0964\u061F\u17D4" || c in lang.ends // ellipsis, danda, Arabic question mark, Khmer khan
}

internal fun trimTrail(word: String, lang: LangInfo): String = word.trimEnd { it in ",;:—–-،؛" || it in lang.trim }

/** The word closed with the language's full stop, unless it already ends a sentence. */
internal fun closed(word: String, lang: LangInfo): String =
    if (isEnd(word, lang)) word else trimTrail(word, lang) + lang.fullStop

/** First letter in upper case (not after a digit: "20th"). */
internal fun capitalized(word: String): String {
    val i = word.indexOfFirst { it.isLetterOrDigit() }
    if (i < 0 || !word[i].isLetter()) return word
    return word.substring(0, i) + word[i].uppercase() + word.substring(i + 1)
}

/** Lower case letters, marks and digits only, to compare words. */
internal fun normalized(word: String): String = word.lowercase().filter { it.isLetterOrDigit() || it.isMark() }

private fun Char.isMark() = category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK

/**
 * Keeps only quotes that pair up. The model places quote marks well but often picks the wrong direction, so the
 * direction comes from the position: before a word it opens, after a word it closes.
 */
internal fun balancedQuotes(words: List<Word>, lang: LangInfo): List<Word> {
    if (words.none { '«' in it.text || '»' in it.text }) return words
    val turned = words.map { w ->
        val a = w.text.indexOfFirst { it.isLetterOrDigit() }.let { if (it < 0) w.text.length else it }
        val b = w.text.indexOfLast { it.isLetterOrDigit() || it.isMark() } + 1
        val mid = maxOf(a, b)
        w.text.substring(0, a).replace('»', '«') + w.text.substring(a, mid) + w.text.substring(mid).replace('«', '»')
    }
    val drop = HashSet<Pair<Int, Int>>()
    val open = ArrayDeque<Pair<Int, Int>>()
    turned.forEachIndexed { i, text ->
        text.forEachIndexed { j, c ->
            if (c == '«') open.addLast(i to j)
            if (c == '»' && open.removeLastOrNull() == null) drop += i to j
        }
    }
    drop += open
    val (left, right) = lang.quotes ?: ('«' to '»')
    return words.mapIndexed { i, w ->
        w.copy(text = buildString {
            turned[i].forEachIndexed { j, c -> if (i to j !in drop) append(when (c) { '«' -> left; '»' -> right; else -> c }) }
        })
    }.filter { it.text.isNotEmpty() }
}
