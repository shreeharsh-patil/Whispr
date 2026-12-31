package app.whispr.speech

import kotlin.math.abs
import kotlin.math.ln

/** Frames [from, to) of a recording, spoken in language [code]. */
internal data class Stretch(val code: String, val from: Int, val to: Int)

/**
 * Follows which language is spoken where.
 *
 * A second or two of speech says little: Hindi with a borrowed word sounds like English, and Marathi like Hindi. So
 * nothing is decided from one piece. Overlapping windows of 2 s are scored, and the course through them that explains
 * all of them best is taken, where a change of language has a price. Close languages count as one there; which of them
 * it is, is told by all the speech of the stretch together.
 *
 * [score]: the shares of [codes] for so many samples of speech. [audio]: the recording from its start.
 */
internal class LanguageTrack(
    private val codes: List<String>,
    private val close: (String, String) -> Boolean,
    private val score: (FloatArray, Int) -> Map<String, Float>,
    private val audio: () -> FloatArray,
) {
    private val groups: List<List<String>> = ArrayList<MutableList<String>>().also { all ->
        for (c in codes) (all.firstOrNull { g -> g.any { close(it, c) } } ?: ArrayList<String>().also(all::add)) += c
    }
    private var spoken = IntArray(1024) // the frames with speech in them
    private var count = 0
    private class Window(val at: Int, val size: Int, val shares: FloatArray, val each: Map<String, Float>)
    private val windows = ArrayList<Window>()
    private class Verdict(val size: Int, val code: String)
    private val verdicts = HashMap<Int, Verdict>() // by the first frame of a stretch

    val speechFrames get() = count

    /** The next frame with speech; returns true if the course may have changed. */
    fun add(frame: Int): Boolean {
        if (count == spoken.size) spoken = spoken.copyOf(count * 2)
        spoken[count++] = frame
        val at = windows.size * HOP
        if (count < at + WINDOW) return count == EARLY
        windows += window(at, WINDOW)
        return true
    }

    private fun window(at: Int, size: Int): Window {
        val s = scores(at, at + size)
        return Window(at, size, FloatArray(groups.size) { g -> groups[g].fold(0f) { a, c -> a + (s[c] ?: 0f) } }, s)
    }

    private fun scores(from: Int, to: Int): Map<String, Float> {
        val pcm = FloatArray((to - from) * Transcriber.FRAME)
        val all = audio()
        for (i in from until to) System.arraycopy(all, spoken[i] * Transcriber.FRAME, pcm, (i - from) * Transcriber.FRAME, Transcriber.FRAME)
        return score(pcm, pcm.size)
    }

    /** The languages of the recording up to frame [end]; the first stretch starts at 0. [last]: nothing more will come. */
    fun stretches(end: Int, last: Boolean): List<Stretch> {
        val seen = ArrayList(windows)
        val rest = count - ((windows.lastOrNull()?.let { it.at + it.size }) ?: 0)
        if (windows.isEmpty()) {
            if (count < if (last) LEAST else EARLY) return listOf(Stretch(codes[0], 0, end))
            seen += window(0, count)
        } else if (last && rest >= HOP / 3) seen += window(count - WINDOW, WINDOW)
        val course = course(seen.map { it.shares }, seen[0].size)
        // runs of the same group, as positions in `spoken`
        val cuts = ArrayList<Int>()
        val owners = arrayListOf(course[0])
        for (i in 1 until course.size) if (course[i] != course[i - 1]) {
            cuts += cutNear((seen[i - 1].at + seen[i].at + WINDOW) / 2, cuts.lastOrNull() ?: 0)
            owners += course[i]
        }
        val out = ArrayList<Stretch>()
        var from = 0
        for ((k, g) in owners.withIndex()) {
            val to = cuts.getOrElse(k) { count }
            for ((code, a) in members(groups[g], from, to, last)) out += Stretch(code, if (a == 0) 0 else middle(a), end)
            from = to
        }
        return out.mapIndexed { i, s -> if (i + 1 < out.size) s.copy(to = out[i + 1].from) else s }
    }

    /** The cheapest course through the windows. */
    private fun course(shares: List<FloatArray>, firstSize: Int): IntArray {
        val n = groups.size
        val from = Array(shares.size) { IntArray(n) }
        // what is spoken first is a little likelier to begin with, more so if there is hardly anything to go by
        var cost = FloatArray(n) { g -> (if (g == 0) 0f else if (firstSize < WINDOW) 0.6f else 0.3f) + price(shares[0][g]) }
        for (i in 1 until shares.size) {
            cost = FloatArray(n) { g ->
                val best = (0 until n).minBy { cost[it] + if (it == g) 0f else CHANGE }
                from[i][g] = best
                cost[best] + (if (best == g) 0f else CHANGE) + price(shares[i][g])
            }
        }
        val out = IntArray(shares.size)
        out[out.lastIndex] = (0 until n).minBy { cost[it] }
        for (i in out.lastIndex downTo 1) out[i - 1] = from[i][out[i]]
        return out
    }

    private fun price(share: Float) = -ln(share.coerceAtLeast(0.03f))

    /** The position within half a second or so of [at] where the speaker paused, or else was quietest. */
    private fun cutNear(at: Int, after: Int): Int {
        val near = maxOf(after + 1, at - NEAR)..minOf(count - 1, at + NEAR)
        if (near.isEmpty()) return at.coerceIn(1, count - 1)
        val gap = near.maxBy { spoken[it] - spoken[it - 1] }
        if (spoken[gap] - spoken[gap - 1] > 2) return gap
        return near.minBy { loudness(spoken[it - 1]) + loudness(spoken[it]) + abs(it - at) * 1e-4f }
    }

    /** The middle of the pause before the speech at position [i]. */
    private fun middle(i: Int) = (spoken[i - 1] + 1 + spoken[i]) / 2

    private fun loudness(frame: Int): Float {
        val all = audio()
        var sum = 0f
        for (i in frame * Transcriber.FRAME until (frame + 1) * Transcriber.FRAME) sum += all[i] * all[i]
        return sum
    }

    /** Which of the close languages [group] is spoken in positions [from, to), with where each begins. */
    private fun members(group: List<String>, from: Int, to: Int, last: Boolean): List<Pair<String, Int>> {
        if (group.size == 1 || to <= from) return listOf(group[0] to from)
        val size = to - from
        val known = verdicts[from]
        // asked again whenever there is half as much speech again
        val one = if (known != null && size < known.size * 3 / 2 && size >= known.size && !last) known.code else {
            val s = scores(from, minOf(to, from + LONG))
            // the stretch as a whole and its windows one by one, which a few odd words mislead less
            val inside = windows.filter { it.at >= from && it.at + it.size <= to }
            fun weight(c: String): Float {
                val all = share(s, group, c)
                if (inside.size < 4) return all
                return kotlin.math.sqrt(all * kotlin.math.exp(inside.sumOf { ln(share(it.each, group, c).coerceAtLeast(0.03f)).toDouble() } / inside.size).toFloat())
            }
            val best = group.maxBy(::weight)
            val usual = known?.code ?: group[0]
            val a = weight(best)
            val b = weight(usual)
            (if (size < WINDOW && a < 1.5f * b) usual else best).also { verdicts[from] = Verdict(size, it) }
        }
        if (!last) return listOf(one to from)
        val cut = change(group, from, to) ?: return listOf(one to from)
        val parts = members(group, from, cut, true) + members(group, cut, to, true)
        return parts.filterIndexed { i, p -> i == 0 || parts[i - 1].first != p.first }
    }

    /**
     * Where in positions [from, to) the speaker went from one of the close languages to another, or null. That takes a
     * pause, and some seconds on both sides of it that speak clearly for different languages.
     */
    private fun change(group: List<String>, from: Int, to: Int): Int? {
        fun leaning(a: Int, b: Int): Map<String, Double>? { // what the windows between say, at no cost
            val inside = windows.filter { it.at >= a && it.at + it.size <= b }.ifEmpty { return null }
            return group.associateWith { c -> inside.sumOf { w -> ln(share(w.each, group, c).coerceAtLeast(0.03f)).toDouble() } / inside.size }
        }
        val at = (from + SIDE..to - SIDE).filter { spoken[it] - spoken[it - 1] > PAUSE }.mapNotNull { i ->
            val l = leaning(maxOf(from, i - NEARBY), i) ?: return@mapNotNull null
            val r = leaning(i, minOf(to, i + NEARBY)) ?: return@mapNotNull null
            // people pause longer between languages than within a sentence
            i to 0.7 * ln((spoken[i] - spoken[i - 1]).coerceAtMost(40).toDouble() / PAUSE) + group.maxOf { a -> group.maxOf { b -> if (a == b) 0.0 else l.getValue(a) - l.getValue(b) + r.getValue(b) - r.getValue(a) } }
        }.maxByOrNull { it.second }?.first ?: return null
        val l = scores(maxOf(from, at - NEARBY), at)
        val r = scores(at, minOf(to, at + NEARBY))
        val a = group.maxBy { l[it] ?: 0f }
        val b = group.maxBy { r[it] ?: 0f }
        val x = share(l, group, a)
        val y = share(r, group, b)
        val clear = if (spoken[at] - spoken[at - 1] < BREAK) minOf(x, y) >= SURE else minOf(x, y) >= CLEAR && x + y >= CLEAR + 1
        return at.takeIf { a != b && clear }
    }

    /** The share of [code] among the close languages [group]. */
    private fun share(s: Map<String, Float>, group: List<String>, code: String): Float {
        val sum = group.fold(0f) { a, c -> a + (s[c] ?: 0f) }
        return if (sum <= 0f) 0f else (s[code] ?: 0f) / sum
    }

    /** The likeliest language besides [code] for the speech in frames [from, to). */
    fun besides(code: String, from: Int, to: Int): String? {
        val a = (0 until count).firstOrNull { spoken[it] >= from } ?: return null
        val b = (a until count).firstOrNull { spoken[it] >= to } ?: count
        if (b <= a) return null
        val s = scores(a, minOf(b, a + LONG))
        return (codes - code).maxByOrNull { s[it] ?: 0f }
    }

    /** Frames with speech in [from, to). */
    fun speechIn(from: Int, to: Int): List<Int> = (0 until count).map { spoken[it] }.filter { it in from until to }

    private companion object {
        const val WINDOW = 50   // frames of speech: 2 s
        const val HOP = 12      // half a second
        const val EARLY = 25    // 1 s: enough for a first guess
        const val LEAST = 5
        const val NEAR = 20
        const val LONG = 375    // 15 s
        const val SIDE = 60     // 2.4 s
        const val NEARBY = 200  // 8 s
        const val PAUSE = 6
        const val BREAK = 10    // 0.4 s
        const val CLEAR = 0.7f
        const val SURE = 0.95f
        /** What a change of language costs: about two windows that clearly speak for it. */
        const val CHANGE = 6f
    }
}
