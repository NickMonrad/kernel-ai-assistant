package com.kernel.ai.notification

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.entity.ListNameEntity
import com.kernel.ai.core.memory.notification.ListReminderMemory
import com.kernel.ai.core.memory.notification.missedListReminders
import com.kernel.ai.core.memory.notification.reminderKey

/**
 * The decisions for list reminders (#2209), kept apart from notification code so they can be tested. The alarm path
 * and the boot scan both go through here, and both record what they show in [memory].
 */
internal class MissedListReminderPlanner(private val memory: ListReminderMemory) {

    /**
     * An alarm fired for [item]. Returns the reminder to show, or null when it must stay silent. A shown reminder is
     * recorded under its due time, so a restart does not show it again as missed.
     */
    fun onAlarm(item: ListItemEntity?, list: ListNameEntity?): DueReminder? {
        val reminder = dueReminderFor(item, list) ?: return null
        val dueAtMs = item?.notificationTime ?: return null
        memory.markDelivered(listOf(reminderKey(reminder.itemId, dueAtMs)))
        return reminder
    }

    /**
     * After a boot: the reminders that fell due while the phone was off and were never shown. Due times after the
     * install mark (the first time this version ran) and at or before [bootNowMs]. Reminders due after [bootNowMs] are
     * left to their re-armed alarm, so one reminder is never both missed and scheduled (#2209). Does not record them;
     * call [markPresented] once they are shown.
     */
    fun missedAtBoot(
        rows: List<ListItemEntity>,
        listFor: (Long) -> ListNameEntity?,
        bootNowMs: Long,
        installDefaultMs: Long,
    ): List<MissedReminder> {
        memory.prune(rows)
        val installMark = memory.installMark(installDefaultMs)
        return missedListReminders(rows, bootNowMs, memory.delivered(), notBeforeMs = installMark)
            .mapNotNull { item ->
                val dueAtMs = item.notificationTime ?: return@mapNotNull null
                val reminder = dueReminderFor(item, listFor(item.listId)) ?: return@mapNotNull null
                MissedReminder(reminder, dueAtMs)
            }
    }

    fun markPresented(missed: List<MissedReminder>) {
        memory.markDelivered(missed.map { reminderKey(it.reminder.itemId, it.dueAtMs) })
    }
}
