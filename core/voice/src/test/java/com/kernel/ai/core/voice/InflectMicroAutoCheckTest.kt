package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroChatModelState
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The setup-time Inflect check's decision (#2494): pass selects, fail and refusal keep the voice, a change stands. */
class InflectMicroAutoCheckTest {
    /** Setup has no retry button, so every timeout or busy result names Settings, not "try again" (#2840). */
    @Test
    fun `a busy or timed-out setup check names Settings instead of a retry (#2840)`() {
        val busy = KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true)

        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.KokoroExperimental,
            engineNow = VoiceOutputEngine.KokoroExperimental,
            measured = busy,
        )

        assertEquals(INFLECT_SETUP_CHECK_TIMED_OUT_MESSAGE, decision.result?.message())
        assertFalse(decision.selectInflect)
    }


    private fun measured(rtf: Double) = KokoroSpeedResult.Measured(
        audioSeconds = 10.0,
        synthesisSeconds = 10.0 * rtf,
        firstChunkSeconds = 0.2,
        peakMemoryMb = 1_000L,
    )

    @Test
    fun `a pass selects Inflect and shows the pass`() {
        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.SherpaExperimental,
            engineNow = VoiceOutputEngine.SherpaExperimental,
            measured = measured(INFLECT_SELECT_MAX_MEDIAN_RTF - 0.1),
        )

        assertTrue(decision.selectInflect)
        assertEquals(InflectAutoCheckResult.Passed, decision.result)
        assertEquals("Inflect Micro is on. This phone speaks it smoothly.", decision.result!!.message())
    }

    @Test
    fun `a pass reused from the stored check selects Inflect without a measurement`() {
        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.AndroidTts,
            engineNow = VoiceOutputEngine.AndroidTts,
            measured = null,
        )

        assertTrue(decision.selectInflect)
        assertEquals(InflectAutoCheckResult.Passed, decision.result)
    }

    @Test
    fun `a median over the threshold keeps the voice and shows the too-slow message`() {
        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.SherpaExperimental,
            engineNow = VoiceOutputEngine.SherpaExperimental,
            measured = measured(INFLECT_SELECT_MAX_MEDIAN_RTF + 0.2),
        )

        assertFalse(decision.selectInflect)
        val result = decision.result as InflectAutoCheckResult.TooSlow
        assertEquals(VoiceOutputCopy.title(VoiceOutputEngine.SherpaExperimental), result.stayingOn)
        assertTrue(decision.result!!.message().startsWith("This phone isn't fast enough for Inflect Micro"))
    }

    @Test
    fun `a memory refusal keeps the voice and names the memory problem`() {
        val refused = KokoroSpeedResult.Unavailable(message = inflectLowMemoryMessage(), memoryShort = true)
        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.AndroidTts,
            engineNow = VoiceOutputEngine.AndroidTts,
            measured = refused,
        )

        assertFalse(decision.selectInflect)
        assertTrue(decision.result is InflectAutoCheckResult.MemoryShort)
        assertEquals(
            "${inflectLowMemoryMessage()} Staying on ${VoiceOutputCopy.title(VoiceOutputEngine.AndroidTts)}.",
            decision.result!!.message(),
        )
    }

    @Test
    fun `a check that cannot run keeps the voice`() {
        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.SherpaExperimental,
            engineNow = VoiceOutputEngine.SherpaExperimental,
            measured = KokoroSpeedResult.Unavailable("Inflect runner is not initialized."),
        )

        assertFalse(decision.selectInflect)
        assertTrue(decision.result is InflectAutoCheckResult.CannotRun)
    }

    @Test
    fun `a voice the user changed during the check stands, with no selection and no result`() {
        val decision = decideInflectAutoCheck(
            engineAtStart = VoiceOutputEngine.SherpaExperimental,
            engineNow = VoiceOutputEngine.KokoroExperimental,
            measured = measured(INFLECT_SELECT_MAX_MEDIAN_RTF - 0.1),
        )

        assertFalse(decision.selectInflect)
        assertNull(decision.result)
    }

    /** The auto-check path (#2594): a stored Inflect pass is written only for a real verdict, never for a memory refusal. */
    private fun runAutoCheck(outcome: KokoroSpeedResult): VoiceOutputPreferences {
        val preferences = mockk<VoiceOutputPreferences>(relaxed = true)
        val controller = mockk<InflectMicroVoiceOutputController>(relaxed = true)
        every { preferences.pendingInflectCheck } returns flowOf(true)
        every { preferences.selectedEngine } returns flowOf(VoiceOutputEngine.AndroidTts)
        every { preferences.inflectSpeedPass } returns flowOf(null)
        coEvery { controller.measureSpeed(any(), any()) } returns outcome
        val context = mockk<Context>(relaxed = true)
        runBlocking {
            InflectMicroAutoCheck(preferences, controller, context).runOnce({ KokoroChatModelState.READY }, flowOf(true))
        }
        return preferences
    }

    @Test
    fun `a memory-short auto check leaves the stored Inflect pass unchanged`() {
        val preferences = runAutoCheck(
            KokoroSpeedResult.Unavailable(message = inflectLowMemoryMessage(), memoryShort = true),
        )

        coVerify(exactly = 0) { preferences.setInflectSpeedPass(any()) }
    }

    @Test
    fun `a real pass from the auto check stores the pass`() {
        val preferences = runAutoCheck(measured(INFLECT_SELECT_MAX_MEDIAN_RTF - 0.1))

        coVerify(exactly = 1) { preferences.setInflectSpeedPass(match { it != null }) }
    }

    @Test
    fun `a non-memory failure from the auto check clears the stored pass`() {
        val preferences = runAutoCheck(KokoroSpeedResult.Unavailable("Inflect runner is not initialized."))

        coVerify(exactly = 1) { preferences.setInflectSpeedPass(null) }
    }

    @Test
    fun `a real fail from the auto check clears the stored pass`() {
        val preferences = runAutoCheck(measured(INFLECT_SELECT_MAX_MEDIAN_RTF + 0.2))

        coVerify(exactly = 1) { preferences.setInflectSpeedPass(null) }
    }

    @Test
    fun `a stuck setup check ends at the bound with a timed-out result and keeps the stored pass (#2840)`() = runTest {
        // The chat model load cannot be cancelled and finishes only when the gate completes (a native init).
        val gate = CompletableDeferred<Unit>()
        val prefs: VoiceOutputPreferences = mockk(relaxed = true) {
            every { pendingInflectCheck } returns flowOf(true)
            every { selectedEngine } returns flowOf(VoiceOutputEngine.AndroidTts)
            every { inflectSpeedPass } returns flowOf(null)
        }
        val controller: InflectMicroVoiceOutputController = mockk(relaxed = true)
        val auto = InflectMicroAutoCheck(prefs, controller, mockk(relaxed = true))
        auto.workScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

        val run = async {
            auto.runOnce(
                loadChatModel = {
                    withContext(NonCancellable) { gate.await() }
                    KokoroChatModelState.READY
                },
                inferenceIdle = flowOf(true),
            )
        }
        advanceUntilIdle()
        val result = run.await()

        assertTrue(result is InflectAutoCheckResult.CannotRun)
        assertTrue((result as InflectAutoCheckResult.CannotRun).unavailable.timedOut)
        assertEquals(INFLECT_SETUP_CHECK_TIMED_OUT_MESSAGE, result.message())
        assertNull(auto.progress.value)
        coVerify(exactly = 0) { prefs.setInflectSpeedPass(any()) }
        coVerify(exactly = 0) { prefs.setSelectedEngine(any()) }
        coVerify(exactly = 1) { prefs.setPendingInflectCheck(false) }
        // The abandoned load finishes: it must not measure, and the shared lock must come free.
        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 0) { controller.measureSpeed(any(), any()) }
        assertFalse(voiceSpeedCheckLock.isLocked)
    }
}
