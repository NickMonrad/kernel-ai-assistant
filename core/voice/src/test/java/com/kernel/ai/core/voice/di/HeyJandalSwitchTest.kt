package com.kernel.ai.core.voice.di

import com.kernel.ai.core.voice.WakeWordPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HeyJandalSwitchTest {
    @Test
    fun `the switch waits for the stored setting and reads it again each time`() = runTest {
        var stored = true
        val preferences = mockk<WakeWordPreferences>()
        every { preferences.heyJandalEnabled } returns flow {
            delay(500) // a cold start reads the file first
            emit(stored)
        }
        val switch = VoiceModule.provideHeyJandalSwitch(preferences)
        assertEquals(true, switch.isOn())
        stored = false
        assertEquals(false, switch.isOn())
    }
}
