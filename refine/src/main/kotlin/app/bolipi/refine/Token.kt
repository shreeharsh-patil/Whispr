package app.bolipi.refine

/** A word with the punctuation around it, so that steps can move or drop words without breaking the marks. */
internal class Token(
    var core: String,
    var lead: String = "",
    var trail: String = "",
    /** Line breaks before the word. */
    var breaks: Int = 0,
    /** Text put before the word at the start of its line ("- ", "2. "). */
    var bullet: String = "",
    /** No space before it. */
    var glued: Boolean = false,
    /** The recogniser wrote it as the first word of a sentence. */
    var startedSentence: Boolean = false,
    /** Its marks were dictated, not guessed. */
    var spokenMarks: Boolean = false,
) {
    val key: String = core.lowercase().replace('\u2019', '\'').let { k -> k.trimEnd('-').ifEmpty { k } }
    val endsSentence get() = trail.any { it in SENTENCE_END }
    val isCapitalized get() = core.firstOrNull()?.isUpperCase() == true

    fun copy(core: String = this.core) = Token(core, lead, trail, breaks, bullet, glued, startedSentence, spokenMarks)
    override fun toString() = "$lead$core$trail"
}

internal const val SENTENCE_END = ".!?\u2026\u0964\u06D4\u061F"
private const val LEAD = "\"'([{«“‘„¿¡"
private const val TRAIL = ".,;:!?…\"')]}»”’\u0964\u0965\u060C\u061B\u061F\u06D4"

internal fun tokenize(text: String): MutableList<Token> {
    val out = ArrayList<Token>()
    var breaks = 0
    for (line in text.split('\n')) {
        for (word in line.split(' ', '\t', '\u00A0')) {
            if (word.isEmpty()) continue
            var a = 0
            while (a < word.length && word[a] in LEAD) a++
            var b = word.length
            while (b > a && word[b - 1] in TRAIL) b--
            if (a == b) { // marks only: they belong to the word before
                val last = out.lastOrNull()
                if (last != null && breaks == 0) { if (last.trail.isEmpty()) last.trail = word } else if (word.any { it.isLetterOrDigit() }) out += Token(word)
                continue
            }
            val start = breaks > 0 || out.lastOrNull()?.endsSentence != false
            out += Token(word.substring(a, b), word.substring(0, a), word.substring(b), if (out.isEmpty()) 0 else breaks, startedSentence = start)
            breaks = 0
        }
        breaks++
    }
    return out
}

internal fun render(tokens: List<Token>): String = buildString {
    for ((i, t) in tokens.withIndex()) {
        if (t.breaks > 0 && i > 0) repeat(t.breaks) { append('\n') }
        else if (i > 0 && !t.glued && tokens[i - 1].let { it.core.isNotEmpty() || it.trail.isNotEmpty() || it.lead.isEmpty() }) append(' ')
        append(t.bullet).append(t.lead).append(t.core).append(t.trail)
    }
}

/** Removes [from, to) and hands a sentence end inside it to the word before, unless that has a mark of its own. */
internal fun MutableList<Token>.cut(from: Int, to: Int, keepEnd: Boolean = true) {
    if (from >= to) return
    val gone = subList(from, to)
    val end = gone.last().trail.filter { it in SENTENCE_END }
    val breaks = gone.maxOf { it.breaks }
    val start = gone.first().startedSentence
    gone.clear()
    val before = getOrNull(from - 1)
    if (keepEnd && end.isNotEmpty() && before != null && !before.endsSentence) before.trail = before.trail.trimEnd(',', ';', ':', '\u060C') + end
    getOrNull(from)?.let {
        if (from > 0) it.breaks = maxOf(it.breaks, breaks)
        if (start) it.startedSentence = true
    }
}

/** Whether [phrase] stands at [at] without a sentence end inside it. */
internal fun List<Token>.matches(at: Int, phrase: List<String>): Boolean {
    if (at < 0 || at + phrase.size > size) return false
    for (i in phrase.indices) {
        if (this[at + i].key != phrase[i]) return false
        if (i < phrase.size - 1 && this[at + i].endsSentence) return false
    }
    return true
}
