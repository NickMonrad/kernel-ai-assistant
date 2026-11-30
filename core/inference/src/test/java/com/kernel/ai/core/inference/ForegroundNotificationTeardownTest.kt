package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Device evidence (#2286, S21): both inference services stopped with `stopSelf`/`stopService` only, and their
 * notifications (9001 loading, 9002 generation) stayed posted 40 to 70 s later. [FakeNotificationHost] models that:
 * `stopForeground(REMOVE)` does not clear the posted notification, only an explicit cancel does. Teardown must do both.
 */
class ForegroundNotificationTeardownTest {

    private class FakeNotificationHost(notificationId: Int) : ForegroundNotificationHost {
        val posted = mutableSetOf(notificationId)
        var foreground = true
        val calls = mutableListOf<String>()

        override fun stopForegroundRemovingNotification() {
            calls += "stopForeground"
            foreground = false
        }

        override fun cancelNotification(id: Int) {
            calls += "cancel:$id"
            posted.remove(id)
        }
    }

    @Test
    fun `teardown removes the generation notification and leaves the service not foreground`() {
        val host = FakeNotificationHost(GENERATION_NOTIFICATION_ID)

        releaseForegroundNotification(host, GENERATION_NOTIFICATION_ID)

        assertFalse(host.foreground)
        assertTrue(host.posted.isEmpty())
    }

    @Test
    fun `teardown removes the loading notification and leaves the service not foreground`() {
        val host = FakeNotificationHost(LOADING_NOTIFICATION_ID)

        releaseForegroundNotification(host, LOADING_NOTIFICATION_ID)

        assertFalse(host.foreground)
        assertTrue(host.posted.isEmpty())
    }

    @Test
    fun `teardown stops foreground before cancelling the notification`() {
        val host = FakeNotificationHost(GENERATION_NOTIFICATION_ID)

        releaseForegroundNotification(host, GENERATION_NOTIFICATION_ID)

        assertEquals(listOf("stopForeground", "cancel:$GENERATION_NOTIFICATION_ID"), host.calls)
    }

    private companion object {
        const val GENERATION_NOTIFICATION_ID = 9002
        const val LOADING_NOTIFICATION_ID = 9001
    }
}
