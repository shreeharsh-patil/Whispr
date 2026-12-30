package app.bolipi.refine

/** One text on its way through the steps. */
internal class Pass(val t: MutableList<Token>, private val o: RefineOptions, private val lang: Language) {
    private val multiline = o.field == FieldKind.TEXT

    // ---- spoken punctuation and line breaks

    fun spokenCommands() {
        var i = 0
        while (i < t.size) {
            val (words, mark) = lang.commands.firstOrNull { t.matches(i, it.first) && !literal(i, it.first, it.second) } ?: run { i++; continue }
            val end = i + words.size
            val said = t[end - 1].trail
            val before = t.getOrNull(i - 1)
            val after = t.getOrNull(end)
            repeat(words.size) { t.removeAt(i) }
            when (mark) {
                Mark.LINE, Mark.PARAGRAPH, Mark.BULLET -> {
                    if (before?.trail == "," && !before.spokenMarks) before.trail = ""
                    after?.apply {
                        if (multiline) { if (i > 0) breaks = maxOf(breaks, if (mark == Mark.PARAGRAPH) 2 else 1) }
                        if (mark == Mark.BULLET && multiline) bullet = "- "
                        startedSentence = true
                    }
                }
                Mark.OPEN_QUOTE, Mark.OPEN_BRACKET -> {
                    if (before?.trail == "," ) before.trail = ""
                    after?.apply { lead = mark.text + lead; spokenMarks = true }
                }
                Mark.CLOSE_QUOTE, Mark.CLOSE_BRACKET -> before?.apply { trail += mark.text + said.trimStart(','); spokenMarks = true }
                Mark.HYPHEN -> if (before != null && after != null) { before.trail = ""; before.core += "-"; after.glued = true }
                Mark.DASH -> if (before != null && after != null) { before.trail = ""; t.add(i, Token(mark.text)); i++ }
                else -> before?.apply {
                    trail = trail.trimEnd(',', ';', ':', '.', '?', '!', '\u0964') + if (mark == Mark.FULL_STOP) fullStop() else mark.text
                    spokenMarks = true
                }
            }
        }
    }

    private fun fullStop() = when (o.language) { "hi-Deva", "mr-Deva" -> "\u0964"; "ur" -> "\u06D4"; else -> "." }

    /** Whether the words at [i] are part of what is being said rather than a command. */
    private fun literal(i: Int, words: List<String>, mark: Mark): Boolean {
        val before = t.getOrNull(i - 1)
        val after = t.getOrNull(i + words.size)
        if (before == null && mark !in setOf(Mark.BULLET, Mark.OPEN_QUOTE, Mark.OPEN_BRACKET)) return true
        if (before != null && before.trail.isEmpty() && before.key in lang.determiners) return true
        if (after != null && t[i + words.size - 1].trail.isEmpty() && after.key in setOf("of", "separated", "for", "key", "character")) return true
        if (words.size == 1 && mark in setOf(Mark.FULL_STOP, Mark.COLON, Mark.DASH)) { // also everyday words: "the trial period", "a dash"
            val apart = after == null || before!!.trail.isNotEmpty() || t[i].trail.isNotEmpty() || after.isCapitalized
            return !apart || (before!!.trail.isEmpty() && before.key in setOf("trial", "time", "grace", "notice", "free", "long", "short", "waiting", "rest"))
        }
        return false
    }

    // ---- hesitations

    fun fillers() {
        var i = 0
        while (i < t.size) {
            if (t[i].key in lang.fillers) drop(i, 1) else i++
        }
    }

    /** ", you know," and the like. After the corrections, which may begin with the same words ("John, I mean, Mary"). */
    fun asides() {
        var i = 0
        while (i < t.size) {
            val aside = lang.asides.firstOrNull { t.matches(i, it) && setOff(i, it.size) }
            if (aside != null) drop(i, aside.size) else i++
        }
    }

    private fun setOff(i: Int, n: Int) = i > 0 && t[i - 1].trail == "," && t[i + n - 1].trail == "," && i + n < t.size

    private fun drop(i: Int, n: Int) {
        val last = t[i + n - 1]
        val before = t.getOrNull(i - 1)
        // "I, um, think": both commas belonged to the hesitation
        if (before != null && before.trail == "," && last.trail == ",") before.trail = ""
        t.cut(i, i + n)
    }

