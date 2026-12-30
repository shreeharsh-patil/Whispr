package app.whispr.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageChoiceTest {
    @Test fun choosing() {
        assertEquals(listOf("en", "hi"), toggled(listOf("en"), "hi"))
        assertEquals(listOf("hi"), toggled(listOf("en", "hi"), "en"))
        assertEquals(listOf("en"), toggled(listOf("en"), "en")) // one always stays
        assertEquals(listOf("en", "hi-Deva"), toggled(listOf("en", "hi"), "hi-Deva"))
        assertNull(toggled(listOf("en", "hi", "mr"), "fr"))
    }
}
