package com.kernel.ai.speech

import android.content.Context
import android.media.session.MediaSession
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.voice.SpeechStopCoordinator
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verifyOrder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Pins that opening speech holds the generation service (#2000) and closing speech releases the hold. Follows
 * [SpeechStopCardWiringTest]: the static calls go through mocked companions. Only the media-session factory is stubbed,
 * because the session's builder chains are not available on the JVM.
 */
class SpeechStopSessionWiringTest {
    private val context = mockk<Context>(relaxed = true)
    private val coordinator = mockk<SpeechStopCoordinator>(relaxed = true)

    @BeforeEach
    fun setUp() {
        mockkObject(InferenceGenerationService.Companion)
        mockkObject(SpeechPlaybackService.Companion)
        justRun { InferenceGenerationService.setSpeechHeld(any(), any()) }
        every { SpeechPlaybackService.start(any(), any()) } returns true
        justRun { SpeechPlaybackService.stop(any()) }
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(InferenceGenerationService.Companion)
        unmockkObject(SpeechPlaybackService.Companion)
    }

    @Test
    fun `open holds the generation service and close releases it`() {
        val manager = spyk(SpeechStopSessionManager(context, coordinator))
        every { manager.createSession() } returns mockk<MediaSession>(relaxed = true)

        manager.open()
        manager.close()

        verifyOrder {
            InferenceGenerationService.setSpeechHeld(context, true)
            InferenceGenerationService.setSpeechHeld(context, false)
        }
    }
}
