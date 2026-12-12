package com.kernel.ai.core.voice.kokoro

import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KokoroBackgroundWarmUpTest {

    private val engine = MutableStateFlow(VoiceOutputEngine.KokoroExperimental)
    private val spokenEnabled = MutableStateFlow(true)
    private val voice = MutableStateFlow(KokoroVoice.EMMA)
    private val chatReady = MutableStateFlow(true)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val loadMarker: KokoroLoadMarker = mockk()
    private val kokoro: KokoroVoiceOutputController = mockk()

    @BeforeEach
    fun setup() {
        every { voiceOutputPreferences.selectedEngine } returns engine
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenEnabled
        every { voiceOutputPreferences.selectedKokoroVoice } returns voice
        every { loadMarker.unfinishedAtLaunch } returns false
        coEvery { kokoro.warmUpIfHeadroom() } returns VoiceOutputResult.Spoken
        justRun { kokoro.unloadEngine(any()) }
    }

    @Test
    fun `warms the engine once when Kokoro is active with spoken responses and headroom`() = runTest {
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()

        coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `waits for the chat model to be ready before warming`() = runTest {
        chatReady.value = false
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()
        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }

        chatReady.value = true
        runCurrent()

        coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `warms again when the Kokoro voice changes`() = runTest {
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()
        voice.value = KokoroVoice.DANIEL
        runCurrent()

        coVerify(exactly = 2) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `another engine selected releases the loaded Kokoro engine and does not warm`() = runTest {
        engine.value = VoiceOutputEngine.InflectMicroExperimental
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
        verify(exactly = 1) { kokoro.unloadEngine("warm-up-engine-not-kokoro") }
    }

    @Test
    fun `spoken responses off releases the loaded Kokoro engine and does not warm`() = runTest {
        spokenEnabled.value = false
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
        verify(exactly = 1) { kokoro.unloadEngine("warm-up-spoken-off") }
    }

    @Test
    fun `a low-memory refusal from the controller is taken as a skip, with no notice and no retry`() = runTest {
        coEvery { kokoro.warmUpIfHeadroom() } returns VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()

        coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
        coVerify(exactly = 0) { kokoro.warmUpForReply() }
    }

    @Test
    fun `skips the automatic warm-up when the previous process died during a native load`() = runTest {
        every { loadMarker.unfinishedAtLaunch } returns true
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `a native error during warm-up is contained and the flow keeps following settings`() = runTest {
        coEvery { kokoro.warmUpIfHeadroom() } throws OutOfMemoryError("native allocation")
        KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro).start(backgroundScope, chatReady)
        runCurrent()
        voice.value = KokoroVoice.DANIEL
        runCurrent()

        coVerify(exactly = 2) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `low memory blocks warm-up even with plenty available`() {
        val floor = kokoroWarmUpFloorBytes(8L * 1024 * 1024 * 1024)
        assertFalse(kokoroHasHeadroom(KokoroMemorySnapshot(lowMemory = true, memAvailableBytes = null, availMemBytes = 8L * 1024 * 1024 * 1024), floor))
        assertFalse(kokoroHasHeadroom(KokoroMemorySnapshot(lowMemory = false, memAvailableBytes = floor - 1, availMemBytes = 0L), floor))
        assertTrue(kokoroHasHeadroom(KokoroMemorySnapshot(lowMemory = false, memAvailableBytes = floor, availMemBytes = 0L), floor))
    }

    @Test
    fun `turn warm-up loads the selected voice and never takes the reply gate or emits a notice`() = runTest {
        every { kokoro.isLoadedFor(KokoroVoice.EMMA) } returns false

        turnWarmUp().warmForTurn()

        coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
        coVerify(exactly = 0) { kokoro.warmUpForReply() }
    }

    @Test
    fun `turn warm-up returns at once when the selected voice is already loaded`() = runTest {
        every { kokoro.isLoadedFor(KokoroVoice.EMMA) } returns true

        turnWarmUp().warmForTurn()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
        coVerify(exactly = 0) { kokoro.warmUpForReply() }
    }

    @Test
    fun `turn warm-up does nothing when another engine is selected and releases nothing`() = runTest {
        engine.value = VoiceOutputEngine.InflectMicroExperimental

        turnWarmUp().warmForTurn()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
        verify(exactly = 0) { kokoro.unloadEngine(any()) }
    }

    @Test
    fun `turn warm-up does nothing when spoken responses are off`() = runTest {
        spokenEnabled.value = false

        turnWarmUp().warmForTurn()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `turn warm-up does nothing when the previous native load did not finish`() = runTest {
        every { loadMarker.unfinishedAtLaunch } returns true

        turnWarmUp().warmForTurn()

        coVerify(exactly = 0) { kokoro.warmUpIfHeadroom() }
    }

    @Test
    fun `turn warm-up relies on the controller's memory check and never takes the reply gate`() = runTest {
        every { kokoro.isLoadedFor(KokoroVoice.EMMA) } returns false
        coEvery { kokoro.warmUpIfHeadroom() } returns VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)

        turnWarmUp().warmForTurn()

        coVerify(exactly = 1) { kokoro.warmUpIfHeadroom() }
        coVerify(exactly = 0) { kokoro.warmUpForReply() }
    }

    private fun turnWarmUp() = KokoroBackgroundWarmUp(voiceOutputPreferences, loadMarker, kokoro)
}
