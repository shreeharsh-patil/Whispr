package app.whispr.speech

import java.io.Closeable

/** Tells which of a few languages is being spoken. */
internal class LanguageDetector(model: ByteArray, threads: Int) : Closeable {
    private var handle = Native.lidLoad(model, threads)
    private val table = String(Native.lidLanguages(handle), Charsets.UTF_8).trimEnd('\n').split('\n').map { it.split(',') }

    /** Normalized probabilities over [candidates] (codes such as "en" or "hi-Deva") for speech-only audio. */
    fun scores(speech: FloatArray, n: Int, candidates: List<String>): Map<String, Float> =
        scores(table, Native.lidPredict(handle, speech, n), candidates)

    /** The likeliest of [candidates] (codes such as "en" or "hi-Deva") for speech-only audio, with its share. */
    fun detect(speech: FloatArray, n: Int, candidates: List<String>): Pair<String, Float>? =
        scores(speech, n, candidates).maxByOrNull { it.value }?.let { it.key to it.value }

    /** Whether [a] and [b] are listed as close languages in this model (e.g. Hindi and Marathi). */
    fun areClose(a: String, b: String): Boolean = areClose(table, a, b)

    override fun close() {
        if (handle != 0L) Native.lidFree(handle)
        handle = 0
    }

    companion object {
        /**
         * [table]: each language's code, then its close ones. A language nobody asked for counts for its likeliest
         * close candidate (Urdu heard with only Hindi enabled is Hindi).
         */
        internal fun scores(table: List<List<String>>, probs: FloatArray, candidates: List<String>): Map<String, Float> {
            fun candidate(code: String) = candidates.firstOrNull { it.equals(code, true) || it.substringBefore('-').equals(code, true) }
            val p = HashMap<String, Float>()
            for (row in table) candidate(row[0])?.let { p[it] = 0f }
            if (p.isEmpty()) return emptyMap()
            val byCode = table.indices.associateBy { table[it][0] }
            for ((i, row) in table.withIndex()) {
                val to = candidate(row[0])
                    ?: row.drop(1).filter { candidate(it) != null }.maxByOrNull { byCode[it]?.let { k -> probs[k] } ?: 0f }?.let { candidate(it) }
                    ?: continue
                p[to] = (p[to] ?: 0f) + probs[i]
            }
            val sum = p.values.sum().takeIf { it > 0 } ?: return emptyMap()
            return p.mapValues { it.value / sum }
        }

        internal fun pick(table: List<List<String>>, probs: FloatArray, candidates: List<String>): Pair<String, Float>? =
            scores(table, probs, candidates).maxByOrNull { it.value }?.let { it.key to it.value }

        internal fun areClose(table: List<List<String>>, a: String, b: String): Boolean {
            val baseA = a.substringBefore('-').lowercase()
            val baseB = b.substringBefore('-').lowercase()
            if (baseA == baseB) return true
            return table.any { row ->
                val head = row.firstOrNull()?.lowercase() ?: return@any false
                (head == baseA && row.drop(1).any { it.equals(baseB, true) }) ||
                    (head == baseB && row.drop(1).any { it.equals(baseA, true) })
            }
        }
    }
}