    fun repeats() {
        var i = 0
        while (i < t.size) {
            val a = t[i]
            val next = t.getOrNull(i + 1)
            if (next != null && a.core.endsWith('-') && a.core.length <= 5 && next.key.startsWith(a.key)) { // "wa- want"
                t.cut(i, i + 1, keepEnd = false)
                continue
            }
            val n = (4 downTo 1).firstOrNull { repeated(i, it) }
            if (n == null) { i++; continue }
            t.cut(i, i + n, keepEnd = false)
        }
    }

    /** Whether the [n] words at [i] are said again right after, as a slip rather than for emphasis. */
    private fun repeated(i: Int, n: Int): Boolean {
        if (i + 2 * n > t.size) return false
        for (k in 0 until n) {
            if (t[i + k].key != t[i + n + k].key || t[i + k].endsSentence || t[i + n + k].breaks > 0) return false
            if (t[i + k].trail == "," && k < n - 1) return false
        }
        val closed = (0 until n).count { t[i + it].key in lang.closedClass }
        return if (n == 1) closed == 1 else closed > 0
    }

    // ---- "Monday, actually Tuesday"

    fun corrections() {
        var i = 0
        while (i < t.size) {
            val m = lang.markers.firstOrNull { t.matches(i, it.words) }
            if (m == null) { i++; continue }
            val end = i + m.words.size
            val at = if (m.erases) erase(i, end) else typed(i, end) ?: if (m.strong) anchored(i, end) else null
            i = at ?: (i + 1)
        }
    }

    private fun sentenceStart(i: Int): Int {
        var s = i
        while (s > 0 && !t[s - 1].endsSentence && t[s].breaks == 0) s--
        return s
    }

    private fun erase(i: Int, end: Int): Int? {
        // "delete that file" is not a command
        if (end < t.size && t[end - 1].trail.isEmpty() && !t[end].isCapitalized) return null
        var s = sentenceStart(i)
        if (s == i && i > 0) s = sentenceStart(i - 1)
        t.cut(s, end, keepEnd = false)
        t.getOrNull(s)?.startedSentence = true
        return s
    }

    private class Entity(val type: String, val from: Int, val to: Int)

    private fun entity(i: Int): Entity? {
        val a = t.getOrNull(i) ?: return null
        if (a.core.any { it.isDigit() } || lang.entities[a.key] == "number") {
            val half = t.getOrNull(i + 1)?.takeIf { a.trail.isEmpty() && it.key in HALF_DAY }
            return Entity("number", i, if (half != null) i + 2 else i + 1)
        }
        lang.entities[a.key]?.let { return Entity(it, i, i + 1) }
        if (a.isCapitalized && !a.startedSentence && a.key != "i" && !a.key.startsWith("i'")) return Entity("name", i, i + 1)
        return null
    }

    /** Replaces the last thing of the same kind: a day by a day, a number by a number. */
    private fun typed(i: Int, end: Int): Int? {
        if (i == 0) return null
        val before = t[i - 1]
        if (before.trail.any { it in "?!" }) return null
        var r = end
        while (r < t.size && r < end + 3 && t[r].key in lang.prepositions && t[r].trail.isEmpty() && entity(r) == null) r++
        val now = entity(r) ?: return null
        val last = t[now.to - 1]
        val next = t.getOrNull(now.to)
        val crossing = before.endsSentence
        val s = sentenceStart(i - 1)
        val old = (i - 1 downTo s).asSequence().mapNotNull { entity(it) }.firstOrNull { it.type == now.type && it.to <= i } ?: return null
        if (now.type == "name" && (before.trail.isEmpty() || old.to != i)) return null
        val sameNoun = next != null && last.trail.isEmpty() && t.getOrNull(old.to)?.takeIf { old.to < i }?.key == next.key
        // what follows must continue the sentence: "Monday, actually Tuesday was better" is no correction
        val fits = next == null || last.trail.isNotEmpty() || sameNoun || next.key in lang.connectors || (now.type == "number" && before.trail.isNotEmpty() && old.to == i)
        if (!fits || (crossing && next != null && !last.endsSentence)) return null
        if (t[r].key == t[old.from].key && now.to - now.from == old.to - old.from) return null

        val trail = last.trail
        val had = (old.from until old.to).map { t[it] }
        val new = (now.from until now.to).map { t[it] }.toMutableList()
        if (had.size == 2 && new.size == 1 && now.type == "number") { new[0].trail = ""; new += had[1].copy() } // "3 PM, no, 4"
        new.first().lead = had.first().lead
        new.first().breaks = had.first().breaks
        new.first().startedSentence = had.first().startedSentence
        if (old.to == i) {
            // the comma after the correction closed the aside, so it goes too
            new.last().trail = if (trail == ",") "" else trail
            repeat(now.to - old.from) { t.removeAt(old.from) }
            t.addAll(old.from, new)
            return old.from + new.size
        }
        // something stood between: "Monday at the office, actually Tuesday"
        val rest = minOf(if (sameNoun) now.to + (i - old.to) else now.to, t.size)
        val tail = t[rest - 1].trail
        new.last().trail = had.last().trail
        repeat(rest - i) { t.removeAt(i) }
        t[i - 1].trail = if (tail == ",") "" else tail.ifEmpty { t[i - 1].trail.trimEnd(',') }
        repeat(old.to - old.from) { t.removeAt(old.from) }
        t.addAll(old.from, new)
        return i - (old.to - old.from) + new.size
    }

