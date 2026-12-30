package app.whispr.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TapeTest {
    @Test fun everythingIsPlayedInOrderTwice() {
        val tape = Tape()
        val outs = List(2) { ByteArrayOutputStream() }
        val players = outs.map { o -> thread { tape.play { b, n -> o.write(b, 0, n) } } }
        val pcm = ShortArray(50_000) { (it * 7 - 30_000).toShort() }
        for (at in pcm.indices step 700) { val n = minOf(700, pcm.size - at); tape.write(pcm.copyOfRange(at, at + n), n) }
        tape.end()
        players.forEach { it.join(5_000) }
        val want = ByteArray(pcm.size * 2) { (pcm[it / 2].toInt() shr (8 * (it % 2))).toByte() }
        outs.forEach { assertArrayEquals(want, it.toByteArray()) }
    }

    @Test fun discardingReleasesAWaitingReader() {
        val tape = Tape()
        val gone = CountDownLatch(1)
        val t = thread { tape.play { _, _ -> }; gone.countDown() }
        tape.discard()
        gone.await(5, TimeUnit.SECONDS)
        t.join(1000)
        assertFalse(t.isAlive)
        tape.write(ShortArray(10), 10)
        var n = 0
        tape.play { _, k -> n += k }
        assertEquals(0, n)
    }
}
