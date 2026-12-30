package app.whispr.refine

import org.junit.Assert.assertEquals
import org.junit.Test

class RefinerTest {
    private val refiner = Refiner()
    private fun check(said: String, want: String, o: RefineOptions = RefineOptions()) = assertEquals(want, refiner.refine(said, o))
    private val hi = RefineOptions("hi")
    private val mr = RefineOptions("mr")
    private val notes = RefineOptions(profile = Profile.NOTES)
    private val mail = RefineOptions(profile = Profile.EMAIL)
    private val chat = RefineOptions(profile = Profile.MESSAGING)

    @Test fun plainTextIsLeftAlone() {
        for (s in listOf(
            "Hello, this is a test.", "The trial period ended.", "She said \"yes\" at 3:30.", "It costs \$5.99, right?", "I like very very hot tea.",
            "We actually like Mondays.", "He had had enough.", "It is a new line of products.", "Delete that file.", "No, it is bad.",
            "We met Monday, actually Tuesday was better.", "I'm late, sorry, traffic was bad.", "Is it Monday? No, Tuesday.", "First we eat.", "Wait... what?",
            "Two and three make five.", "Make it blue.", "I know no one.",
        )) check(s, s)
    }

    @Test fun fillersGo() {
        check("Um, I think, uh, we should go.", "I think we should go.")
        check("It was, you know, fine.", "It was fine.")
        check("Do you know him?", "Do you know him?")
        check("It ends here, um.", "It ends here.")
        check("Um.", "")
        check("उम्म मैं कल आऊंगा.", "मैं कल आऊंगा.", hi)
        check("um dois três", "um dois três".replaceFirstChar { 'U' }, RefineOptions("pt")) // a word in Portuguese
        check("Um, I think.", "Um, I think.", RefineOptions(removeFillers = false))
    }

    @Test fun slipsGo() {
        check("I want to I want to go to the the shop.", "I want to go to the shop.")
        check("I wa- want it.", "I want it.")
        check("धीरे धीरे चलो.", "धीरे धीरे चलो.", hi)
        check("मैं मैं घर को को जा रहा हूं.", "मैं घर को जा रहा हूं.", hi)
    }

    @Test fun correctionsReplaceTheSameKindOfThing() {
        check("I want to meet Monday, actually Tuesday.", "I want to meet Tuesday.")
        check("I want to meet Monday, actually Tuesday, at 3:30 PM.", "I want to meet Tuesday at 3:30 PM.")
        check("I want to meet Monday actually Tuesday", "I want to meet Tuesday")
        check("I want to meet Monday. Actually, Tuesday.", "I want to meet Tuesday.")
        check("Let's meet on Monday, no wait, on Friday.", "Let's meet on Friday.")
        check("Call me at 3 PM, no, 4 PM.", "Call me at 4 PM.")
        check("Call me at 3 PM, no, 4.", "Call me at 4 PM.")
        check("I need two, no, three tickets.", "I need three tickets.")
        check("I need two tickets, sorry, three tickets for Sunday.", "I need three tickets for Sunday.")
        check("Send it to John, I mean, Mary.", "Send it to Mary.")
        check("Send it to John, no no, to my brother.", "Send it to my brother.")
        check("See you Monday at the office, actually Tuesday.", "See you Tuesday at the office.")
        check("मुझे सोमवार, नहीं नहीं, मंगलवार को मिलना है.", "मुझे मंगलवार को मिलना है.", hi)
        check("मुझे Monday, actually Tuesday को मिलना है.", "मुझे Tuesday को मिलना है.", hi)
        check("आपण सोमवारी, नाही, मंगळवारी भेटू.", "आपण सोमवारी, नाही, मंगळवारी भेटू.", mr) // unsure: kept as said
        check("आपण सोमवारी, सॉरी, मंगळवारी दुपारी भेटू.", "आपण मंगळवारी दुपारी भेटू.", mr)
        check("I want to meet Monday, actually Tuesday.", "I want to meet Monday, actually Tuesday.", RefineOptions(fixCorrections = false))
    }

