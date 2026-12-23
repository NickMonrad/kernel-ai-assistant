package com.kernel.ai.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import android.content.pm.PackageManager
import com.kernel.ai.MainActivity
import com.kernel.ai.core.datetime.DateTimeSettingsRepository
import com.kernel.ai.core.datetime.DateTimeStyle
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.entity.ListNameEntity
import com.kernel.ai.core.memory.lists.ListLifecycle
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.notification.ListReminderDeliveryStore
import com.kernel.ai.core.memory.notification.toNotificationId
import com.kernel.ai.navigation.ROUTE_LISTS
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * BroadcastReceiver that fires when a list-item due-date notification alarm triggers (#901).
 *
 * Registered in AndroidManifest with action [ListNotificationScheduler.ACTION].
 * Uses Hilt entry-point injection via [AndroidEntryPoint] (no injected fields needed here —
 * all data arrives via intent extras).
 */
@AndroidEntryPoint
class ListDueNotificationReceiver : BroadcastReceiver() {
    @Inject lateinit var listItemDao: ListItemDao
    @Inject lateinit var listNameDao: ListNameDao
    @Inject lateinit var deliveries: ListReminderDeliveryStore
    @Inject lateinit var dateTimeSettings: DateTimeSettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ListNotificationScheduler.ACTION_MISSED_AT_BOOT) {
            val bootNowMs = intent.getLongExtra(ListNotificationScheduler.EXTRA_BOOT_NOW_MS, System.currentTimeMillis())
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    showMissedReminders(context, bootNowMs)
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }
        if (intent.action != ListNotificationScheduler.ACTION) return

        val itemId = intent.getLongExtra(ListNotificationScheduler.EXTRA_ITEM_ID, -1L)
            .takeIf { it >= 0L } ?: return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // The alarm can fire after the item was deleted or ticked off, or after its list was deleted or archived.
                val item = listItemDao.getById(itemId)
                val list = item?.let { listNameDao.getById(it.listId) }
                // Recorded as shown for this due time, so a restart does not show it again as missed (#2209).
                val reminder = MissedListReminderPlanner(deliveries).onAlarm(item, list) ?: return@launch
                showNotification(context, reminder)
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * After a boot, shows the list reminders that fell due while the phone was off and were never shown (#2209). Up to
     * [MISSED_INDIVIDUAL_LIMIT] are each shown; more become one summary. [bootNowMs] is the boot receiver's clock: the
     * cut-off between missed and still-scheduled reminders.
     */
    private suspend fun showMissedReminders(context: Context, bootNowMs: Long) {
        val planner = MissedListReminderPlanner(deliveries)
        val rows = listItemDao.getAllWithNotificationTime()
        val lists = rows.map { it.listId }.distinct().associateWith { listNameDao.getById(it) }
        val missed = planner.missedAtBoot(
            rows = rows,
            listFor = { lists[it] },
            bootNowMs = bootNowMs,
            installDefaultMs = installDefaultMs(context, bootNowMs),
        )
        val style = dateTimeSettings.currentStyle()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        when (missedPresentation(missed.size)) {
            MissedPresentation.None -> return
            MissedPresentation.Individual -> missed.forEach { notifyMissed(context, it, style, zone, today) }
            is MissedPresentation.Summary -> notifyMissedSummary(context, missed, style, zone, today)
        }
        planner.markPresented(missed)
    }

    /** The package's install or last update time: reminders due before it are never missed (#2209). */
    private fun installDefaultMs(context: Context, fallbackMs: Long): Long = try {
        context.packageManager
            .getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            .lastUpdateTime
    } catch (e: PackageManager.NameNotFoundException) {
        fallbackMs
    }

    private fun notifyMissed(context: Context, missed: MissedReminder, style: DateTimeStyle, zone: ZoneId, today: LocalDate) {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        ensureChannel(notificationManager)
        val due = formatDueText(missed.dueAtMs, zone, style, today)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(missed.reminder.listName.replaceFirstChar { it.uppercase() }.ifBlank { "List reminder" })
            .setContentText("${missed.reminder.itemText} · $due")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(buildOpenListPendingIntent(context, missed.reminder))
            .build()

        // A tag per item keeps these apart from the alarm notifications, which use no tag (#2206).
        notificationManager.notify(MISSED_TAG_PREFIX + missed.reminder.itemId, MISSED_NOTIFICATION_ID, notification)
    }

    private fun notifyMissedSummary(
        context: Context,
        missed: List<MissedReminder>,
        style: DateTimeStyle,
        zone: ZoneId,
        today: LocalDate,
    ) {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        ensureChannel(notificationManager)
        val inbox = NotificationCompat.InboxStyle()
        missed.take(MISSED_SUMMARY_LINES).forEach {
            inbox.addLine("${it.reminder.itemText} · ${formatDueText(it.dueAtMs, zone, style, today)}")
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(missedSummaryTitle(missed.size))
            .setContentText("Open Lists to see them")
            .setStyle(inbox)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(buildOpenAppPendingIntent(context))
            .build()

        notificationManager.notify(MISSED_SUMMARY_TAG, MISSED_NOTIFICATION_ID, notification)
    }

    /** Opens Lists: the summary covers several reminders, so it has no single list to open. */
    private fun buildOpenAppPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            MISSED_NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).apply {
                data = Uri.parse("jandal://list-reminders-missed")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(NAVIGATION_ROUTE_EXTRA, ROUTE_LISTS)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun showNotification(context: Context, reminder: DueReminder) {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        ensureChannel(notificationManager)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(reminder.listName.replaceFirstChar { it.uppercase() }.ifBlank { "List reminder" })
            .setContentText(reminder.itemText)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(buildOpenListPendingIntent(context, reminder))
            .build()

        notificationManager.notify(reminder.itemId.toNotificationId(), notification)
    }

    private fun ensureChannel(notificationManager: NotificationManager) {
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "List reminders",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Reminders for list items with a due date"
            },
        )
    }

    /**
     * Opens the list the reminder belongs to. The data URI keeps this PendingIntent distinct from other
     * activity intents (for example the stopwatch request), and the per-item request code keeps each
     * notification's target separate.
     */
    private fun buildOpenListPendingIntent(context: Context, reminder: DueReminder): PendingIntent =
        PendingIntent.getActivity(
            context,
            reminder.itemId.toNotificationId(),
            Intent(context, MainActivity::class.java).apply {
                data = Uri.parse("jandal://list-reminder/${reminder.itemId}")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(NAVIGATION_ROUTE_EXTRA, listReminderRoute(reminder.listId))
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        const val CHANNEL_ID = "list_due_channel"
        private const val MISSED_NOTIFICATION_ID = 1
        private const val MISSED_TAG_PREFIX = "list_missed:"
        private const val MISSED_SUMMARY_TAG = "list_missed_summary"
        /** The most lines the summary lists; the rest are counted in its title. */
        private const val MISSED_SUMMARY_LINES = 5
        private const val NAVIGATION_ROUTE_EXTRA = "navigation_route"
    }
}

/** A reminder to show: its item is open and its list is active and unarchived. */
internal data class DueReminder(val itemId: Long, val itemText: String, val listId: Long, val listName: String)

/** A reminder that fell due while the phone was off, with the time it was due (#2209). */
internal data class MissedReminder(val reminder: DueReminder, val dueAtMs: Long)

/**
 * Null when the reminder must stay silent: the item was deleted or ticked off, or its list was deleted or archived.
 * Reads only database rows, so renamed lists and edited items show their current text.
 */
internal fun dueReminderFor(item: ListItemEntity?, list: ListNameEntity?): DueReminder? {
    if (item == null || item.lifecycle != ListLifecycle.ACTIVE.name || item.checked) return null
    if (list == null || list.lifecycle != ListLifecycle.ACTIVE.name || list.archivedAt != null) return null
    return DueReminder(itemId = item.id, itemText = item.text, listId = list.id, listName = list.name)
}

/** Nav route for a list screen; accepted by the external-route allowlist in `KernelNavHost`. */
internal fun listReminderRoute(listId: Long): String = "lists/$listId"
