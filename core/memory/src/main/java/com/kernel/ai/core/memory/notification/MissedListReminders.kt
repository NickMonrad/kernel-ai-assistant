package com.kernel.ai.core.memory.notification

import com.kernel.ai.core.memory.entity.ListItemEntity

/**
 * The key that records one list reminder as shown: its item and the due time it was shown for (#2209). A reminder
 * moved to another time gets a new key, so it can be missed and shown again.
 */
fun reminderKey(itemId: Long, dueAtMs: Long): String = "$itemId@$dueAtMs"

/**
 * List reminders that fell due while the phone was off and were never shown (#2209). An item that is still open,
 * whose due time is after [notBeforeMs] and at or before [nowMs], and whose exact reminder is not in [delivered].
 * [notBeforeMs] is the install mark: reminders that fell due before this version was installed are never missed.
 */
fun missedListReminders(
    items: List<ListItemEntity>,
    nowMs: Long,
    delivered: Set<String>,
    notBeforeMs: Long = Long.MIN_VALUE,
): List<ListItemEntity> =
    items.filter { item ->
        val dueAt = item.notificationTime ?: return@filter false
        !item.checked && dueAt > notBeforeMs && dueAt <= nowMs && reminderKey(item.id, dueAt) !in delivered
    }

/** [delivered] with [keys] added. Reminders already shown stay shown across restarts, updates and clock changes. */
fun markDelivered(delivered: Set<String>, keys: Collection<String>): Set<String> = delivered + keys

/**
 * Keeps only the keys whose row is still set to that exact due time, so the stored set does not grow without bound. A
 * deleted or rescheduled reminder drops its key. [items] must include done and deleted rows (#2209).
 */
fun pruneDelivered(delivered: Set<String>, items: List<ListItemEntity>): Set<String> {
    val current = items.mapNotNullTo(mutableSetOf()) { item -> item.notificationTime?.let { reminderKey(item.id, it) } }
    return delivered.filterTo(mutableSetOf()) { it in current }
}
