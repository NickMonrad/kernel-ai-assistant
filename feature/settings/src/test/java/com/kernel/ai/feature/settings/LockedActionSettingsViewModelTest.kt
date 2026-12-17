package com.kernel.ai.feature.settings

import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPreferences
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2673: the opt-in is switched on only while the phone is unlocked (the lock is re-checked on turn-on). */
@OptIn(ExperimentalCoroutinesApi::class)
class LockedActionSettingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val prefs = mockk<LockedActionPreferences>(relaxed = true)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { prefs.optIn } returns flowOf(false)
        every { prefs.explained } returns flowOf(true)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun lockedPhone(locked: Boolean) = LockedActionGate.install(locked = { locked }, optIn = { false })

    @Test
    fun `turnOn while locked does not switch the opt-in on`() = runTest(dispatcher) {
        lockedPhone(locked = true)
        val vm = LockedActionSettingsViewModel(prefs)

        vm.turnOn()
        advanceUntilIdle()

        coVerify(exactly = 0) { prefs.setOptIn(true) }
    }

    @Test
    fun `turnOn while unlocked switches the opt-in on and records the explanation`() = runTest(dispatcher) {
        lockedPhone(locked = false)
        val vm = LockedActionSettingsViewModel(prefs)

        vm.turnOn()
        advanceUntilIdle()

        coVerify(exactly = 1) { prefs.setOptIn(true) }
        coVerify(exactly = 1) { prefs.markExplained() }
    }

    @Test
    fun `turnOff switches the opt-in off even while locked`() = runTest(dispatcher) {
        lockedPhone(locked = true)
        val vm = LockedActionSettingsViewModel(prefs)

        vm.turnOff()
        advanceUntilIdle()

        coVerify(exactly = 1) { prefs.setOptIn(false) }
    }
}
