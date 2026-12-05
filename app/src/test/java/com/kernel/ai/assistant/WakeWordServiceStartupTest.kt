package com.kernel.ai.assistant

import android.app.ForegroundServiceStartNotAllowedException
import android.app.InvalidForegroundServiceTypeException
import android.content.Context
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WakeWordServiceStartupTest {

    @Test
    fun `microphone FGS rejection becomes a non-start result`() {
        val rejection = SecurityException("microphone FGS start not allowed")
        var rejected: Exception? = null

        val started = tryPromoteToMicrophoneForeground(
            promote = {
                throw rejection
            },
            onRejected = { error -> rejected = error },
        )

        assertFalse(started)
        assertSame(rejection, rejected)
    }

    @Test
    fun `successful microphone FGS promotion remains a start result`() {
        var promotionCount = 0
        var rejectionCount = 0

        val started = tryPromoteToMicrophoneForeground(
            promote = { promotionCount++ },
            onRejected = { rejectionCount++ },
        )

        assertTrue(started)
        assertEquals(1, promotionCount)
        assertEquals(0, rejectionCount)
    }

    @Test
    fun `background microphone FGS refusal from startForeground becomes a non-start result`() {
        val refusal = ForegroundServiceStartNotAllowedException("background microphone start restricted")
        var rejected: Exception? = null

        val started = tryPromoteToMicrophoneForeground(
            promote = { throw refusal },
            onRejected = { error -> rejected = error },
        )

        assertFalse(started)
        assertSame(refusal, rejected)
    }

    @Test
    fun `foreground service type refusal becomes a non-start result`() {
        val refusal = InvalidForegroundServiceTypeException("manifest type does not match startForeground type")
        var rejected: Exception? = null

        val started = tryPromoteToMicrophoneForeground(
            promote = { throw refusal },
            onRejected = { error -> rejected = error },
        )

        assertFalse(started)
        assertSame(refusal, rejected)
    }

    @Test
    fun `wake start waits for a visible app only on API 34 and later while the service is not running`() {
        assertTrue(shouldDeferWakeStartUntilVisible(sdkInt = 34, appVisible = false, serviceRunning = false))
        assertFalse(shouldDeferWakeStartUntilVisible(sdkInt = 33, appVisible = false, serviceRunning = false))
        assertFalse(shouldDeferWakeStartUntilVisible(sdkInt = 34, appVisible = true, serviceRunning = false))
        assertFalse(shouldDeferWakeStartUntilVisible(sdkInt = 34, appVisible = false, serviceRunning = true))
    }

    @Test
    fun `hidden Jandal on API 34 defers the wake start and posts the notice without starting the service`() {
        val context = mockk<Context>(relaxed = true)
        var noticeCount = 0

        WakeWordService.startWakeService(
            context = context,
            sdkInt = 35,
            appVisible = false,
            serviceRunning = false,
            showNotice = { noticeCount++ },
        )

        verify(exactly = 0) { context.startForegroundService(any()) }
        assertEquals(1, noticeCount)
    }

    @Test
    fun `visible Jandal starts the wake service without posting the notice`() {
        val context = mockk<Context>(relaxed = true)
        var noticeCount = 0

        WakeWordService.startWakeService(
            context = context,
            sdkInt = 35,
            appVisible = true,
            serviceRunning = false,
            showNotice = { noticeCount++ },
        )

        verify(exactly = 1) { context.startForegroundService(any()) }
        assertEquals(0, noticeCount)
    }
}
