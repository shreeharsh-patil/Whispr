package app.bolipi.refine

import org.junit.Assert.assertEquals
import org.junit.Test

class JoinerTest {
    private fun check(before: String, text: String, after: String, want: String) = assertEquals(want, before + Joiner.fit(text, before, after) + after)

    @Test fun emptyField() = check("", "Hello there.", "", "Hello there.")
    @Test fun afterASentence() = check("One.", "Two.", "", "One. Two.")
    @Test fun afterASpace() = check("One. ", "Two.", "", "One. Two.")
    @Test fun insideASentence() = check("I think ", "The plan works.", " and is cheap", "I think the plan works and is cheap")
    @Test fun namesKeepTheirCapital() = check("I met ", "Monday Smith.", "", "I met Monday Smith.")
    @Test fun beforeAWord() = check("", "Hello.", "World", "Hello. World")
    @Test fun newLine() = check("One\n", "The end.", "\nTwo", "One\nThe end.\nTwo")
    @Test fun bracket() = check("Look (", "At this.", ")", "Look (at this)")
    @Test fun punctuationFirst() = check("Really", "?", "", "Really?")
    @Test fun hindi() = check("मैं घर", "जा रहा हूं.", "", "मैं घर जा रहा हूं.")
}
