package app.whispr.overlay

/** A window on the screen, in pixels. */
data class Box(val x: Int, val y: Int, val w: Int, val h: Int)

/** Where the bubble and its card go. [top], [bottom]: the part of the screen that bars and cutouts leave free. */
class Placement(private val width: Int, private val top: Int, private val bottom: Int, private val margin: Int) {
    /** [share]: the height the user has chosen for the middle of the bubble, 0 at the top. The keyboard pushes it up. */
    fun bubble(size: Int, right: Boolean, share: Float, keyboard: Int?): Box {
        val floor = minOf(bottom, keyboard ?: bottom) - margin
        val y = (top + share * (bottom - top) - size / 2f).toInt().coerceAtMost(floor - size).coerceAtLeast(top)
        return Box(if (right) width - size else 0, y, size, size)
    }

    fun card(w: Int, h: Int, bubble: Box, right: Boolean, keyboard: Int?): Box {
        val floor = minOf(bottom, keyboard ?: bottom) - margin
        val y = (bubble.y + bubble.h / 2 - h / 2).coerceAtMost(floor - h).coerceAtLeast(top)
        val fits = minOf(w, width)
        return Box(if (right) width - fits else 0, y, fits, h)
    }

    /** The share of a bubble dropped with its middle at [y]. */
    fun share(y: Float) = ((y - top) / (bottom - top)).coerceIn(0f, 1f)
}
