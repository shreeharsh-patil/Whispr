package app.whispr.overlay

import app.whispr.overlay.Gesture.Act
import org.junit.Assert.assertEquals
import org.junit.Test

class GestureTest {
    private val g = Gesture(slop = 10f, cancelDistance = 100f)

    @Test fun tap() { g.down(0f, 0f); assertEquals(Act.NONE, g.move(3f, 3f)); assertEquals(Act.TAP, g.up(50)) }

    @Test fun drag() {
        g.down(0f, 0f)
        assertEquals(Act.DRAG, g.move(20f, 0f))
        assertEquals(Act.NONE, g.rested(true, 0)) // no talking while moving
        assertEquals(Act.DRAG, g.move(1f, 0f))
        assertEquals(Act.DROP, g.up(500))
    }

    @Test fun longPressDoesNotTapToo() { g.down(0f, 0f); assertEquals(Act.LONG_PRESS, g.rested(false, 0)); assertEquals(Act.NONE, g.up(900)) }

    @Test fun holdToTalk() {
        g.down(0f, 0f)
        assertEquals(Act.TALK, g.rested(true, 200))
        assertEquals(Act.NONE, g.move(30f, 0f)) // fingers wander
        assertEquals(Act.TALK_END, g.up(2000))
    }

    @Test fun slidingAwayCancels() {
        g.down(0f, 0f); g.rested(true, 200)
        assertEquals(Act.TALK_AWAY, g.move(0f, -150f))
        assertEquals(Act.TALK_ON, g.move(0f, -20f))
        g.move(0f, -150f)
        assertEquals(Act.TALK_CANCEL, g.up(2000))
    }

    @Test fun lostOrVeryShortTouchesCancel() {
        g.down(0f, 0f); g.rested(true, 200); assertEquals(Act.TALK_CANCEL, g.up(300))
        g.down(0f, 0f); g.rested(true, 200); assertEquals(Act.TALK_CANCEL, g.up(5000, lost = true))
        g.down(0f, 0f); assertEquals(Act.NONE, g.up(10, lost = true))
    }
}
