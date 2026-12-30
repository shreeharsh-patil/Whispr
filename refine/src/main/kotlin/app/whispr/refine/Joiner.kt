package app.whispr.refine

/** Fits dictated text between what already stands around the cursor. */
object Joiner {
    /** [before] and [after]: the text on either side of the cursor or selection, or as much of it as is known. */
    fun fit(text: String, before: CharSequence, after: CharSequence): String {
        if (text.isEmpty()) return text
        var s = text
        val prev = before.lastOrNull()
        val lastInk = before.lastOrNull { !it.isWhitespace() }
        val lineStart = prev == null || prev == '\n' || (lastInk == null) || before.substring(before.lastIndexOfInk() + 1).contains('\n')
        if (!lineStart && lastInk!! !in "$SENTENCE_END\"”»)" && lastInk !in "-*•") s = inside(s)

        val next = after.firstOrNull()
        val nextInk = after.firstOrNull { !it.isWhitespace() }
        val continues = nextInk != null && after.takeWhile { it.isWhitespace() }.none { it == '\n' } && (nextInk.isLowerCase() || nextInk in ",.;:!?\u0964)")
        if (continues && s.count { it in SENTENCE_END } == 1 && s.last() in ".\u0964") s = s.dropLast(1)

        val spaceBefore = prev != null && !prev.isWhitespace() && prev !in OPENERS && s.first() !in CLOSERS
        val spaceAfter = next != null && (next.isLetterOrDigit() || next in "\"(“«") && !s.last().isWhitespace()
        return (if (spaceBefore) " " else "") + s + if (spaceAfter) " " else ""
    }

    private fun CharSequence.lastIndexOfInk() = indexOfLast { !it.isWhitespace() }

    /** The first word in small letters if it is a common one: a name keeps its capital. */
    private fun inside(s: String): String {
        val word = s.takeWhile { it.isLetter() || it == '\'' }
        return if (word.lowercase() in Language.COMMON) word.replaceFirstChar { it.lowercase() } + s.drop(word.length) else s
    }

    private const val OPENERS = "([{\"“«‘'@#/\\-_&=+"
    private const val CLOSERS = ".,;:!?)]}”»’\u0964"
}
