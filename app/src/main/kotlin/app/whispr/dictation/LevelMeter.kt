package app.whispr.dictation

import kotlin.math.log10
import kotlin.math.sqrt

/** Loudness of the microphone for the animation: written by the recording thread, read once per drawn frame. */
class LevelMeter {
    /** 0 for a quiet room, 1 for loud speech close by. */
    @Volatile var level = 0f
        private set
    private var floor = QUIET

    fun feed(pcm: ShortArray, n: Int) {
        if (n == 0) return
        var sum = 0.0
        for (i in 0 until n) sum += pcm[i].toDouble() * pcm[i]
        val db = (20 * log10(sqrt(sum / n) / 32768 + 1e-6)).toFloat()
        // the floor follows the room: down at once, up slowly, so that a fan does not look like speech
        floor = if (db < floor) db else minOf(floor + 0.03f, db, MAX_FLOOR)
        val from = maxOf(floor + 6f, -62f)
        level = ((db - from) / (LOUD - from)).coerceIn(0f, 1f)
    }

    fun reset() {
        level = 0f
        floor = QUIET
    }

    private companion object {
        const val QUIET = -50f
        const val MAX_FLOOR = -38f
        const val LOUD = -14f
    }
}
