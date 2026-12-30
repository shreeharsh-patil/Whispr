package app.whispr.speech

/**
 * Boosts the user's own words during the search: an Aho-Corasick automaton over token ids. Every token along a phrase
 * earns a bonus that is taken back if the phrase does not complete. Nodes are numbered breadth first, so a failure
 * link always points to a smaller number (the C side relies on it).
 */
internal class HotWords private constructor(val nodes: IntArray, val scores: FloatArray, val edges: IntArray) {
    companion object {
        /** Bonus per token (log probability), as tuned by TinyASR for a beam of 4. */
        private const val SCORE = 1.3f
        private const val MAX_PHRASES = 64
        private const val MAX_TOKENS = 12

        fun build(phrases: List<String>, pieces: List<String>, ids: IntArray, score: Float = SCORE): HotWords? {
            if (phrases.isEmpty()) return null
            val splitter = Splitter(pieces, ids)
            val seen = LinkedHashSet<List<Int>>()
            for (p in phrases.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_PHRASES)) {
                val lower = p.lowercase()
                val titled = lower.split(' ').joinToString(" ") { capitalized(it) }
                // the models are cased: the same word may come mid-sentence or first
                for (v in linkedSetOf(p, lower, titled)) splitter.split(v)?.takeIf { it.size in 2..MAX_TOKENS }?.let { seen += it }
            }
            return if (seen.isEmpty()) null else automaton(seen.toList(), score)
        }

        internal fun automaton(phrases: List<List<Int>>, score: Float): HotWords {
            class Node(var end: Boolean = false) { val next = java.util.TreeMap<Int, Node>(); var id = 0; var fail = 0; var pending = 0f; var output = 0f }
            val root = Node()
            for (p in phrases) p.fold(root) { n, t -> n.next.getOrPut(t) { Node() } }.end = true
            val order = arrayListOf(root)
            var at = 0
            while (at < order.size) for (child in order[at++].next.values) { child.id = order.size; order += child }
            for (n in order) for ((token, child) in n.next) {
                val bonus = n.pending + score
                if (child.end) child.output = bonus else child.pending = bonus
                if (n === root) continue
                var f = order[n.fail]
                while (f !== root && token !in f.next) f = order[f.fail]
                child.fail = f.next[token]?.id ?: 0
            }
            val count = order.sumOf { it.next.size }
            val nodes = IntArray(order.size * 3)
            val scores = FloatArray(order.size * 2)
            val edges = IntArray(count * 2)
            var e = 0
            for ((i, n) in order.withIndex()) {
                nodes[i] = e
                nodes[order.size + i] = n.next.size
                nodes[2 * order.size + i] = n.fail
                scores[i] = n.pending
                scores[order.size + i] = n.output
                for ((token, child) in n.next) { edges[e] = token; edges[count + e] = child.id; e++ }
            }
            return HotWords(nodes, scores, edges)
        }
    }

    /** Text to tokens: the fewest pieces, then the most frequent ones (lowest ids). */
    private class Splitter(pieces: List<String>, ids: IntArray) {
        private val byText = HashMap<String, Int>()
        private var longest = 1

        init {
            for (id in ids) {
                val p = pieces.getOrElse(id) { "" }
                if (id == 0 || p.isEmpty() || p.startsWith('<')) continue
                byText.putIfAbsent(p, id)
                longest = maxOf(longest, p.length)
            }
        }

        fun split(phrase: String): List<Int>? = phrase.split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { word(it) ?: return null }

        private fun word(word: String): List<Int>? {
            val s = "\u2581$word"
            val cost = LongArray(s.length + 1) { Long.MAX_VALUE }
            val from = IntArray(s.length + 1)
            val token = IntArray(s.length + 1)
            cost[0] = 0
            for (i in s.indices) {
                if (cost[i] == Long.MAX_VALUE) continue
                for (j in i + 1..minOf(s.length, i + longest)) {
                    val id = byText[s.substring(i, j)] ?: continue
                    val c = cost[i] + (1L shl 32) + id
                    if (c < cost[j]) { cost[j] = c; from[j] = i; token[j] = id }
                }
            }
            if (cost[s.length] == Long.MAX_VALUE) return null
            return generateSequence(s.length) { from[it] }.takeWhile { it > 0 }.map { token[it] }.toList().asReversed()
        }
    }
}
