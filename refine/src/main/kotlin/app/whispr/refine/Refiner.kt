package app.whispr.refine

import kotlin.coroutines.cancellation.CancellationException

enum class Profile { GENERAL, MESSAGING, EMAIL, NOTES, PROFESSIONAL }

enum class FieldKind {
    TEXT,
    /** One line: no breaks and no lists. */
    SINGLE_LINE,
    /** Search boxes and addresses: a query, not a sentence. */
    QUERY,
}

/** A word of the user's. [spoken]: what the recogniser hears instead, if that is not simply the word itself. */
data class CustomWord(val written: String, val spoken: String = "")

data class RefineOptions(
    val language: String = "en",
    val profile: Profile = Profile.GENERAL,
    val field: FieldKind = FieldKind.TEXT,
    val punctuation: Boolean = true,
    val removeFillers: Boolean = true,
    val fixCorrections: Boolean = true,
    val spokenCommands: Boolean = true,
    val words: List<CustomWord> = emptyList(),
)

/**
 * A second opinion on the finished text, such as a small language model on the device. None ships with the app; one
 * that fails, or returns null, leaves the text as the rules made it.
 */
fun interface TextPolisher {
    suspend fun polish(text: String, options: RefineOptions): String?
}

/** Turns what was said into what was meant, by rules only: no text leaves the device or is made up. */
class Refiner(private val polisher: TextPolisher? = null) {
    private class Step(val on: (RefineOptions) -> Boolean, val run: Pass.() -> Unit)

    private val steps = listOf(
        Step({ it.spokenCommands }, Pass::spokenCommands),
        Step({ it.removeFillers }, Pass::fillers),
        Step({ it.removeFillers }, Pass::repeats),
        Step({ it.fixCorrections }, Pass::corrections),
        Step({ it.removeFillers }, Pass::asides),
        Step({ it.field == FieldKind.TEXT }, Pass::lists),
        Step({ true }, Pass::customWords),
        Step({ true }, Pass::profile),
        Step({ true }, Pass::marks),
        Step({ true }, Pass::capitals),
    )

    private val translatedSteps = listOf(
        Step({ true }, Pass::customWords),
        Step({ true }, Pass::profile),
        Step({ true }, Pass::marks),
        Step({ true }, Pass::capitals),
    )

    fun refine(text: String, options: RefineOptions = RefineOptions()): String {
        val tokens = tokenize(unpairedQuote(text.trim()))
        if (tokens.isEmpty()) return ""
        val pass = Pass(tokens, options, Language.of(options.language))
        for (s in steps) if (s.on(options)) s.run(pass)
        return render(pass.t).trim()
    }

    /** Formats translated output in the target language without re-applying spoken commands, fillers, or corrections. */
    fun refineTranslated(text: String, options: RefineOptions = RefineOptions()): String {
        val cleaned = text.replace('\u0964', if (options.language.startsWith("en")) '.' else '\u0964').trim()
        val tokens = tokenize(unpairedQuote(cleaned))
        if (tokens.isEmpty()) return ""
        val pass = Pass(tokens, options, Language.of(options.language))
        for (s in translatedSteps) if (s.on(options)) s.run(pass)
        return render(pass.t).trim()
    }

    suspend fun refineFully(text: String, options: RefineOptions = RefineOptions()): String {
        val ruled = refine(text, options)
        val p = polisher ?: return ruled
        if (ruled.isEmpty()) return ruled
        val polished = try {
            p.polish(ruled, options)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return polished?.trim()?.ifEmpty { null } ?: ruled
    }

    /** The recogniser sometimes ends on a quote mark that nothing opened. */
    private fun unpairedQuote(s: String) = if (s.endsWith('"') && s.count { it == '"' } % 2 == 1) s.dropLast(1).trimEnd() else s
}
