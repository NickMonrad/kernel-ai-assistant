package com.kernel.ai.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.dao.ImportantDateDao
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.notification.ImportantDateNotificationPreferences
import com.kernel.ai.core.memory.notification.ImportantDateNotificationScheduler
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.notification.ListReminderDeliveryStore
import com.kernel.ai.core.memory.notification.reminderKey
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@AndroidEntryPoint
open class BootCompletedReceiver : BroadcastReceiver() {

    @Inject lateinit var clockRepository: ClockRepository
    @Inject lateinit var listItemDao: ListItemDao
    @Inject lateinit var listNameDao: ListNameDao
    @Inject lateinit var listNotificationScheduler: ListNotificationScheduler
    @Inject lateinit var importantDateDao: ImportantDateDao
    @Inject lateinit var importantDateNotificationScheduler: ImportantDateNotificationScheduler
    @Inject lateinit var importantDateNotificationPreferences: ImportantDateNotificationPreferences
    @Inject lateinit var listReminderDeliveries: ListReminderDeliveryStore

    override fun onReceive(context: Context, intent: Intent) {
        if (
            intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) return
        val pendingResult = goAsync()
        // One clock for the whole boot: reminders after it are re-armed, and reminders at or before it are missed (#2209).
        val bootNow = System.currentTimeMillis()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                clockRepository.restoreScheduledEntries()
                val shown = listReminderDeliveries.delivered()
                listItemDao.getAllActiveWithNotification()
                    .filter { isBootReminderRearmable(it, bootNow, shown) }
                    .forEach { item ->
                        val listName = listNameDao.getById(item.listId)?.name ?: ""
                        scheduleBootReminder {
                            listNotificationScheduler.schedule(
                                itemId = item.id,
                                itemText = item.text,
                                listId = item.listId,
                                listName = listName,
                                triggerAtMs = item.notificationTime!!,
                            )
                        }
                    }

                // Missed reminders are shown by the app's list reminder receiver, not here: no service starts at boot (#2209).
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                    context.sendBroadcast(
                        Intent(ListNotificationScheduler.ACTION_MISSED_AT_BOOT)
                            .setPackage(context.packageName)
                            .putExtra(ListNotificationScheduler.EXTRA_BOOT_NOW_MS, bootNow),
                    )
                }

                val (hour, minute) = importantDateNotificationPreferences.getNotificationTime()
                importantDateDao.getAllWithNotificationEnabled().forEach { date ->
                    scheduleBootReminder {
                        importantDateNotificationScheduler.schedule(
                            dateId = date.id,
                            label = date.label,
                            month = date.month,
                            day = date.day,
                            year = date.year,
                            notificationHour = hour,
                            notificationMinute = minute,
                        )
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

/**
 * Isolates exact-alarm permission races per reminder during boot restoration. The persisted
 * reminder remains unchanged; a denied schedule does not prevent later reminders from restoring.
 */
internal inline fun scheduleBootReminder(schedule: () -> Unit) {
    try {
        schedule()
    } catch (_: SecurityException) {
        // Do not let one denied exact alarm abort restoration of other reminders.
    }
}

/**
 * Whether a persisted list reminder is re-armed on boot. Only unchecked items whose time is strictly
 * after boot are armed. AlarmManager fires a past trigger immediately, so re-arming an old reminder
 * would re-deliver it on every reboot. Past reminders are skipped, not marked delivered: skipping
 * needs no schema or row change, and the reminder row stays as the user set it.
 */
internal fun isBootReminderRearmable(item: ListItemEntity, nowMs: Long, shown: Set<String> = emptySet()): Boolean {
    val triggerAtMs = item.notificationTime ?: return false
    // A reminder already shown stays shown: with a clock that was behind, its time can still look future (#2209).
    return !item.checked && triggerAtMs > nowMs && reminderKey(item.id, triggerAtMs) !in shown
}
