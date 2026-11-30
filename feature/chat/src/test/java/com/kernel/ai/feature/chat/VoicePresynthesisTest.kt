package com.kernel.ai.feature.chat

import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceOutputStreamingSession
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The streamed hold of a voice reply (#2265): chunks queue and release while the reply is still generating. */
class VoicePresynthesisTest {
    private val queued = mutableListOf<String>()
    private val releases = mutableListOf<String>()
    private val held = object : VoiceOutputStreamingSession {
        override suspend fun append(text: String, isFinal: Boolean): VoiceOutputResult {
            queued += text
            return VoiceOutputResult.Spoken
        }

        override suspend fun release(request: VoiceSpeakRequest): Boolean {
            releases += request.text
            return true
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
}
