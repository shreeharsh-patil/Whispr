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

    @Test fun threeLanguageSplitStillSwitchesOutOfEnglishWithoutFlickeringIndic() {
        val close = { a: String, b: String -> LanguageDetector.areClose(table, a, b) }
        val indicSplit = mapOf("en" to 0.02f, "hi" to 0.43f, "mr" to 0.55f)
        // Currently in English: Indic is 98% combined, so we must switch out of English to Marathi.
        assertEquals("mr", Dictation.chooseSwitch(indicSplit, "en", close))
        // Currently in Hindi: Hindi vs Marathi is a close split (0.43 vs 0.55), so do not spuriously flip.
        assertNull(Dictation.chooseSwitch(indicSplit, "hi", close))
        // Strong Hinglish spoken while in English: switch cleanly to Hindi.
        assertEquals("hi", Dictation.chooseSwitch(mapOf("en" to 0.16f, "hi" to 0.84f), "en", close))
        // Borrowed English word inside Hindi: stay in Hindi.
        assertNull(Dictation.chooseSwitch(mapOf("en" to 0.65f, "hi" to 0.35f), "hi", close))
        // Clear switch from Hindi to Marathi: switch cleanly.
        assertEquals("mr", Dictation.chooseSwitch(mapOf("en" to 0.01f, "hi" to 0.08f, "mr" to 0.91f), "hi", close))
    }
}
