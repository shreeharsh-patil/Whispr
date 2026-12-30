package app.bolipi.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotWordsTest {
    @Test fun failureLinksPointBackwardsToTheLongestSuffix() {
        // 1 2 3 and 2 3 4: after "1 2" the suffix "2" is also a prefix
        val h = HotWords.automaton(listOf(listOf(1, 2, 3), listOf(2, 3, 4)), 1f)
        val n = h.nodes.size / 3
        assertEquals(7, n)
        for (i in 1 until n) assertTrue(h.nodes[2 * n + i] < i)
        fun step(node: Int, token: Int): Int {
            val first = h.nodes[node]
            for (e in first until first + h.nodes[n + node]) if (h.edges[e] == token) return h.edges[h.edges.size / 2 + e]
            return -1
        }
        val n2 = step(0, 2)
        val n12 = step(step(0, 1), 2)
        val n123 = step(n12, 3)
        assertEquals(n2, h.nodes[2 * n + n12])
        assertEquals(step(n2, 3), h.nodes[2 * n + n123])
        assertEquals(3f, h.scores[n + n123], 0f) // whole phrase: three bonuses, for good
        assertEquals(0f, h.scores[n123], 0f)
        assertEquals(2f, h.scores[n12], 0f)      // on the way: still to be given back
    }

    @Test fun phrasesAreSplitIntoTheFewestPieces() {
        val pieces = listOf("<blk>", "\u2581", "k", "i", "t", "e", "\u2581ki", "te", "\u2581K")
        val h = HotWords.build(listOf("kite"), pieces, IntArray(9) { it })
        assertNotNull(h)
        assertArrayEquals(intArrayOf(6, 7), h!!.edges.copyOfRange(0, h.edges.size / 2).filter { it == 6 || it == 7 }.distinct().toIntArray())
    }

    @Test fun wordsTheModelCannotSpellAreSkipped() {
        assertNull(HotWords.build(listOf("日本"), listOf("<blk>", "\u2581a", "b"), intArrayOf(0, 1, 2)))
        assertNull(HotWords.build(emptyList(), listOf("a"), intArrayOf(0)))
    }
}
