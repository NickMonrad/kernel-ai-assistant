package com.kernel.ai.core.voice

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Both engines pair SpeakingStopped with SpeakingStarted through this gate (#1873 SF1), and deliver the pair in decision
 * order (#2326). The engines themselves need Android services and native runners, so these tests pin the rule.
 */
class SpeakingStopGateTest {

    @Test
    fun `stop is claimed once for the reply that started`() {
        val gate = SpeakingStopGate {}
        gate.markStarted(1L, started("one"))

        assertTrue(gate.claimStopped(1L))
        assertFalse(gate.claimStopped(1L))
    }

    @Test
    fun `stop without a started reply is never claimed`() {
        val gate = SpeakingStopGate {}

        assertFalse(gate.claimStopped(1L))
    }

    @Test
    fun `stale unwind after the next reply started claims nothing`() {
        val gate = SpeakingStopGate {}
        gate.markStarted(1L, started("one"))
        gate.markStarted(2L, started("two")) // reply 2 emitted SpeakingStarted before reply 1 unwound

        assertFalse(gate.claimStopped(1L))
        assertTrue(gate.claimStopped(2L))
    }

    @Test
    fun `stale unwind cannot end the newer reply's speech`() {
        val gate = SpeakingStopGate {}
        gate.markStarted(1L, started("one"))
        gate.markStarted(2L, started("two"))
        gate.claimStopped(1L)

        // Reply 2 is still speaking: its own stop is still owed.
        assertTrue(gate.claimStopped(2L))
    }

    @Test
    fun `a claimed reply cannot claim again after a new reply starts`() {
        val gate = SpeakingStopGate {}
        gate.markStarted(1L, started("one"))
        assertTrue(gate.claimStopped(1L))

        gate.markStarted(2L, started("two"))
        assertFalse(gate.claimStopped(1L))
        assertTrue(gate.claimStopped(2L))
    }

    @Test
    fun `events are delivered in decision order`() {
        val delivered = mutableListOf<VoiceOutputEvent>()
        val gate = SpeakingStopGate { delivered += it }

        gate.markStarted(1L, started("one"))
        gate.claimStopped(1L)
        gate.markStarted(2L, started("two"))
        gate.claimStopped(2L)

        assertEquals(listOf(started("one"), VoiceOutputEvent.SpeakingStopped, started("two"), VoiceOutputEvent.SpeakingStopped), delivered)
    }

    @Test
    fun `a claim and a start made while another thread delivers are queued behind that delivery`() {
        val delivered = Collections.synchronizedList(mutableListOf<VoiceOutputEvent>())
        val deliveringOne = CountDownLatch(1)
        val releaseOne = CountDownLatch(1)
        val gate = SpeakingStopGate { event ->
            if (event == started("one")) {
                deliveringOne.countDown()
                releaseOne.await(5, TimeUnit.SECONDS)
            }
            delivered += event
        }
        val deliverer = Thread { gate.markStarted(1L, started("one")) }.apply { start() }
        assertTrue(deliveringOne.await(5, TimeUnit.SECONDS))

        // Reply one's unwind and reply two's start are decided while reply one's start is still being delivered.
        assertTrue(gate.claimStopped(1L))
        gate.markStarted(2L, started("two"))
        releaseOne.countDown()
        deliverer.join(5_000)

        assertEquals(listOf(started("one"), VoiceOutputEvent.SpeakingStopped, started("two")), delivered.toList())
    }

    @Test
    fun `a call made during delivery is queued and does not deadlock`() {
        val delivered = mutableListOf<VoiceOutputEvent>()
        lateinit var gate: SpeakingStopGate
        gate = SpeakingStopGate { event ->
            delivered += event
            if (event == started("one")) {
                gate.claimStopped(1L)
                gate.markStarted(2L, started("two"))
            }
        }

        gate.markStarted(1L, started("one"))

        assertEquals(listOf(started("one"), VoiceOutputEvent.SpeakingStopped, started("two")), delivered)
    }

    @Test
    fun `a call from another thread during delivery returns without waiting for the delivery`() {
        val deliveringOne = CountDownLatch(1)
        val releaseOne = CountDownLatch(1)
        val gate = SpeakingStopGate { event ->
            if (event == started("one")) {
                deliveringOne.countDown()
                releaseOne.await(5, TimeUnit.SECONDS)
            }
        }
        val deliverer = Thread { gate.markStarted(1L, started("one")) }.apply { start() }
        assertTrue(deliveringOne.await(5, TimeUnit.SECONDS))

        val caller = Thread { gate.claimStopped(1L) }.apply { start() }
        caller.join(5_000)
        val callerReturned = !caller.isAlive
        releaseOne.countDown()
        deliverer.join(5_000)

        assertTrue(callerReturned, "claimStopped waited for a delivery that was still running")
    }

    private fun started(text: String) = VoiceOutputEvent.SpeakingStarted(text)
}
