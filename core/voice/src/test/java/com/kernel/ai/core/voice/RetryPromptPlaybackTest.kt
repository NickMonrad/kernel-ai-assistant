package com.kernel.ai.core.voice

import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetryPromptPlaybackTest {
    private val prompt = "Sorry, I didn't catch that. Please try again."
    private val outputEvents = MutableSharedFlow<VoiceOutputEvent>(extraBufferCapacity = 16)
    private val controller: VoiceOutputController = mockk()

    init {
        every { controller.events } returns outputEvents
        every { controller.stop() } just runs
    }

    @Test
    fun `mic reopens once the prompt has started and stopped`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            outputEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
            outputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            VoiceOutputResult.Spoken
        }

        assertTrue(controller.speakRetryPrompt(prompt))
    }

    @Test
    fun `mic stays closed when speak is refused`() = runTest {
        coEvery { controller.speak(any()) } returns VoiceOutputResult.Unavailable("no engine")

        assertFalse(controller.speakRetryPrompt(prompt))
    }

    @Test
    fun `mic stays closed when the prompt never starts`() = runTest {
        coEvery { controller.speak(any()) } returns VoiceOutputResult.Spoken

        assertFalse(controller.speakRetryPrompt(prompt))
        assertEquals(RETRY_PROMPT_START_TIMEOUT_MS, testScheduler.currentTime)
    }

    @Test
    fun `a stop before the prompt starts does not reopen the mic`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            outputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            VoiceOutputResult.Spoken
        }

        assertFalse(controller.speakRetryPrompt(prompt))
    }

    @Test
    fun `other speech does not count as the prompt starting`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            outputEvents.emit(VoiceOutputEvent.SpeakingStarted("Which room do you mean?"))
            outputEvents.emit(VoiceOutputEvent.SpeakingStopped)
            VoiceOutputResult.Spoken
        }

        assertFalse(controller.speakRetryPrompt(prompt))
    }

    @Test
    fun `a started prompt that never stops reopens the mic after the safety timeout`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            outputEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
            VoiceOutputResult.Spoken
        }

        assertTrue(controller.speakRetryPrompt(prompt))
        assertEquals(RETRY_PROMPT_PLAYBACK_SAFETY_MS, testScheduler.currentTime)
    }

    @Test
    fun `a started prompt that never stops is cut before the mic reopens`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            outputEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
            VoiceOutputResult.Spoken
        }

        assertTrue(controller.speakRetryPrompt(prompt))
        verify(exactly = 1) { controller.stop() }
    }

    @Test
    fun `a prompt whose speak blocks through playback reopens the mic 15 s after it starts, with one stop`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            outputEvents.emit(VoiceOutputEvent.SpeakingStarted(prompt))
            delay(39_000)
            VoiceOutputResult.Spoken
        }

        assertTrue(controller.speakRetryPrompt(prompt))
        assertEquals(RETRY_PROMPT_PLAYBACK_SAFETY_MS, testScheduler.currentTime)
        verify(exactly = 1) { controller.stop() }
    }

    @Test
    fun `a prompt whose speak blocks and never starts gives up after the start timeout`() = runTest {
        coEvery { controller.speak(any()) } coAnswers {
            delay(49_000)
            VoiceOutputResult.Spoken
        }

        assertFalse(controller.speakRetryPrompt(prompt))
        assertEquals(RETRY_PROMPT_START_TIMEOUT_MS, testScheduler.currentTime)
    }
}
