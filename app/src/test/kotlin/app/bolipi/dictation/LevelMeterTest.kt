package app.bolipi.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class LevelMeterTest {
    private fun tone(size: Double) = ShortArray(320) { (size * 32767 * sin(it * 0.3)).toInt().toShort() }

    @Test fun followsTheVoiceAndIgnoresTheRoom() {
        val m = LevelMeter()
        repeat(300) { m.feed(tone(0.004), 320) } // a fan
        assertEquals(0f, m.level, 0.01f)
        m.feed(tone(0.05), 320)
        val soft = m.level
        m.feed(tone(0.4), 320)
        assertTrue("$soft ${m.level}", soft > 0.1f && m.level > soft && m.level <= 1f)
        m.feed(ShortArray(320), 320)
        assertEquals(0f, m.level, 0f)
    }
}
