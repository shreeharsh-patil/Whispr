package app.bolipi.access

import org.junit.Assert.assertEquals
import org.junit.Test

class EditTest {
    private fun check(old: String, a: Int, b: Int, text: String, want: String, cursor: Int) = assertEquals(Edited(want, cursor), Edit.insert(old, a, b, text))

    @Test fun atTheCursor() = check("I think  today", 8, 8, "It rains.", "I think it rains today", 16)
    @Test fun overASelection() = check("Call Sam now", 5, 8, "Mary.", "Call Mary now", 9)
    @Test fun selectionBackwards() = check("Call Sam now", 8, 5, "Mary.", "Call Mary now", 9)
    @Test fun unknownCursorIsTheEnd() = check("One.", -1, -1, "Two.", "One. Two.", 9)
    @Test fun cursorBeyondTheText() = check("One.", 99, 99, "Two.", "One. Two.", 9)
    @Test fun emptyField() = check("", 0, 0, "Hello.\nBye.", "Hello.\nBye.", 11)
}
