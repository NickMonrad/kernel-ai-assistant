package com.kernel.ai.alarm

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.core.app.NotificationManagerCompat
import com.kernel.ai.core.memory.clock.ClockEventType
import com.kernel.ai.core.memory.clock.ClockPlatformState
import com.kernel.ai.core.memory.clock.ClockScheduledEvent
import com.kernel.ai.core.memory.clock.ClockScheduler
import com.kernel.ai.core.memory.clock.SchedulingResult
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** How AlarmManager is asked to deliver a clock alarm or timer. */
internal enum class AlarmDelivery { EXACT_WAKEUP, INEXACT_WAKEUP }

/**
 * Picks the delivery for every clock event, timers included (#1990). Timers use the same exact API as alarms.
 * `setAlarmClock` would show the alarm icon, become the system "next alarm" and end bedtime DND, so it is not used.
 * Exact delivery needs `SCHEDULE_EXACT_ALARM` or `USE_EXACT_ALARM`; Jandal declares `USE_EXACT_ALARM`, which is
 * granted to alarm and timer apps. When exact alarms are unavailable the event is scheduled inexactly and the
 * repository reports EXACT_ALARM_UNAVAILABLE.
 */
internal fun alarmDeliveryFor(canScheduleExactAlarms: Boolean): AlarmDelivery =
    if (canScheduleExactAlarms) AlarmDelivery.EXACT_WAKEUP else AlarmDelivery.INEXACT_WAKEUP

/**
 * The USE_FULL_SCREEN_INTENT appop (AOSP `AppOpsManager.OPSTR_USE_FULL_SCREEN_INTENT`). It is hidden from the public
 * SDK, so the name is spelled out here.
 */
private const val USE_FULL_SCREEN_INTENT_OP = "android:use_full_screen_intent"

@Singleton
class AlarmManagerClockScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : ClockScheduler {
    private val alarmManager: AlarmManager
        get() = context.getSystemService(AlarmManager::class.java)

    private val notificationManager: NotificationManager
        get() = context.getSystemService(NotificationManager::class.java)

    private val appOps: AppOpsManager
        get() = context.getSystemService(AppOpsManager::class.java)

    override fun getPlatformState(): ClockPlatformState {
        val canScheduleExact = alarmManager.canScheduleExactAlarms()
        return ClockPlatformState(
            canScheduleExactAlarms = canScheduleExact,
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
            canUseFullScreenIntent = canUseFullScreenIntent(),
            bootRestoreLimited = !canScheduleExact,
        )
    }

    /**
     * #2269: `NotificationManager.canUseFullScreenIntent()` still returns true while the appop is MODE_DEFAULT, and the
     * platform then rejects full-screen launches. Only an explicit MODE_ALLOWED counts, which is what a granted
     * permission shows. The API answer is kept so an explicit API denial is never overridden.
     */
    private fun canUseFullScreenIntent(): Boolean {
        if (!notificationManager.canUseFullScreenIntent()) return false
        val mode = appOps.checkOpRawNoThrow(USE_FULL_SCREEN_INTENT_OP, Process.myUid(), context.packageName, null)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    override fun schedule(event: ClockScheduledEvent): SchedulingResult<Unit> {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return SchedulingResult.NotificationBlocked
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            event.eventId.hashCode(),
            buildBroadcastIntent(event),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return try {
            when (alarmDeliveryFor(alarmManager.canScheduleExactAlarms())) {
                AlarmDelivery.EXACT_WAKEUP -> alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    event.triggerAtMillis,
                    pendingIntent,
                )
                AlarmDelivery.INEXACT_WAKEUP -> alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    event.triggerAtMillis,
                    pendingIntent,
                )
            }
            SchedulingResult.Success(Unit)
        } catch (_: SecurityException) {
            // Exact delivery was refused although the platform check passed: keep the event, scheduled inexactly.
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                event.triggerAtMillis,
                pendingIntent,
            )
            SchedulingResult.Success(Unit)
        }
    }

    override fun cancel(event: ClockScheduledEvent) {
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            event.eventId.hashCode(),
            buildBroadcastIntent(event),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        pendingIntent?.let(alarmManager::cancel)
        if (event.type == ClockEventType.PRE_ALARM) {
            notificationManager.cancel(ClockAlertContract.preAlarmNotificationId(event.ownerId))
        }
    }

    private fun buildBroadcastIntent(event: ClockScheduledEvent): Intent =
        Intent().apply {
            component = ComponentName(context.packageName, "com.kernel.ai.alarm.AlarmBroadcastReceiver")
            putExtra(ClockAlertContract.EXTRA_LABEL, event.label ?: defaultLabel(event.type))
            putExtra(ClockAlertContract.EXTRA_OWNER_ID, event.ownerId)
            putExtra(ClockAlertContract.EXTRA_TITLE, defaultTitle(event.type))
            putExtra(ClockAlertContract.EXTRA_EVENT_TYPE, event.type.name)
            putExtra(
                ClockAlertContract.EXTRA_OCCURRENCE_TRIGGER_AT_MILLIS,
                event.occurrenceTriggerAtMillis ?: event.triggerAtMillis,
            )
            putExtra(ClockAlertContract.EXTRA_SOUND_URI, event.soundUri)
            putExtra(ClockAlertContract.EXTRA_AUTO_SNOOZE_COUNT, event.autoSnoozeCount)
        }

    private fun defaultLabel(type: ClockEventType): String =
        when (type) {
            ClockEventType.ALARM -> "Alarm"
            ClockEventType.TIMER -> "Timer"
            ClockEventType.PRE_ALARM -> "Alarm reminder"
        }

    private fun defaultTitle(type: ClockEventType): String =
        when (type) {
            ClockEventType.TIMER -> "Timer"
            ClockEventType.PRE_ALARM -> "Alarm reminder"
            ClockEventType.ALARM -> "Alarm"
        }
}
