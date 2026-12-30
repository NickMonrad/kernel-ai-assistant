package com.kernel.ai.assistant

import com.kernel.ai.core.voice.VoiceInputController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** #2944: the wake service asks the controller to refresh the on-device language answer. */
class WakeLocaleRefreshTest {

    @Test
    fun `wake refresh asks the controller for the language answer`() = runBlocking {
        val controller = mockk<VoiceInputController>()
        coEvery { controller.refreshLocaleAnswer() } returns Unit

        refreshWakeLocaleAnswer(controller)

        coVerify(exactly = 1) { controller.refreshLocaleAnswer() }
    }

    @Test
    fun `wake refresh swallows a failure so it never reaches the service scope`() = runBlocking {
        val controller = mockk<VoiceInputController>()
        coEvery { controller.refreshLocaleAnswer() } throws IllegalStateException("check failed")

        refreshWakeLocaleAnswer(controller)

        coVerify(exactly = 1) { controller.refreshLocaleAnswer() }
    }

    @Test
    fun `wake refresh rethrows cancellation`() {
        val controller = mockk<VoiceInputController>()
        coEvery { controller.refreshLocaleAnswer() } throws CancellationException("stopped")

        assertThrows(CancellationException::class.java) {
            runBlocking { refreshWakeLocaleAnswer(controller) }
        }
    }
}
