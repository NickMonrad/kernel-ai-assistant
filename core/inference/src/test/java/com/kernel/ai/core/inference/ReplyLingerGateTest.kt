package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReplyLingerGateTest {
    private class FakeDelays {
        class Pending(val delayMs: Long, val action: () -> Unit, var cancelled: Boolean = false)

        val pending = mutableListOf<Pending>()

        fun schedule(delayMs: Long, action: () -> Unit): CancelDelayed {
            val item = Pending(delayMs, action)
            pending += item
            return CancelDelayed { item.cancelled = true }
        }

        /** Fires the most recent live action with [delayMs] (any delay when null), as the main handler would. */
        fun fireLive(delayMs: Long? = null) {
            val live = pending.last { !it.cancelled && (delayMs == null || it.delayMs == delayMs) }
            live.cancelled = true
            live.action()
        }
    }

    private var screenOff = true
    private var stops = 0
    private val delays = FakeDelays()
    private val gate = ReplyLingerGate(
        lingerMs = LINGER_MS,
        handoffMs = HANDOFF_MS,
        maxSpeechHoldMs = TEST_SPEECH_HOLD_MS,
        isScreenOffOrLocked = { screenOff },
        schedule = delays::schedule,
        stopService = { stops++ },
        log = {},
    )

    @Test
    fun `a live handoff reports live until it ends`() {
        val seq = gate.onHandoffStart()

        assertTrue(gate.isHandoffLive(seq))
        gate.onHandoffEnd(seq)
        assertFalse(gate.isHandoffLive(seq))
    }

    @Test
    fun `a refused handoff start reports not live, as the foreground start failure leaves it (#2389)`() {
        // startVoiceHandoff ends the hold at once when the OS refuses the start; the returned seq is then not live.
        val seq = gate.onHandoffStart()
        gate.onHandoffEnd(seq)

        assertFalse(gate.isHandoffLive(seq))
    }

    @Test
    fun `no-handoff sequence is never live`() {
        assertFalse(gate.isHandoffLive(InferenceGenerationService.NO_HANDOFF))
    }

    @Test
    fun `completed reply ending screen-off lingers for the cap then stops`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)

        assertTrue(gate.isLingering)
        assertEquals(LINGER_MS, delays.pending.single().delayMs)
        assertEquals(0, stops)

        delays.fireLive()

        assertFalse(gate.isLingering)
        assertEquals(1, stops)
    }

    @Test
    fun `linger expiry does not stop the service when a new reply has started`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)
        // A reply starts while the linger is pending; the start cancels it, so nothing fires.
        gate.onReplyStart()

        assertFalse(gate.isLingering)
        assertTrue(delays.pending.single().cancelled)
        assertEquals(0, stops)

        // Even if the cancelled action were run, it must not stop a running reply.
        delays.pending.single().action()
        assertEquals(0, stops)
    }

    @Test
    fun `new reply start cancels a pending linger and the later end lingers again`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)

        assertEquals(2, delays.pending.size)
        assertTrue(delays.pending[0].cancelled)
        assertFalse(delays.pending[1].cancelled)

        delays.fireLive()
        assertEquals(1, stops)
    }

    @Test
    fun `cancel path stops at once and cancels any pending linger`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)
        gate.onReplyStart()

        gate.onReplyEnd(lingerAfterCompletion = false)

        assertEquals(1, stops)
        assertFalse(gate.isLingering)
    }

    @Test
    fun `reply ending with the screen on stops at once`() {
        screenOff = false
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)

        assertEquals(1, stops)
        assertTrue(delays.pending.isEmpty())
    }

    @Test
    fun `reply that did not complete normally stops at once with the screen off`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = false)

        assertEquals(1, stops)
        assertTrue(delays.pending.isEmpty())
    }

    @Test
    fun `internal generation ending during a reply linger leaves the linger to its deadline`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)

        // Chat title generation runs during the linger: it neither cancels nor ends the linger.
        gate.onInternalStart()
        assertTrue(gate.isLingering)
        gate.onInternalEnd()

        assertEquals(0, stops)
        assertTrue(gate.isLingering)
        assertFalse(delays.pending.single().cancelled)

        delays.fireLive()
        assertEquals(1, stops)
    }

    @Test
    fun `internal generation still running at the linger deadline does not stop the service early`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)
        gate.onInternalStart()

        delays.fireLive()
        assertEquals(0, stops)

        // The service stops when the internal generation ends, since no linger is left.
        gate.onInternalEnd()
        assertEquals(1, stops)
    }

    @Test
    fun `internal generation with no reply linger stops at once`() {
        gate.onInternalStart()
        gate.onInternalEnd()

        assertEquals(1, stops)
        assertTrue(delays.pending.isEmpty())
    }

    @Test
    fun `speech starting after the reply end replaces the linger and stops the service when it ends`() {
        screenOff = false
        gate.onReplyStart()
        // The screen turns off before the reply's speech starts.
        screenOff = true
        gate.onReplyEnd(lingerAfterCompletion = true)

        gate.onSpeechHeld(true)
        assertFalse(gate.isLingering)
        assertEquals(0, stops)

        // The service stops when the reply's speech ends, not at the old linger deadline.
        gate.onSpeechHeld(false)
        assertEquals(1, stops)
    }

    @Test
    fun `reply ending while its speech is still playing keeps the service until the speech ends`() {
        screenOff = false
        gate.onReplyStart()
        gate.onSpeechHeld(true)

        gate.onReplyEnd(lingerAfterCompletion = true)
        assertEquals(0, stops)

        gate.onSpeechHeld(false)
        assertEquals(1, stops)
    }

    @Test
    fun `speech ending while the reply still runs does not stop the service`() {
        gate.onReplyStart()
        gate.onSpeechHeld(true)
        gate.onSpeechHeld(false)

        assertEquals(0, stops)
    }

    @Test
    fun `speech during the linger stops the service when that speech ends, not at the linger deadline`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)
        gate.onSpeechHeld(true)
        gate.onSpeechHeld(false)

        assertEquals(1, stops)
        assertFalse(gate.isLingering)
    }

    @Test
    fun `locked reply ending during earlier speech keeps the service for the reply's speech`() {
        gate.onSpeechHeld(true) // earlier speech
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)

        // The earlier speech ends before this reply's speech starts: the pending linger must hold the service.
        gate.onSpeechHeld(false)
        assertEquals(0, stops)
        assertTrue(gate.isLingering)

        gate.onSpeechHeld(true) // this reply's speech starts
        assertFalse(gate.isLingering)
        assertEquals(0, stops)

        gate.onSpeechHeld(false)
        assertEquals(1, stops)
    }

    @Test
    fun `speech end dropped by an engine switch releases the hold at the cap`() {
        gate.onReplyStart()
        gate.onSpeechHeld(true)
        // The old engine's SpeakingStopped is dropped on an engine switch mid-speech: no speech end arrives.
        gate.onReplyEnd(lingerAfterCompletion = true)

        delays.fireLive(LINGER_MS)
        assertEquals(0, stops)

        delays.fireLive(TEST_SPEECH_HOLD_MS)
        assertEquals(1, stops)
    }

    @Test
    fun `a cap from an earlier speech start does not release a later speech hold`() {
        gate.onReplyStart()
        gate.onSpeechHeld(true)
        gate.onSpeechHeld(true)
        gate.onReplyEnd(lingerAfterCompletion = false)
        assertEquals(0, stops)

        // The first cap was cancelled by the second speech start; running it anyway must do nothing.
        delays.pending.first().action()
        assertEquals(0, stops)

        gate.onSpeechHeld(false)
        assertEquals(1, stops)
    }

    @Test
    fun `cap reached during a running reply defers the stop to the reply end`() {
        gate.onReplyStart()
        gate.onSpeechHeld(true)

        delays.fireLive(TEST_SPEECH_HOLD_MS)
        assertEquals(0, stops)

        gate.onReplyEnd(lingerAfterCompletion = false)
        assertEquals(1, stops)
    }

    @Test
    fun `voice handoff holds the service through a reply until its owner ends it`() {
        val seq = gate.onHandoffStart()
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = false)
        assertEquals(0, stops)

        gate.onHandoffEnd(seq)
        assertEquals(1, stops)
    }

    @Test
    fun `voice handoff cap stops the service when no reply starts`() {
        gate.onHandoffStart()

        delays.fireLive(HANDOFF_MS)
        assertEquals(1, stops)
    }

    @Test
    fun `service stops only when the last live voice handoff ends`() {
        val first = gate.onHandoffStart()
        val second = gate.onHandoffStart()

        gate.onHandoffEnd(first)
        assertEquals(0, stops)

        gate.onHandoffEnd(second)
        assertEquals(1, stops)
    }

    @Test
    fun `speech hold does not cancel a pending voice handoff`() {
        val seq = gate.onHandoffStart()
        gate.onSpeechHeld(true)
        gate.onSpeechHeld(false)
        assertEquals(0, stops)

        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = false)
        assertEquals(0, stops)

        gate.onHandoffEnd(seq)
        assertEquals(1, stops)
    }

    @Test
    fun `ending a voice handoff without a reply stops the service`() {
        val seq = gate.onHandoffStart()
        gate.onHandoffEnd(seq)
        assertEquals(1, stops)
    }

    @Test
    fun `ending a voice handoff while a reply runs keeps the service up until the reply ends`() {
        val seq = gate.onHandoffStart()
        gate.onReplyStart()
        gate.onHandoffEnd(seq)
        assertEquals(0, stops)

        gate.onReplyEnd(lingerAfterCompletion = false)
        assertEquals(1, stops)
    }

    @Test
    fun `starting a voice handoff cancels a pending linger`() {
        gate.onReplyStart()
        gate.onReplyEnd(lingerAfterCompletion = true)
        assertTrue(gate.isLingering)

        gate.onHandoffStart()

        assertFalse(gate.isLingering)
        assertTrue(delays.pending[0].cancelled)
        assertEquals(0, stops)

        // The cancelled linger deadline must not stop the service during the handoff.
        delays.pending[0].action()
        assertEquals(0, stops)
    }

    @Test
    fun `reply end without completion is deferred while a voice handoff is pending`() {
        val seq = gate.onHandoffStart()

        gate.onReplyEnd(lingerAfterCompletion = false)
        assertEquals(0, stops)

        gate.onHandoffEnd(seq)
        assertEquals(1, stops)
    }

    @Test
    fun `a newer voice handoff does not supersede an older one, and each owner ends only its own hold`() {
        val older = gate.onHandoffStart()
        val newer = gate.onHandoffStart()

        gate.onHandoffEnd(older)
        assertEquals(0, stops)
        assertTrue(gate.isHandoffPending)

        gate.onHandoffEnd(newer)
        assertEquals(1, stops)
    }

    @Test
    fun `ending the newer voice handoff first keeps the older one live`() {
        val older = gate.onHandoffStart()
        val newer = gate.onHandoffStart()

        gate.onHandoffEnd(newer)
        assertEquals(0, stops)
        assertTrue(gate.isHandoffPending)

        gate.onHandoffEnd(older)
        assertEquals(1, stops)
    }

    @Test
    fun `a later voice handoff's cap does not end an earlier hold`() {
        gate.onHandoffStart()
        gate.onHandoffStart()

        delays.fireLive(HANDOFF_MS)
        assertEquals(0, stops)
        assertTrue(gate.isHandoffPending)
    }

    @Test
    fun `ending the same voice handoff twice releases once`() {
        val seq = gate.onHandoffStart()
        gate.onHandoffEnd(seq)
        gate.onHandoffEnd(seq)
        assertEquals(1, stops)
    }

    @Test
    fun `an earlier voice handoff's cap does not end a later hold`() {
        gate.onHandoffStart()
        gate.onHandoffStart()

        delays.pending[0].action()
        assertEquals(0, stops)
        assertTrue(gate.isHandoffPending)
    }

    @Test
    fun `a finished turn does not release a newer voice handoff`() {
        val turnA = gate.onHandoffStart()
        gate.onReplyStart()
        gate.onHandoffStart()

        gate.onReplyEnd(lingerAfterCompletion = false)
        gate.onHandoffEnd(turnA)
        assertEquals(0, stops)
        assertTrue(gate.isHandoffPending)
    }

    @Test
    fun `a speech start re-arms the cap so the latest start sets the hold bound (#2327)`() {
        val productionDelays = FakeDelays()
        var productionStops = 0
        val productionGate = ReplyLingerGate(
            lingerMs = LINGER_MS,
            handoffMs = HANDOFF_MS,
            maxSpeechHoldMs = InferenceGenerationService.MAX_SPEECH_HOLD_MS,
            isScreenOffOrLocked = { true },
            schedule = productionDelays::schedule,
            stopService = { productionStops++ },
            log = {},
        )
        productionGate.onReplyStart()
        productionGate.onSpeechHeld(true) // Kokoro's audio starts.
        productionGate.onSpeechHeld(true) // Inflect's audio starts after the hand-off, inside the first cap.
        productionGate.onReplyEnd(lingerAfterCompletion = false)

        // The first cap was cancelled by the re-arm: running it anyway must not release the hold.
        productionDelays.pending.first().action()
        assertEquals(0, productionStops)
        // The live cap belongs to the latest start and has the production size.
        assertEquals(
            InferenceGenerationService.MAX_SPEECH_HOLD_MS,
            productionDelays.pending.last { !it.cancelled }.delayMs,
        )

        productionDelays.fireLive(InferenceGenerationService.MAX_SPEECH_HOLD_MS)
        assertEquals(1, productionStops)
    }

    private companion object {
        const val LINGER_MS = 30_000L
        const val TEST_SPEECH_HOLD_MS = 5 * 60_000L
        const val HANDOFF_MS = 60_000L
    }
}
