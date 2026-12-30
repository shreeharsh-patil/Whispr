package app.whispr.dictation

import app.whispr.speech.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationFlowTest {
    @Test fun ordersSourceLanguagesBeforeTranslationTarget() {
        assertEquals(listOf("hi", "en"), orderedLanguages(listOf("en", "hi"), "en"))
        assertEquals(listOf("hi", "mr", "en"), orderedLanguages(listOf("en", "hi", "mr"), "en"))
        assertEquals(listOf("mr", "hi", "en"), orderedLanguages(listOf("mr", "en", "hi"), "en"))
        assertEquals(listOf("en", "hi"), orderedLanguages(listOf("en", "hi"), ""))
        assertEquals(listOf("en"), orderedLanguages(listOf("en", "hi"), "en", only = "en"))
        assertEquals(listOf("en"), orderedLanguages(listOf("en"), "en"))
    }

    @Test fun skipsTranslationForSameLanguageOrPureLatinInNonLatinModes() {
        assertFalse(needsTranslation("Hello world.", "en", "en"))
        assertFalse(needsTranslation("नमस्ते।", "hi", ""))
        assertFalse(needsTranslation("नमस्ते।", "hi-Deva", "hi"))
        // Pure-Latin English transcribed in Hinglish/Marathish mode should skip hi->en / mr->en MT.
        assertFalse(needsTranslation("Hello, how are you?", "hi", "en"))
        assertFalse(needsTranslation("Send me the file at 5:30 PM.", "mr", "en"))
        // Devanagari text or mixed Hinglish/Marathish must be translated to English.
        assertTrue(needsTranslation("मुझे कल office जाना है.", "hi", "en"))
        assertTrue(needsTranslation("मी उद्या office ला जाईन.", "mr", "en"))
        assertTrue(needsTranslation("५००", "hi-Deva", "en"))
        // Latin-script foreign languages still translate to English.
        assertTrue(needsTranslation("Bonjour tout le monde.", "fr", "en"))
        assertTrue(needsTranslation("Hola, cómo estás?", "es", "en"))
    }

    @Test fun machineKeepsLanguageIntoProcessingState() {
        val (listening, _) = Machine.next(DictationState.Idle, Event.Start(10L, "hi"))
        assertEquals(DictationState.Listening(10L, Transcript(), "hi"), listening)
        val (processing, _) = Machine.next(listening, Event.Stop)
        assertEquals(DictationState.Processing(Transcript(), "hi"), processing)
    }
}