    @Test fun takingBackASentence() {
        check("The cat is black. The dog is white, scratch that. The bird is blue.", "The cat is black. The bird is blue.")
        check("The cat is black. Scratch that. The bird is blue.", "The bird is blue.")
        check("The cat is black, scratch that", "")
    }

    @Test fun spokenPunctuation() {
        check("Dear team comma new line see you soon exclamation mark", "Dear team,\nSee you soon!")
        check("Are you there question mark", "Are you there?")
        check("It is done period We can go", "It is done. We can go")
        check("One new paragraph two.", "One\n\nTwo.")
        check("It is well hyphen known.", "It is well-known.")
        check("He said open quote hello close quote.", "He said \"hello\".")
        check("One new line two.", "One two.", RefineOptions(field = FieldKind.SINGLE_LINE))
        check("मैं आ रहा हूं पूर्ण विराम नई लाइन तुम कहां हो प्रश्न चिह्न", "मैं आ रहा हूं.\nतुम कहां हो?", hi)
        check("मी येतो पूर्णविराम", "मी येतो।", RefineOptions("mr-Deva"))
        check("Put a comma here.", "Put a comma here.")
    }

    @Test fun lists() {
        check("I need three things, number one milk, number two eggs and number three bread.", "I need three things:\n1. Milk\n2. Eggs\n3. Bread")
        check("Bullet point buy milk bullet point call mom.", "- Buy milk\n- Call mom.")
        check("First, call Sam. Second, pay rent.", "1. Call Sam\n2. Pay rent", notes)
        check("First, call Sam. Second, pay rent.", "First, call Sam. Second, pay rent.")
    }

    @Test fun profiles() {
        check("See you soon.", "See you soon", chat)
        check("See you soon. Bring cake.", "See you soon. Bring cake.", chat)
        check("Are you coming?", "Are you coming?", chat)
        check("I'm gonna be late, yeah.", "I'm going to be late, yes.", RefineOptions(profile = Profile.PROFESSIONAL))
        check("Hi John, I will send the report tomorrow. Best regards, Sam.", "Hi John,\n\nI will send the report tomorrow.\n\nBest regards,\nSam", mail)
        check("weather in Pune.", "weather in Pune", RefineOptions(field = FieldKind.QUERY))
    }

    @Test fun marksCanBeTurnedOff() {
        val off = RefineOptions(punctuation = false)
        check("Well, it works.", "Well it works", off)
        check("Is it done question mark", "Is it done?", off)
        check("It costs 5.99.", "It costs 5.99", off)
    }

    @Test fun customWords() {
        val o = RefineOptions(words = listOf(CustomWord("KiteOffice"), CustomWord("Siobhan", "shivawn"), CustomWord("iPhone")))
        check("Open kite office, please.", "Open KiteOffice, please.", o)
        check("Ask Shivawn.", "Ask Siobhan.", o)
        check("iphone users.", "iPhone users.", o)
    }

    @Test fun strayQuoteGoes() {
        check("It is done.\"", "It is done.")
        check("He said \"done.\"", "He said \"done.\"")
    }

    @Test fun capitals() {
        check("um, so i went. it was fun", "So I went. It was fun")
        check("एक दो.", "एक दो.", hi)
    }

    @Test fun refineTranslatedAppliesTargetRulesWithoutDeletingTranslatedWords() {
        val custom = RefineOptions(language = "en", words = listOf(CustomWord("Shreeharsh", "Sri Harsha")))
        assertEquals("My name is Shreeharsh.", refiner.refineTranslated("My name is Sri Harsha।", custom))
        assertEquals("Good.", refiner.refineTranslated("good.", RefineOptions("en")))
        assertEquals("Yes", refiner.refineTranslated("Yes.", chat))
        assertEquals("No, actually it is Monday period.", refiner.refineTranslated("No, actually it is Monday period.", RefineOptions("en")))
        assertEquals("I think so", refiner.refineTranslated("i think so.", RefineOptions("en", punctuation = false)))
        assertEquals("Weather in Pune", refiner.refineTranslated("Weather in Pune.", RefineOptions("en", field = FieldKind.QUERY)))
    }

    @Test fun nothingIn() { check("", ""); check("  ", ""); check("...", "") }
}
