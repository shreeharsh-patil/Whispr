package app.whispr.dictation

import app.whispr.speech.Transcript

/** What the bubble shows. */
sealed interface DictationState {
    data object Idle : DictationState
    /** [since]: elapsedRealtime at the start. [language]: what is being heard, once known. */
    data class Listening(val since: Long, val transcript: Transcript = Transcript(), val language: String = "") : DictationState
    data class Processing(val transcript: Transcript, val language: String = "") : DictationState
    data class Success(val how: Delivery) : DictationState
    data class Failure(val why: Trouble) : DictationState
}

/** Where the text went. */
enum class Delivery {
    INSERTED, COPIED, NOTHING_HEARD,
    /** Inserted in the language it was spoken in, though a translation was wanted. */
    NOT_TRANSLATED,
}

enum class Trouble { NO_MIC_PERMISSION, MIC_BUSY, MIC_BLOCKED, NO_PACK, PACK_DAMAGED, ENGINE }

sealed interface Event {
    data class Start(val now: Long, val language: String = "") : Event
    data object Stop : Event
    data object Cancel : Event
    data class Heard(val transcript: Transcript, val language: String) : Event
    data class Result(val text: String) : Event
    data class Delivered(val how: Delivery) : Event
    data class Failed(val why: Trouble) : Event
    /** The success or failure has been shown long enough. */
    data object Shown : Event
}

enum class Effect { BEGIN, END_AUDIO, DELIVER, DISCARD, SHOW_BRIEFLY, SHOW_LONGER }

/** The life of a dictation, without any Android in it. Events that make no sense in a state change nothing. */
object Machine {
    fun next(s: DictationState, e: Event): Pair<DictationState, List<Effect>> = when (e) {
        is Event.Start -> when (s) {
            is DictationState.Listening, is DictationState.Processing -> s to emptyList()
            else -> DictationState.Listening(e.now, language = e.language) to listOf(Effect.BEGIN)
        }
        Event.Stop -> if (s is DictationState.Listening) DictationState.Processing(s.transcript, s.language) to listOf(Effect.END_AUDIO) else s to emptyList()
        Event.Cancel -> when (s) {
            is DictationState.Listening, is DictationState.Processing -> DictationState.Idle to listOf(Effect.DISCARD)
            else -> DictationState.Idle to emptyList()
        }
        is Event.Heard -> when (s) {
            is DictationState.Listening -> s.copy(transcript = e.transcript, language = e.language) to emptyList()
            is DictationState.Processing -> s.copy(transcript = e.transcript, language = e.language.ifEmpty { s.language }) to emptyList()
            else -> s to emptyList()
        }
        is Event.Result -> when (s) {
            is DictationState.Processing -> if (e.text.isBlank()) DictationState.Success(Delivery.NOTHING_HEARD) to listOf(Effect.SHOW_BRIEFLY) else s to listOf(Effect.DELIVER)
            else -> s to emptyList()
        }
        is Event.Delivered -> if (s is DictationState.Processing) DictationState.Success(e.how) to listOf(if (e.how == Delivery.INSERTED) Effect.SHOW_BRIEFLY else Effect.SHOW_LONGER) else s to emptyList()
        is Event.Failed -> when (s) {
            is DictationState.Listening, is DictationState.Processing -> DictationState.Failure(e.why) to listOf(Effect.DISCARD, Effect.SHOW_LONGER)
            else -> s to emptyList()
        }
        Event.Shown -> if (s is DictationState.Success || s is DictationState.Failure) DictationState.Idle to emptyList() else s to emptyList()
    }
}
