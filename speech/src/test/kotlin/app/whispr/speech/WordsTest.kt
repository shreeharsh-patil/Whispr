package app.whispr.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WordsTest {
    private val en = LangInfo("en")

    @Test fun piecesJoinIntoWords() {
        val pieces = listOf("<blk>", "\u2581he", "llo", "\u2581you", ".")
        val w = words(pieces, listOf(Token(1, 0), Token(2, 2), Token(3, 5), Token(4, 6)))
        assertEquals(listOf("hello", "you."), w.map { it.text })
        assertEquals(0.08, w[0].end, 1e-9)
        assertEquals(0.2, w[1].start, 1e-9)
    }

    @Test fun sentenceEnds() {
        assertTrue(isEnd("done.", en))
        assertTrue(isEnd("done.\"", en))
        assertTrue(isEnd("है।", LangInfo("hi-Deva", '।')))
        assertFalse(isEnd("done,", en))
        assertFalse(isEnd("", en))
    }

    @Test fun closingReplacesATrailingComma() {
        assertEquals("then.", closed("then,", en))
        assertEquals("why?", closed("why?", en))
        assertEquals("है।", closed("है", LangInfo("hi-Deva", '।')))
    }

    @Test fun capitals() {
        assertEquals("Hello", capitalized("hello"))
        assertEquals("«Hello", capitalized("«hello"))
        assertEquals("20th", capitalized("20th"))
        assertEquals("कुछ", capitalized("कुछ"))
    }

    @Test fun normalizedKeepsVowelSigns() {
        assertEquals("की", normalized("की,"))
        assertEquals("its", normalized("It's"))
    }

    @Test fun quotesPairUpOrGo() {
        fun run(s: String, l: LangInfo = en) = balancedQuotes(s.split(' ').map { Word(it, 0.0, 0.0) }, l).joinToString(" ") { it.text }
        assertEquals("he said «yes sir»", run("he said »yes sir»"))
        assertEquals("he said yes", run("he said «yes"))
        assertEquals("he said “yes”", run("he said «yes»", en.copy(quotes = '“' to '”')))
    }
}
