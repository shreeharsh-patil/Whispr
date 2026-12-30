package app.whispr.refine

internal enum class Mark(val text: String, val opening: Boolean = false) {
    FULL_STOP("."), COMMA(","), QUESTION("?"), EXCLAMATION("!"), COLON(":"), SEMICOLON(";"), ELLIPSIS("\u2026"),
    OPEN_QUOTE("\"", true), CLOSE_QUOTE("\""), OPEN_BRACKET("(", true), CLOSE_BRACKET(")"),
    DASH("\u2013"), HYPHEN("-"), LINE("\n"), PARAGRAPH("\n\n"), BULLET("-"),
}

/** What the steps know about a language. Everything is lower case. */
internal class Language(
    val fillers: Set<String> = emptySet(),
    /** Dropped only when set off by commas. */
    val asides: List<List<String>> = emptyList(),
    /** Words whose immediate repetition is always a slip. */
    val closedClass: Set<String> = emptySet(),
    val commands: List<Pair<List<String>, Mark>> = emptyList(),
    /** Before these a command word is meant literally ("a new line of products"). */
    val determiners: Set<String> = emptySet(),
    val markers: List<Marker> = emptyList(),
    val entities: Map<String, String> = emptyMap(),
    /** Skipped between a marker and what it corrects. */
    val prepositions: Set<String> = emptySet(),
    /** May follow a corrected day, name or time. */
    val connectors: Set<String> = emptySet(),
    val ordinals: List<Set<String>> = emptyList(),
    val numberWord: Set<String> = emptySet(),
    val numbers: List<Set<String>> = emptyList(),
) {
    /** [strong]: also corrects by repeating a word ("to John, no, to Mary"). [erases]: takes back the whole sentence. */
    class Marker(val words: List<String>, val strong: Boolean, val erases: Boolean = false)

    operator fun plus(o: Language) = Language(
        fillers + o.fillers, asides + o.asides, closedClass + o.closedClass, (commands + o.commands).sortedByDescending { it.first.size },
        determiners + o.determiners, (markers + o.markers).sortedByDescending { it.words.size }, entities + o.entities,
        prepositions + o.prepositions, connectors + o.connectors,
        merge(ordinals, o.ordinals), numberWord + o.numberWord, merge(numbers, o.numbers),
    )

    companion object {
        /** The speech of Hindi and Marathi speakers mixes in English, so their rules include the English ones. */
        fun of(code: String): Language = when (code.substringBefore('-').lowercase()) {
            "en" -> ENGLISH
            "hi" -> HINDI
            "mr" -> MARATHI
            else -> OTHER
        }

        private fun merge(a: List<Set<String>>, b: List<Set<String>>) =
            List(maxOf(a.size, b.size)) { a.getOrElse(it) { emptySet() } + b.getOrElse(it) { emptySet() } }

        private fun set(s: String) = s.trim().split(Regex("\\s+")).toSet()
        private fun phrases(s: String) = s.split('|').map { it.trim().split(' ') }
        private fun commands(vararg c: Pair<String, Mark>) = c.flatMap { (p, m) -> phrases(p).map { it to m } }.sortedByDescending { it.first.size }
        private fun markers(strong: String, weak: String, erase: String) =
            (phrases(strong).map { Marker(it, true) } + phrases(weak).map { Marker(it, false) } + phrases(erase).map { Marker(it, true, true) })
                .filter { it.words != listOf("") }.sortedByDescending { it.words.size }
        private fun entities(vararg e: Pair<String, String>) = e.flatMap { (type, words) -> set(words).map { it to type } }.toMap()

        private val OTHER = Language()

        private val ENGLISH = Language(
            fillers = set("um umm ummm uh uhh uhhh uhm erm er hmm hmmm mmm"),
            asides = phrases("you know|like|i mean|basically|sort of|kind of"),
            closedClass = set("the a an i to of in on at and but it we you he she they my your our their this if with for from was are be can will would could should i'm it's we're he's she's they're i'll we'll i've as by or not"),
            commands = commands(
                "new paragraph|next paragraph" to Mark.PARAGRAPH,
                "new line|next line|newline" to Mark.LINE,
                "full stop|period" to Mark.FULL_STOP,
                "comma" to Mark.COMMA,
                "question mark" to Mark.QUESTION,
                "exclamation mark|exclamation point" to Mark.EXCLAMATION,
                "semicolon|semi colon" to Mark.SEMICOLON,
                "colon" to Mark.COLON,
                "dot dot dot|ellipsis" to Mark.ELLIPSIS,
                "open quote|open quotes|begin quote" to Mark.OPEN_QUOTE,
                "close quote|close quotes|end quote|unquote" to Mark.CLOSE_QUOTE,
                "open bracket|open parenthesis|open parentheses" to Mark.OPEN_BRACKET,
                "close bracket|close parenthesis|close parentheses" to Mark.CLOSE_BRACKET,
                "dash" to Mark.DASH,
                "hyphen" to Mark.HYPHEN,
                "bullet point|new bullet|next bullet" to Mark.BULLET,
            ),
            determiners = set("a an the this that these those each every any some no my your his her its our their another first last same whole per which what called word"),
            markers = markers(
                "no wait|wait no|no no|no sorry|oh sorry|sorry|i mean|or rather|make that|make it|correction|oops|no make that|no make it|sorry i mean|no i mean|i meant|sorry i meant",
                "actually|no|wait|rather|no actually|actually no|well actually",
                "scratch that|strike that|delete that",
            ),
            entities = entities(
                "day" to "monday tuesday wednesday thursday friday saturday sunday today tomorrow yesterday tonight mondays tuesdays wednesdays thursdays fridays saturdays sundays",
                "month" to "january february march april june july august september october november december",
                "part" to "morning afternoon evening night noon midnight",
                "number" to "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty seventy eighty ninety hundred",
                "color" to "red blue green yellow black white orange purple pink brown grey gray",
            ),
            prepositions = set("at on to by in for with from the it's it is let's do say around about"),
            connectors = set("at on in for with and to from by because if so around after before instead or but morning afternoon evening night please then when until next this through between near since"),
            ordinals = listOf(set("first firstly"), set("second secondly"), set("third thirdly"), set("fourth"), set("fifth"), set("sixth"), set("seventh")),
            numberWord = set("number point step"),
            numbers = listOf(set("one 1"), set("two 2"), set("three 3"), set("four 4"), set("five 5"), set("six 6"), set("seven 7"), set("eight 8"), set("nine 9")),
        )

        private val HINDI = ENGLISH + Language(
            fillers = set("उम उम्म अम अम्म उह हम्म अं अँ"),
            asides = phrases("मतलब|यानी|matlab|yaani"),
            closedClass = set("मैं हम वो वह यह ये को का की के में से पर कि है हैं और तो मुझे मेरा मेरी मेरे उसे"),
            commands = commands(
                "नया पैराग्राफ|नया पैरा|नया अनुच्छेद|नया paragraph" to Mark.PARAGRAPH,
                "नई लाइन|नयी लाइन|नई पंक्ति|अगली लाइन|नई line|अगली line|न्यू लाइन" to Mark.LINE,
                "पूर्ण विराम|पूर्णविराम|फुल स्टॉप|फुलस्टॉप" to Mark.FULL_STOP,
                "कॉमा|कोमा|अल्पविराम|अल्प विराम" to Mark.COMMA,
                "प्रश्न चिह्न|प्रश्नचिह्न|प्रश्न चिन्ह|प्रश्नचिन्ह|क्वेश्चन मार्क" to Mark.QUESTION,
                "विस्मयादिबोधक चिह्न|विस्मयादिबोधक चिन्ह" to Mark.EXCLAMATION,
                "बुलेट पॉइंट" to Mark.BULLET,
            ),
            determiners = set("एक इस उस यह वह ये वो हर कोई किसी"),
            markers = markers("नहीं नहीं|नहीं सॉरी|सॉरी|माफ़ कीजिए|माफ कीजिए|मेरा मतलब|मेरा मतलब है|नहीं sorry|नहीं actually", "नहीं|एक्चुअली|असल में|बल्कि", ""),
            entities = entities(
                "day" to "सोमवार मंगलवार बुधवार गुरुवार बृहस्पतिवार शुक्रवार शनिवार रविवार इतवार आज कल परसों मंडे ट्यूज़डे वेडनेसडे थर्सडे फ्राइडे सैटरडे संडे",
                "part" to "सुबह दोपहर शाम रात",
                "number" to "एक दो तीन चार पांच पाँच छह छः सात आठ नौ दस ग्यारह बारह पंद्रह बीस पच्चीस तीस चालीस पचास सौ",
                "color" to "लाल नीला हरा पीला काला सफेद सफ़ेद",
            ),
            connectors = set("को का की के में से पर बजे और तक तो है हैं था सुबह दोपहर शाम रात"),
            ordinals = listOf(set("पहला पहली पहले"), set("दूसरा दूसरी"), set("तीसरा तीसरी"), set("चौथा चौथी"), set("पांचवां पाँचवाँ")),
            numberWord = set("नंबर"),
            numbers = listOf(set("एक १"), set("दो २"), set("तीन ३"), set("चार ४"), set("पांच पाँच ५"), set("छह ६"), set("सात ७")),
        )

        private val MARATHI = ENGLISH + Language(
            fillers = set("अं अँ अम्म हम्म उम्म"),
            asides = phrases("म्हणजे"),
            closedClass = set("मी आम्ही तो ती ते हे हा ही आणि की आहे आहेत मला माझा माझी माझे त्या या"),
            commands = commands(
                "नवीन परिच्छेद|नवा परिच्छेद|नवीन पॅराग्राफ" to Mark.PARAGRAPH,
                "नवीन ओळ|नवी ओळ|पुढची ओळ|नवीन लाइन|नवीन लाईन" to Mark.LINE,
                "पूर्ण विराम|पूर्णविराम|फुल स्टॉप" to Mark.FULL_STOP,
                "स्वल्पविराम|स्वल्प विराम|कॉमा" to Mark.COMMA,
                "प्रश्नचिन्ह|प्रश्न चिन्ह|प्रश्नचिह्न" to Mark.QUESTION,
                "उद्गारचिन्ह|उद्गार चिन्ह" to Mark.EXCLAMATION,
                "बुलेट पॉइंट" to Mark.BULLET,
            ),
            determiners = set("एक हा ही हे तो ती ते त्या या प्रत्येक"),
            markers = markers("नाही नाही|सॉरी|माफ करा|नाही sorry|नाही सॉरी", "नाही|खरं तर|अॅक्च्युअली", ""),
            entities = entities(
                "day" to "सोमवार मंगळवार बुधवार गुरुवार शुक्रवार शनिवार रविवार सोमवारी मंगळवारी बुधवारी गुरुवारी शुक्रवारी शनिवारी रविवारी आज उद्या काल परवा",
                "part" to "सकाळी दुपारी संध्याकाळी रात्री",
                "number" to "एक दोन तीन चार पाच सहा सात आठ नऊ दहा अकरा बारा पंधरा वीस तीस चाळीस पन्नास शंभर",
            ),
            connectors = set("ला चा ची चे वाजता वाजेपर्यंत आणि पर्यंत सकाळी दुपारी संध्याकाळी रात्री"),
            ordinals = listOf(set("पहिला पहिली पहिले"), set("दुसरा दुसरी दुसरे"), set("तिसरा तिसरी तिसरे"), set("चौथा चौथी चौथे")),
            numberWord = set("नंबर क्रमांक"),
            numbers = listOf(set("एक १"), set("दोन २"), set("तीन ३"), set("चार ४"), set("पाच ५")),
        )

        /** English words written small inside a sentence: only these are changed when a sentence start disappears. */
        val COMMON: Set<String> = set(
            "the a an to of in on at and but it we you he she they my your our their this that these those if with for from was were are be can will would could should as by or not so then there here what when where which who why how is do does did have has had let please just also because after before while until some any all more no yes maybe about into over now today tomorrow tonight yesterday send call make take get go come see tell ask give need want think know",
        )
    }
}
