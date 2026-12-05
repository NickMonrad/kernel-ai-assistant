package com.kernel.ai.assistant

import android.app.Activity
import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JandalActivityVisibilityTest {

    private fun registeredCallbacks(): Application.ActivityLifecycleCallbacks {
        val application = mockk<Application>(relaxed = true)
        val captured = slot<Application.ActivityLifecycleCallbacks>()
        JandalActivityVisibility.register(application)
        verify { application.registerActivityLifecycleCallbacks(capture(captured)) }
        return captured.captured
    }

    private fun activity(): Activity = mockk<Activity>(relaxed = true).also {
        every { it.isChangingConfigurations } returns false
    }

    @Test
    fun `configuration change stop keeps the app in the foreground`() {
        val lifecycle = registeredCallbacks()
        val old = activity()
        lifecycle.onActivityStarted(old)

        // A rotation stops and destroys the started activity; its replacement starts afterwards.
        every { old.isChangingConfigurations } returns true
        lifecycle.onActivityStopped(old)
        lifecycle.onActivityDestroyed(old)
        assertTrue(JandalActivityVisibility.foreground.value)

        val recreated = activity()
        lifecycle.onActivityStarted(recreated)
        lifecycle.onActivityStopped(recreated)
        lifecycle.onActivityDestroyed(recreated)
        assertFalse(JandalActivityVisibility.foreground.value)
    }

    @Test
    fun `stopping the last started activity flips the app to background`() {
        val lifecycle = registeredCallbacks()
        val only = activity()
        lifecycle.onActivityStarted(only)
        assertTrue(JandalActivityVisibility.foreground.value)
        lifecycle.onActivityStopped(only)
        assertFalse(JandalActivityVisibility.foreground.value)
        lifecycle.onActivityDestroyed(only)
        assertFalse(JandalActivityVisibility.foreground.value)
    }
}
