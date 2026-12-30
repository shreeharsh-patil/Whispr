package app.bolipi.speech

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A 16 kHz mono WAV file, 16-bit or float. */
internal fun readWav(f: File): FloatArray {
    val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    var at = 12
    var float = false
    while (true) {
        val id = String(ByteArray(4) { b.get(at + it) })
        val n = b.getInt(at + 4)
        at += 8
        if (id == "fmt ") float = b.getShort(at).toInt() == 3
        if (id == "data") return if (float) FloatArray(n / 4) { b.getFloat(at + 4 * it) } else FloatArray(n / 2) { b.getShort(at + 2 * it) / 32768f }
        at += n + (n and 1)
    }
}