    /** "Send it to John, no, to Mary": starts again from the word that is said twice. */
    private fun anchored(i: Int, end: Int): Int? {
        val anchor = t.getOrNull(end) ?: return null
        if (i == 0 || t[i - 1].trail != "," || end + 1 >= t.size) return null
        val s = maxOf(sentenceStart(i - 1), i - 6)
        val from = (i - 1 downTo s).firstOrNull { t[it].key == anchor.key } ?: return null
        val start = t[from].startedSentence
        val breaks = t[from].breaks
        val lead = t[from].core
        repeat(end - from) { t.removeAt(from) }
        t[from].apply { startedSentence = start; this.breaks = breaks; core = lead }
        return from
    }

    // ---- lists

    fun lists() {
        val starts = numbered() ?: return
        val first = starts.first().first
        for ((n, s) in starts.withIndex().reversed()) {
            val (at, size) = s
            repeat(size) { t.removeAt(at) }
            t.getOrNull(at)?.apply {
                bullet = "${n + 1}. "
                breaks = if (at > 0) maxOf(1, breaks) else 0
                startedSentence = true
            }
            t.getOrNull(at - 1)?.takeIf { n > 0 && it.key in setOf("and", "और", "आणि") }?.let { t.removeAt(at - 1) }
        }
        if (first > 0) t[first - 1].trail = ":"
        for (i in first until t.size) if ((i + 1 == t.size || t[i + 1].bullet.isNotEmpty()) && !t[i].trail.contains('?')) t[i].trail = t[i].trail.trimEnd('.', ',', ';', '\u0964')
    }

