package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The streamed hold of a voice reply (#2265): chunks queue and release while the reply is still generating. */
class VoicePresynthesisTest {
    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private val queued = mutableListOf<String>()
    private val releases = mutableListOf<String>()
    private var heldPlaybackEnded = false
    private var heldPlaybackStarted = false
    private var cancels = 0
    private val held = object : VoiceOutputStreamingSession {
        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            queued += text
            return VoiceOutputResult.Spoken
        }

        override suspend fun release(request: VoiceSpeakRequest): Boolean {
            releases += request.text
            return true
        }

        override val playbackEnded: Boolean get() = heldPlaybackEnded
        override val playbackStarted: Boolean get() = heldPlaybackStarted

        override suspend fun cancel() {
            cancels++
        }
    }
    private val controller: VoiceOutputController = mockk {
        coEvery { openPreSynthesisedSession(any()) } returns held
    }

    private val first = "Tides come from the Moon's gravity, which pulls the oceans toward it."
    private val second = " The Sun adds its own pull, about half as strong, so spring tides form when they line up."

    @Test
    fun `the first sentence is queued and released before the reply has finished streaming`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()

        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        val expected = streamedSpeechChunks("$first Sun")
        assertEquals(1, expected.size)
        assertEquals(expected, queued)
        assertEquals(expected, releases)
        presynthesis.discard()
        advanceUntilIdle()
    }

    /** #3167: the confirmed reply starts with the line of the command, so the streamed chunks have to as well. */
    @Test
    fun `the line of a command that ran is spoken first and only once`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        val lead = "The torch is off."
        presynthesis.startTurn(lead = lead)

        presynthesis.onStreamedText(first + second, eligible = true, toolCalled = false)
        advanceUntilIdle()
        val taken = presynthesis.take()

        assertTrue(queued.first().startsWith(lead), "$queued")
        assertEquals(streamedSpeechChunks("$lead $first$second"), queued)
        assertEquals(queued, taken?.streamedChunks)
    }

    /** #3187: "I haven't sent anything." comes when the claim is read, after the first sentence was spoken. */
    @Test
    fun `a line that comes late ends the streamed speech, so the whole reply is spoken from its start`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        presynthesis.onStreamedText("I haven't sent anything.\n\n$first$second Done", eligible = true, toolCalled = false)
        advanceUntilIdle()

        assertEquals(streamedSpeechChunks("$first Sun"), queued)
        assertEquals(1, cancels)
        assertNull(presynthesis.take())
    }

    @Test
    fun `later sentences queue in order and the session is released only once`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        presynthesis.onStreamedText("$first$second Done", eligible = true, toolCalled = false)
        advanceUntilIdle()

        assertEquals(streamedSpeechChunks("$first$second Done"), queued)
        assertEquals(1, releases.size)
        presynthesis.discard()
        advanceUntilIdle()
    }

    @Test
    fun `take hands the confirmed reply the chunks already queued`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first$second Done", eligible = true, toolCalled = false)
        advanceUntilIdle()

        val taken = presynthesis.take()

        assertEquals(streamedSpeechChunks("$first$second Done"), taken?.streamedChunks)
        assertEquals(held, taken?.session)
    }

    @Test
    fun `take after the held playback ended hands over the chunks without a session`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first$second Done", eligible = true, toolCalled = false)
        advanceUntilIdle()
        heldPlaybackEnded = true

        val taken = presynthesis.take()

        assertNull(taken?.session)
        assertEquals(streamedSpeechChunks("$first$second Done"), taken?.streamedChunks)
    }

    @Test
    fun `a stopped turn does not start a new hold from later text`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        presynthesis.discard()
        presynthesis.onStreamedText("$first$second Done", eligible = true, toolCalled = false)
        advanceUntilIdle()

        assertNull(presynthesis.take())
        coVerify(exactly = 1) { controller.openPreSynthesisedSession(any()) }
    }

    @Test
    fun `dropping a released hold that is still playing flags its late stop once`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()
        heldPlaybackStarted = true

        presynthesis.discard()

        assertTrue(presynthesis.consumeStaleStop())
        assertFalse(presynthesis.consumeStaleStop())
    }

    @Test
    fun `dropping a hold whose playback already ended flags no stop`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()
        heldPlaybackEnded = true

        presynthesis.discard()

        assertFalse(presynthesis.consumeStaleStop())
    }

    @Test
    fun `dropping a released hold that never started playing flags no stop`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        presynthesis.discard()
        advanceUntilIdle()

        assertFalse(presynthesis.consumeStaleStop())
    }

    @Test
    fun `cancelling a taken session that is still playing flags its late stop once`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()
        heldPlaybackStarted = true

        val taken = presynthesis.take()
        presynthesis.cancelTaken(checkNotNull(taken?.session))

        assertEquals(1, cancels)
        assertTrue(presynthesis.consumeStaleStop())
        assertFalse(presynthesis.consumeStaleStop())
    }

    @Test
    fun `a claim in the streamed reply holds nothing, so no sentence is spoken before the guard rejects it`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()

        presynthesis.onStreamedText("$first I've set the timer. Done", eligible = true, toolCalled = false)
        advanceUntilIdle()

        coVerify(exactly = 0) { controller.openPreSynthesisedSession(any()) }
        assertTrue(queued.isEmpty())
        assertFalse(presynthesis.isReleased)
    }

    @Test
    fun `a tool call after a released sentence cancels the hold and leaves the turn with no hold`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn()
        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        presynthesis.onStreamedText("$first$second Done", eligible = true, toolCalled = true)
        advanceUntilIdle()

        assertEquals(1, cancels)
        assertFalse(presynthesis.isReleased)
        assertNull(presynthesis.take())
    }

    @Test
    fun `no chunk is queued while the device is at SEVERE heat, and the reply is spoken on confirmation (#2324)`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this) { true }
        presynthesis.startTurn()

        presynthesis.onStreamedText("$first Sun", eligible = true, toolCalled = false)
        advanceUntilIdle()

        assertTrue(queued.isEmpty())
        assertTrue(releases.isEmpty())
        presynthesis.discard()
    }

    @Test
    fun `a streamed data-change claim holds nothing when the user asked for a change (#2864)`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn(userAskedForDataChange = true)

        presynthesis.onStreamedText("Done, I've forgotten your test pet's name, and it is gone from my memory for good now. Anything else?", eligible = true, toolCalled = false)
        advanceUntilIdle()

        assertTrue(queued.isEmpty())
        assertTrue(releases.isEmpty())
        presynthesis.discard()
    }

    @Test
    fun `the same streamed sentence is held when the user asked for no change (#2864)`() = runTest {
        val presynthesis = VoicePresynthesis(controller, this)
        presynthesis.startTurn(userAskedForDataChange = false)

        presynthesis.onStreamedText("Done, I've forgotten your test pet's name, and it is gone from my memory for good now. Anything else?", eligible = true, toolCalled = false)
        advanceUntilIdle()

        assertTrue(queued.isNotEmpty())
        presynthesis.discard()
    }

    /** #2956: a true claim of a memory save may be spoken early. Any other claim may not, and nor may this one with no save. */
    @Test
    fun `a claim of a memory save streams only when the memory was stored`() = runTest {
        suspend fun streams(text: String, saved: Boolean): Boolean {
            queued.clear()
            val presynthesis = VoicePresynthesis(controller, this)
            presynthesis.startTurn(userAskedForDataChange = true, savedMemory = "my gate code is 7719".takeIf { saved })
            presynthesis.onStreamedText("$text Stay", eligible = true, toolCalled = false)
            advanceUntilIdle()
            presynthesis.discard()
            advanceUntilIdle()
            return queued.isNotEmpty()
        }
        val claim = "I've saved that for you now, so please stay still and keep as warm as you can."
        assertTrue(streams(claim, saved = true))
        assertTrue(!streams(claim, saved = false))
        assertTrue(!streams("I've saved your reminder for you now, so please stay still and keep as warm as you can.", saved = true))
        assertTrue(!streams("I've turned on the heater for you now, so please stay still and keep warm.", saved = true))
        assertTrue(!streams("It's not in the saved memory anymore. Please stay still and keep as warm as you can for now.", saved = true))
    }
}
