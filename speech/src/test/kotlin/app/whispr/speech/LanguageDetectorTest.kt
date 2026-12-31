package app.whispr.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageDetectorTest {
    private val table = listOf(listOf("en"), listOf("hi", "ur", "mr"), listOf("ur", "hi", "mr"), listOf("mr", "hi", "ur"), listOf("other"))

    @Test fun picksAmongCandidatesOnly() {
        val p = floatArrayOf(0.1f, 0.2f, 0.6f, 0.05f, 0.05f)
        assertEquals("hi-Deva", LanguageDetector.pick(table, p, listOf("en", "hi-Deva"))!!.first) // Urdu counts as Hindi
        assertEquals("en", LanguageDetector.pick(table, p, listOf("en"))!!.first)
        assertNull(LanguageDetector.pick(table, p, listOf("xx")))
    }

    @Test fun theFirstListedSpellingIsTheAnswer() {
        val p = floatArrayOf(0f, 1f, 0f, 0f, 0f)
        assertEquals("hi", LanguageDetector.pick(table, p, listOf("hi", "hi-Deva"))!!.first)
        assertEquals("hi-Deva", LanguageDetector.pick(table, p, listOf("hi-Deva", "hi"))!!.first)
    }

    @Test fun closeLanguagesAreRecognised() {
        assertTrue(LanguageDetector.areClose(table, "hi", "mr"))
        assertTrue(LanguageDetector.areClose(table, "hi-Deva", "mr-Deva"))
        assertFalse(LanguageDetector.areClose(table, "en", "hi"))
        assertFalse(LanguageDetector.areClose(table, "en", "mr"))
    }
}
