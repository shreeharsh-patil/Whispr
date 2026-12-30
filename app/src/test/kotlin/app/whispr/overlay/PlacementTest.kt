package app.whispr.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementTest {
    private val p = Placement(width = 1080, top = 100, bottom = 2300, margin = 20)

    @Test fun sitsAtTheChosenEdgeAndHeight() {
        assertEquals(Box(980, 1150, 100, 100), p.bubble(100, true, 0.5f, null))
        assertEquals(0, p.bubble(100, false, 0.5f, null).x)
        assertEquals(100, p.bubble(100, true, 0f, null).y)
        assertEquals(2180, p.bubble(100, true, 1f, null).y)
    }

    @Test fun staysAboveTheKeyboard() {
        assertEquals(1280, p.bubble(100, true, 0.9f, 1400).y)
        val b = p.bubble(100, true, 0.9f, 1400)
        val card = p.card(900, 400, b, true, 1400)
        assertEquals(1380, card.y + card.h)
        assertEquals(1080, card.x + card.w)
    }

    @Test fun cardStaysOnTheScreen() {
        val b = p.bubble(100, false, 0f, null)
        assertEquals(Box(0, 100, 900, 400), p.card(900, 400, b, false, null))
        assertEquals(1080, p.card(3000, 400, b, true, null).w)
        assertTrue(p.bubble(100, true, 0.5f, 150).y >= 100) // no room at all: at least not under the status bar
    }

    @Test fun shareIsTheInverseOfTheHeight() {
        val b = p.bubble(100, true, 0.3f, null)
        assertEquals(0.3f, p.share(b.y + 50f), 0.001f)
        assertEquals(0f, p.share(-50f), 0f)
    }

    @Test fun previewShowsTheEnd() {
        assertEquals("short", "short".tail(10))
        assertEquals("the end", "this is the end".tail(9))
        assertEquals("", "abc".tail(0))
        assertEquals("cdef", "abcdef".tail(4))
    }
}
