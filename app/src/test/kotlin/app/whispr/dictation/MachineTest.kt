package app.whispr.dictation

import app.whispr.speech.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MachineTest {
    private var state: DictationState = DictationState.Idle
    private fun send(e: Event): List<Effect> = Machine.next(state, e).also { state = it.first }.second

    @Test fun aWholeDictation() {
        assertEquals(listOf(Effect.BEGIN), send(Event.Start(5)))
        send(Event.Heard(Transcript("", "hello"), "en"))
        assertEquals(DictationState.Listening(5, Transcript("", "hello"), "en"), state)
        assertEquals(listOf(Effect.END_AUDIO), send(Event.Stop))
        send(Event.Heard(Transcript("Hello.", ""), "en"))
        assertEquals("Hello.", (state as DictationState.Processing).transcript.text)
        assertEquals(listOf(Effect.DELIVER), send(Event.Result("Hello.")))
        assertTrue(state is DictationState.Processing) // until it is in the field
        assertEquals(listOf(Effect.SHOW_BRIEFLY), send(Event.Delivered(Delivery.INSERTED)))
        send(Event.Shown)
        assertEquals(DictationState.Idle, state)
    }

    @Test fun cancellingThrowsEverythingAway() {
        send(Event.Start(0))
        assertEquals(listOf(Effect.DISCARD), send(Event.Cancel))
        assertEquals(DictationState.Idle, state)
        // what the engine had already sent comes too late
        assertEquals(emptyList<Effect>(), send(Event.Result("Hello.")))
        assertEquals(emptyList<Effect>(), send(Event.Delivered(Delivery.INSERTED)))
        assertEquals(DictationState.Idle, state)
        send(Event.Start(0)); send(Event.Stop)
        assertEquals(listOf(Effect.DISCARD), send(Event.Cancel))
        assertEquals(DictationState.Idle, state)
    }

    @Test fun aSecondStartChangesNothing() {
        send(Event.Start(1))
        assertEquals(emptyList<Effect>(), send(Event.Start(2)))
        assertEquals(1L, (state as DictationState.Listening).since)
        send(Event.Stop)
        assertEquals(emptyList<Effect>(), send(Event.Start(3)))
        assertEquals(emptyList<Effect>(), send(Event.Stop))
    }

    @Test fun startingAgainWhileTheTickIsShown() {
        send(Event.Start(0)); send(Event.Stop); send(Event.Result("a")); send(Event.Delivered(Delivery.COPIED))
        assertEquals(listOf(Effect.BEGIN), send(Event.Start(9)))
        send(Event.Shown) // the old tick's timer
        assertTrue(state is DictationState.Listening)
    }

    @Test fun silence() {
        send(Event.Start(0)); send(Event.Stop)
        assertEquals(listOf(Effect.SHOW_BRIEFLY), send(Event.Result(" ")))
        assertEquals(DictationState.Success(Delivery.NOTHING_HEARD), state)
    }

    @Test fun failures() {
        send(Event.Start(0))
        assertEquals(listOf(Effect.DISCARD, Effect.SHOW_LONGER), send(Event.Failed(Trouble.MIC_BUSY)))
        assertEquals(DictationState.Failure(Trouble.MIC_BUSY), state)
        send(Event.Failed(Trouble.ENGINE)) // only the first is of interest
        assertEquals(DictationState.Failure(Trouble.MIC_BUSY), state)
        send(Event.Shown)
        assertEquals(DictationState.Idle, state)
        assertEquals(emptyList<Effect>(), send(Event.Failed(Trouble.ENGINE)))
    }
}
