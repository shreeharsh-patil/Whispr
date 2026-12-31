package app.whispr.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageTrackTest {
    private val close = { a: String, b: String -> a == b || setOf(a, b) == setOf("hi", "mr") }

    /** Each frame of the fake recording holds the number of its language; a window's shares are the mix of its frames. */
    private fun track(codes: List<String>, spoken: List<Int>, doubt: Float = 0.05f): List<Stretch> {
        val audio = FloatArray(spoken.size * Transcriber.FRAME) { spoken[it / Transcriber.FRAME].toFloat() }
        val t = LanguageTrack(codes, close, { x, n ->
            val f = (0 until n step Transcriber.FRAME).map { x[it].toInt() }
            codes.indices.associate { i -> codes[i] to (f.count { it == i } / f.size.toFloat()) * (1 - doubt) + doubt / codes.size }
        }) { audio }
        spoken.indices.forEach { t.add(it) }
        return t.stretches(spoken.size, last = true)
    }
    private fun run(vararg p: Pair<Int, Int>) = p.flatMap { (code, n) -> List(n) { code } }

    @Test fun oneLanguageIsOneStretch() =
        assertEquals(listOf(Stretch("hi", 0, 200)), track(listOf("en", "hi", "mr"), run(1 to 200)))

    @Test fun aBorrowedWordChangesNothing() =
        assertEquals(listOf("hi"), track(listOf("en", "hi"), run(1 to 100, 0 to 25, 1 to 100)).map { it.code })

    @Test fun aSentenceInAnotherLanguageIsFoundNearItsPlace() {
        val s = track(listOf("en", "hi"), run(0 to 120, 1 to 120))
        assertEquals(listOf("en", "hi"), s.map { it.code })
        assertTrue("cut at ${s[1].from}", s[1].from in 100..140)
        assertEquals(s[0].to, s[1].from)
        assertEquals(240, s[1].to)
    }

    @Test fun thereAndBack() =
        assertEquals(listOf("en", "hi", "en"), track(listOf("en", "hi"), run(0 to 120, 1 to 120, 0 to 120)).map { it.code })

    @Test fun nothingSaidIsTheFirstLanguage() =
        assertEquals(listOf(Stretch("en", 0, 3)), track(listOf("en", "hi"), run(1 to 3)))
}
