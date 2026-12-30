package app.bolipi.overlay

import kotlin.math.hypot

/** Tells a tap, a drag, a long press and "hold to talk" apart. Pure, so that the rules can be tested. */
class Gesture(private val slop: Float, private val cancelDistance: Float) {
    enum class Act { NONE, TAP, LONG_PRESS, DRAG, DROP, TALK, TALK_ON, TALK_AWAY, TALK_END, TALK_CANCEL }
    private enum class Phase { UP, DOWN, DRAGGING, TALKING, DONE }

    private var phase = Phase.UP
    private var x0 = 0f
    private var y0 = 0f
    private var away = false
    private var talkedAt = 0L

    /** How far the finger is from where it came down. */
    var dx = 0f
        private set
    var dy = 0f
        private set
    val active get() = phase != Phase.UP

    fun down(x: Float, y: Float) {
        phase = Phase.DOWN
        x0 = x
        y0 = y
        dx = 0f
        dy = 0f
        away = false
    }

    fun move(x: Float, y: Float): Act {
        dx = x - x0
        dy = y - y0
        val far = hypot(dx, dy)
        return when (phase) {
            Phase.DOWN -> if (far > slop) { phase = Phase.DRAGGING; Act.DRAG } else Act.NONE
            Phase.DRAGGING -> Act.DRAG
            Phase.TALKING -> {
                val was = away
                away = far > cancelDistance
                if (away == was) Act.NONE else if (away) Act.TALK_AWAY else Act.TALK_ON
            }
            else -> Act.NONE
        }
    }

    /** The finger has rested on the bubble for the long-press time. */
    fun rested(holdToTalk: Boolean, now: Long): Act {
        if (phase != Phase.DOWN) return Act.NONE
        if (!holdToTalk) { phase = Phase.DONE; return Act.LONG_PRESS }
        phase = Phase.TALKING
        talkedAt = now
        return Act.TALK
    }

    /** [lost]: the system took the touch away. */
    fun up(now: Long, lost: Boolean = false): Act {
        val was = phase
        phase = Phase.UP
        return when (was) {
            Phase.DOWN -> if (lost) Act.NONE else Act.TAP
            Phase.DRAGGING -> Act.DROP
            Phase.TALKING -> if (away || lost || now - talkedAt < SHORTEST_MS) Act.TALK_CANCEL else Act.TALK_END
            else -> Act.NONE
        }
    }

    private companion object { const val SHORTEST_MS = 300L }
}
