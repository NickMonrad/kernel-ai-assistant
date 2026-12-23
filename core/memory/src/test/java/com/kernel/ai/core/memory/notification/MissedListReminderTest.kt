package com.kernel.ai.core.memory.notification

import com.kernel.ai.alarm.isBootReminderRearmable
import com.kernel.ai.core.memory.entity.ListItemEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Missed list reminders after a restart (#2209): shown once, never for done items, never again after another restart. */
class MissedListReminderTest {
    private val now = 1_750_000_000_000L

    private fun item(id: Long, dueAt: Long?, checked: Boolean = false) = ListItemEntity(
        id = id,
        listId = 1L,
        text = "item $id",
        checked = checked,
        notificationTime = dueAt,
    )

    @Test
    fun `open reminder that fell due while the phone was off is missed`() {
        val missed = missedListReminders(listOf(item(1L, now - 60_000L)), now, delivered = emptySet())

        assertEquals(listOf(1L), missed.map { it.id })
    }

    @Test
    fun `reminder due exactly at boot is missed`() {
        val missed = missedListReminders(listOf(item(1L, now)), now, delivered = emptySet())

        assertEquals(listOf(1L), missed.map { it.id })
    }

    @Test
    fun `reminder still in the future is not missed, it stays scheduled`() {
        val missed = missedListReminders(listOf(item(1L, now + 1L)), now, delivered = emptySet())

        assertTrue(missed.isEmpty())
    }

    @Test
    fun `item with no reminder time is not missed`() {
        val missed = missedListReminders(listOf(item(1L, null)), now, delivered = emptySet())

        assertTrue(missed.isEmpty())
    }

    @Test
    fun `ticked off item is not missed`() {
        val missed = missedListReminders(listOf(item(1L, now - 60_000L, checked = true)), now, delivered = emptySet())

        assertTrue(missed.isEmpty())
    }

    @Test
    fun `reminder already shown is not missed again`() {
        val due = now - 60_000L
        val delivered = markDelivered(emptySet(), listOf(reminderKey(1L, due)))

        val missed = missedListReminders(listOf(item(1L, due)), now, delivered)

        assertTrue(missed.isEmpty())
    }

    @Test
    fun `reminder moved to a new past time is missed again`() {
        val delivered = markDelivered(emptySet(), listOf(reminderKey(1L, now - 120_000L)))

        val missed = missedListReminders(listOf(item(1L, now - 60_000L)), now, delivered)

        assertEquals(listOf(1L), missed.map { it.id })
    }

    @Test
    fun `marking a reminder shown keeps it shown after the next restart`() {
        val key = reminderKey(1L, now - 60_000L)
        val afterFirstBoot = markDelivered(emptySet(), listOf(key))
        // A later boot reads the stored set back unchanged, so the same key still excludes the reminder.
        val afterSecondBoot = markDelivered(afterFirstBoot, emptyList())

        assertTrue(afterSecondBoot.contains(key))
        assertTrue(missedListReminders(listOf(item(1L, now - 60_000L)), now, afterSecondBoot).isEmpty())
    }

    @Test
    fun `pruning keeps only keys for reminders still set to that time`() {
        val keep = reminderKey(1L, 100L)
        val rescheduled = reminderKey(2L, 200L)
        val deleted = reminderKey(3L, 300L)
        val rows = listOf(item(1L, 100L), item(2L, 999L))

        val pruned = pruneDelivered(setOf(keep, rescheduled, deleted), rows)

        assertEquals(setOf(keep), pruned)
    }

    @Test
    fun `reminder that fell due before the install mark is not missed on the first restart after an update`() {
        val installMark = now - DAY_MS
        val oldDue = now - 150L * DAY_MS // about five months before the update

        val missed = missedListReminders(listOf(item(1L, oldDue)), now, emptySet(), notBeforeMs = installMark)

        assertTrue(missed.isEmpty())
    }

    @Test
    fun `reminder due after the install mark is missed`() {
        val installMark = now - DAY_MS
        val due = now - 60_000L

        val missed = missedListReminders(listOf(item(1L, due)), now, emptySet(), notBeforeMs = installMark)

        assertEquals(listOf(1L), missed.map { it.id })
    }

    @Test
    fun `reminder already shown is not re-armed at boot when the clock was behind`() {
        val due = now + 60_000L
        val delivered = setOf(reminderKey(1L, due))

        assertFalse(isBootReminderRearmable(item(1L, due), now, delivered))
        assertTrue(isBootReminderRearmable(item(2L, due), now, delivered))
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
