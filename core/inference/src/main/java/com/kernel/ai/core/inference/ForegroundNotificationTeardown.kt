package com.kernel.ai.core.inference

/** A foreground service's notification, reduced to what its teardown must do. */
internal interface ForegroundNotificationHost {
    fun stopForegroundRemovingNotification()
    fun cancelNotification(id: Int)
}

/**
 * Removes a foreground service's notification when the service is destroyed (#2286). Every stop path ends in
 * `onDestroy` (`stopSelf`, `stopSelfResult`, `stopService`), so teardown there covers the linger, handoff and speech
 * hold releases too. Cancels [notificationId] explicitly as well, because `stopForeground(REMOVE)` alone left the
 * notification posted on device (same finding as the clock alert service).
 */
internal fun releaseForegroundNotification(host: ForegroundNotificationHost, notificationId: Int) {
    host.stopForegroundRemovingNotification()
    host.cancelNotification(notificationId)
}
