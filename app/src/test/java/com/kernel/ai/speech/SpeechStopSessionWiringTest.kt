package com.kernel.ai.speech

import android.content.Context
import android.media.session.MediaSession
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.voice.SpeechStopCoordinator
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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
        val manager = SpeechStopSessionManager(context, coordinator)
        manager.createSession = { mockk<MediaSession>(relaxed = true) }

        manager.open()
        manager.close()

        verifyOrder {
            InferenceGenerationService.setSpeechHeld(context, true)
            InferenceGenerationService.setSpeechHeld(context, false)
        }
    }

    @Test
    fun `volume up or down stops speech, and a zero adjust does not`() {
        val speechCoordinator = mockk<SpeechStopCoordinator>(relaxed = true)
        every { speechCoordinator.requestStop() } returns true
        val manager = SpeechStopSessionManager(context, speechCoordinator)
        manager.nowMillis = { 0L }

        assertFalse(manager.onVolumeAdjust(0))
        assertTrue(manager.onVolumeAdjust(1))
        manager.nowMillis = { 10_000L }
        assertTrue(manager.onVolumeAdjust(-1))

        verify(exactly = 2) { speechCoordinator.requestStop() }
    }

    @Test
    fun `auto-repeats of a volume stop are swallowed for the window and then fall through`() {
        val speechCoordinator = mockk<SpeechStopCoordinator>(relaxed = true)
        every { speechCoordinator.requestStop() } returnsMany listOf(true, false)
        val manager = SpeechStopSessionManager(context, speechCoordinator)
        var now = 0L
        manager.nowMillis = { now }

        assertTrue(manager.onVolumeAdjust(-1))
        now = 500L
        assertTrue(manager.onVolumeAdjust(-1))
        now = 2_000L
        assertFalse(manager.onVolumeAdjust(-1))

        verify(exactly = 2) { speechCoordinator.requestStop() }
    }

    @Test
    fun `close keeps the media session for the swallow window after a volume stop`() {
        val speechCoordinator = mockk<SpeechStopCoordinator>(relaxed = true)
        every { speechCoordinator.requestStop() } returns true
        val session = mockk<MediaSession>(relaxed = true)
        val manager = SpeechStopSessionManager(context, speechCoordinator)
        manager.createSession = { session }
        manager.nowMillis = { 0L }
        manager.open()
        assertTrue(manager.onVolumeAdjust(-1))

        manager.close()

        verify(exactly = 0) { session.release() }
    }

    @Test
    fun `rearm sets the generation service hold again`() {
        SpeechStopSessionManager(context, coordinator).rearm()

        verify { InferenceGenerationService.setSpeechHeld(context, true) }
    }

    @Test
    fun `speech states pass every forwarded start count through so each start re-arms the hold`() = runTest {
        val speaking = MutableStateFlow(false)
        val starts = MutableStateFlow(0)
        val manager = SpeechStopSessionManager(context, coordinator)
        val states = mutableListOf<Pair<Boolean, Int>>()

        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.speechStates(speaking, starts).collect { states += it }
        }
        starts.value = 1
        speaking.value = true
        starts.value = 2
        advanceUntilIdle()
        job.cancel()

        assertEquals(listOf(false to 0, false to 1, true to 1, true to 2), states)
    }

    @Test
    fun `start re-arms the hold on every forwarded speech start`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val speaking = MutableStateFlow(false)
            val starts = MutableStateFlow(0)
            val speechCoordinator = mockk<SpeechStopCoordinator>(relaxed = true) {
                every { isSpeaking } returns speaking
                every { speechStarts } returns starts
            }
            val manager = SpeechStopSessionManager(context, speechCoordinator)
            manager.createSession = { mockk<MediaSession>(relaxed = true) }

            val job = manager.start(this)
            starts.value = 1
            speaking.value = true
            starts.value = 2
            advanceUntilIdle()
            job.cancel()

            verify(exactly = 2) { InferenceGenerationService.setSpeechHeld(context, true) }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