    /** Where the items begin and how many words announce each, or null if this is no list. */
    private fun numbered(): List<Pair<Int, Int>>? {
        fun clauseStart(i: Int) = i == 0 || t[i - 1].trail.isNotEmpty() || t[i].breaks > 0 || t[i - 1].key in setOf("and", "और", "आणि", "then")
        fun collect(match: (Int, Int) -> Int): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            for (i in t.indices) { val n = match(i, out.size); if (n > 0 && i + n < t.size && (out.isEmpty() || i > out.last().first + out.last().second)) out += i to n }
            return out
        }
        val counted = collect { i, k -> if (t[i].key in lang.numberWord && t.getOrNull(i + 1)?.key in lang.numbers.getOrElse(k) { emptySet() }) 2 else 0 }
        if (counted.size >= 2) return counted
        val ordered = collect { i, k -> if (clauseStart(i) && t[i].key in lang.ordinals.getOrElse(k) { emptySet() } && (t[i].trail == "," || o.profile == Profile.NOTES)) 1 else 0 }
        return ordered.takeIf { it.size >= if (o.profile == Profile.NOTES) 2 else 3 }
    }

    // ---- the user's own words

    fun customWords() {
        for (w in o.words) {
            val written = w.written.trim()
            if (written.isEmpty()) continue
            val forms = listOf(w.spoken, written).filter { it.isNotBlank() }.map { squeeze(it) }.toSet()
            var i = 0
            while (i < t.size) {
                val n = (1..4).firstOrNull { n ->
                    i + n <= t.size && (0 until n - 1).all { t[i + it].trail.isEmpty() && t[i + it + 1].breaks == 0 } &&
                        squeeze((i until i + n).joinToString("") { t[it].core }) in forms
                }
                if (n != null) {
                    val last = t[i + n - 1]
                    t[i] = Token(written, t[i].lead, last.trail, t[i].breaks, t[i].bullet, t[i].glued, false, last.spokenMarks)
                    repeat(n - 1) { t.removeAt(i + 1) }
                }
                i++
            }
        }
    }

    private fun squeeze(s: String) = s.lowercase().filter { it != ' ' && it != '-' && it != '\'' && it != '\u2019' }
    private val fixed = o.words.map { it.written.trim() }.toSet()

    // ---- profiles

    fun profile() {
        when (o.profile) {
            Profile.PROFESSIONAL -> formal()
            Profile.EMAIL -> { formal(); if (multiline) letter() }
            else -> {}
        }
    }

    private fun formal() {
        var i = 0
        while (i < t.size) {
            val full = FORMAL[t[i].key]
            if (full != null) {
                val old = t[i]
                val words = full.split(' ')
                t.removeAt(i)
                t.addAll(i, words.mapIndexed { k, w ->
                    Token(if (k == 0 && old.isCapitalized) w.replaceFirstChar { it.uppercase() } else w, if (k == 0) old.lead else "", if (k == words.lastIndex) old.trail else "",
                        if (k == 0) old.breaks else 0, startedSentence = k == 0 && old.startedSentence)
                })
                i += words.size
            } else i++
        }
    }

    private fun letter() {
        if (t.size < 6) return
        if (t[0].key in GREETINGS) {
            var e = 1 // the name: up to two words, ended by a mark
            while (e < 3 && t[e - 1].trail.isEmpty() && t[e].isCapitalized) e++
            if (e > 1 && e < t.size && (t[e - 1].trail.isNotEmpty() || e == 2)) {
                t[e - 1].trail = ","
                t[e].breaks = 2
                t[e].startedSentence = true
            }
        }
        for (s in maxOf(1, t.size - 5) until t.size) {
            val n = SIGN_OFFS.firstOrNull { t.matches(s, it) }?.size ?: continue
            if (!t[s - 1].endsSentence && t[s].breaks == 0) continue
            val name = t.subList(s + n, t.size)
            if (name.size > 2 || name.any { !it.isCapitalized }) continue
            t[s].breaks = 2
            t[s].startedSentence = true
            if (name.isNotEmpty()) {
                t[s + n - 1].trail = ","
                name[0].breaks = 1
                name.last().trail = ""
            }
            return
        }
    }

    // ---- marks and capitals

    fun marks() {
        if (!o.punctuation) for (x in t) if (!x.spokenMarks) x.trail = x.trail.filterNot { it in ".,;:!?\u2026\u0964" }
        val last = t.lastOrNull() ?: return
        if (last.spokenMarks || last.trail.endsWith("...")) return
        val single = t.dropLast(1).none { it.endsSentence } && t.drop(1).none { it.breaks > 0 }
        val stop = last.trail.lastOrNull()?.let { it in ".\u0964" } == true
        if (stop && (o.field == FieldKind.QUERY || (o.profile == Profile.MESSAGING && single))) last.trail = last.trail.dropLast(1)
    }

    fun capitals() {
        val latin = o.language.startsWith("en")
        for ((i, x) in t.withIndex()) {
            val before = t.getOrNull(i - 1)
            val starts = i == 0 || x.breaks > 0 || (before!!.endsSentence && !(before.trail.startsWith("...") && !x.isCapitalized))
            if (x.core in fixed) continue
            if (latin && (x.key == "i" || x.key.startsWith("i'"))) x.core = "I" + x.core.drop(1)
            else if (starts && o.field != FieldKind.QUERY) x.core = x.core.replaceFirstChar { it.uppercase() }
            else if (!starts && x.startedSentence && x.key in Language.COMMON) x.core = x.core.replaceFirstChar { it.lowercase() }
        }
    }

    private companion object {
        val HALF_DAY = setOf("am", "pm", "a.m", "p.m", "o'clock", "बजे", "वाजता")
        val GREETINGS = setOf("hi", "hello", "dear", "hey")
        val SIGN_OFFS = listOf("best regards", "kind regards", "warm regards", "many thanks", "thank you", "yours sincerely", "regards", "thanks", "sincerely", "best", "cheers").map { it.split(' ') }
        val FORMAL = mapOf(
            "gonna" to "going to", "wanna" to "want to", "gotta" to "have to", "gimme" to "give me", "lemme" to "let me", "kinda" to "somewhat",
            "cuz" to "because", "cause" to "cause", "yeah" to "yes", "yep" to "yes", "nope" to "no", "ok" to "okay", "dunno" to "do not know",
        ).filter { it.key != it.value }
    }
}
