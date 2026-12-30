package app.whispr.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class TranslationTest {
    private val models = File("../models-cache/translate")
    private fun model(pair: String): TranslationModel {
        val d = File(models, pair)
        assumeTrue("no $pair model on this computer", d.isDirectory)
        return TranslationModel(File(d, "model"), File(d, "vocab"), 4)
    }

    @Test fun vocabularyCutsAndJoins() {
        val f = File(models, "enhi/vocab")
        assumeTrue(f.isFile)
        val v = Vocabulary(f.readBytes())
        for (s in listOf("Hello, how are you?", "मुझे कल ऑफ़िस जाना है।", "Price: ₹2,500 (approx.)", "smile 😀 ok")) assertEquals(s, v.decode(v.encode(s)))
        assertEquals("a b", v.decode(v.encode("  a \t b ")))
        assertEquals(0, v.encode(" ").size)
    }

    @Test fun sentences() {
        assertEquals(listOf("One.", "Two?", "Three"), TranslationModel.sentences("One. Two? Three"))
        assertEquals(listOf("यह एक है।", "यह दो है।"), TranslationModel.sentences("यह एक है। यह दो है।"))
        assertEquals(listOf("At 3.30 PM"), TranslationModel.sentences("At 3.30 PM"))
        val long = "word, ".repeat(200).trim()
        assertEquals(long.replace(" ", ""), TranslationModel.sentences(long).also { l -> assertTrue(l.all { it.length <= 400 }) }.joinToString("").replace(" ", ""))
    }

    @Test fun keepsLinesAndLists() = model("enhi").use { m ->
        val t = m.translate("Buy:\n- milk\n- bread\n\nThank you.")!!.lines()
        assertEquals(5, t.size)
        assertTrue(t.toString(), t[1].startsWith("- ") && t[2].startsWith("- ") && t[3].isEmpty())
        println(t)
    }

    @Test fun cancels() = model("enhi").use { m ->
        m.cancel(true)
        assertNull(m.translate("Hello."))
        m.cancel(false)
        assertTrue(m.translate("Hello.")!!.isNotEmpty())
    }

    @Test fun translatesHindiAndMarathiToEnglish() {
        model("hien").use { m ->
            val hi = m.translate("नमस्ते, आप कैसे हैं?")!!
            assertTrue("unexpected hi->en: $hi", hi.contains("how are you", ignoreCase = true))
            val hinglish = m.translate("मुझे कल office जाना है और एक important meeting attend करनी है.")!!
            assertTrue("unexpected hinglish->en: $hinglish", hinglish.contains("office", ignoreCase = true) && hinglish.contains("meeting", ignoreCase = true))
        }
        model("mren").use { m ->
            val mr = m.translate("तुम्ही कसे आहात?")!!
            assertTrue("unexpected mr->en: $mr", mr.contains("how are you", ignoreCase = true))
            assertEquals("Yes.", m.translate("हो."))
            assertEquals("No.", m.translate("नाही."))
        }
    }

    @Test fun refusesOtherFiles() {
        assumeTrue(File(models, "enhi/vocab").isFile)
        try {
            TranslationModel(File(models, "enhi/vocab"), File(models, "enhi/vocab"), 1)
            throw AssertionError("accepted")
        } catch (_: EngineException) {}
    }

    /** Translates the sentences in <dir>/<pair>.src with <dir>/m/<pair>, for comparison with human translations. */
    @Test fun quality() {
        val dir = System.getProperty("whispr.sentences").orEmpty()
        assumeTrue(dir.isNotEmpty())
        for (d in File(dir, "m").listFiles()!!.sorted()) {
            val src = File(dir, "${d.name}.src").takeIf { it.isFile } ?: continue
            try {
                TranslationModel(File(d, "model"), File(d, "vocab"), 4).use { m ->
                    val t = System.nanoTime()
                    val lines = src.readLines()
                    File(dir, "${d.name}.out").writeText(lines.joinToString("\n") { m.translate(it)!!.replace('\n', ' ') })
                    File(dir, "times.txt").appendText("${d.name} ${(System.nanoTime() - t) / 1_000_000 / lines.size} ms\n")
                }
            } catch (e: EngineException) {
                File(dir, "times.txt").appendText("${d.name} ${e.message}\n")
            }
        }
    }
}
