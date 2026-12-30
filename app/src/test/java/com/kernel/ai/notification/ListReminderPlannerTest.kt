package com.kernel.ai.notification

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.entity.ListNameEntity
import com.kernel.ai.core.memory.notification.ListReminderMemory
import com.kernel.ai.core.memory.notification.pruneDelivered
import com.kernel.ai.core.memory.notification.reminderKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The receiver's decisions for list reminders (#2209): the alarm path and the boot scan both run through the planner,
 * so these tests exercise the production marking, not a copy of it.
 */
class ListReminderPlannerTest {
    private val now = 1_750_000_000_000L
    private val installMark = now - DAY_MS
    private val list = ListNameEntity(id = 1L, name = "shopping", lifecycle = "ACTIVE", archivedAt = null)

    private fun item(id: Long, dueAt: Long?, checked: Boolean = false) = ListItemEntity(
        id = id,
        listId = 1L,
        text = "item $id",
        checked = checked,
        notificationTime = dueAt,
        lifecycle = "ACTIVE",
    )

    /** An in-memory stand-in for the SharedPreferences store, so the planner's writes are visible to later scans. */
    private class FakeMemory(var installedAt: Long? = null) : ListReminderMemory {
        var keys = emptySet<String>()
        override fun delivered(): Set<String> = keys
        override fun markDelivered(keys: Collection<String>) {
            this.keys = this.keys + keys
        }
        override fun prune(items: List<ListItemEntity>) {
            keys = pruneDelivered(keys, items)
        }
        override fun installMark(defaultMs: Long): Long = installedAt ?: defaultMs.also { installedAt = it }
    }

    /** A boot scan. [installDefaultMs] is what the receiver passes: the package's lastUpdateTime. */
    private fun scan(
        planner: MissedListReminderPlanner,
        rows: List<ListItemEntity>,
        bootNow: Long = now,
    ) = planner.missedAtBoot(
        rows = rows,
        listFor = { list },
        bootNowMs = bootNow,
        installDefaultMs = installMark,
    )

    @Test
    fun `five old reminders and an empty store show nothing on the first restart after an update`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)
        val rows = (1L..5L).map { months -> item(months, now - months * 30L * DAY_MS) }

        assertTrue(scan(planner, rows).isEmpty())
    }

    @Test
    fun `a reminder due after the install mark is shown once`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)
        val rows = listOf(item(1L, now - 3_600_000L))

        val missed = scan(planner, rows)

        assertEquals(listOf(1L), missed.map { it.reminder.itemId })
    }

    @Test
    fun `a reminder shown by its alarm is not shown again as missed after a restart`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)
        val due = now - 60_000L
        val row = item(1L, due)

        assertEquals(1L, planner.onAlarm(row, list)?.itemId)
        assertTrue(scan(planner, listOf(row)).isEmpty())
    }

    @Test
    fun `a missed reminder shown at boot is not shown again after a second restart`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)
        val rows = listOf(item(1L, now - 60_000L))

        val first = scan(planner, rows)
        assertEquals(1, first.size)
        planner.markPresented(first)

        assertTrue(scan(planner, rows, bootNow = now + 3_600_000L).isEmpty())
    }

    @Test
    fun `a reminder that falls due during the boot restore is left to its alarm, not shown as missed too`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)
        val bootNow = now
        val dueDuringRestore = bootNow + 5_000L
        val rows = listOf(item(1L, dueDuringRestore))

        assertTrue(scan(planner, rows, bootNow = bootNow).isEmpty())
    }

    @Test
    fun `a done item is not shown and its alarm records nothing`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)

        assertNull(planner.onAlarm(item(1L, now - 60_000L, checked = true), list))
        assertTrue(memory.keys.isEmpty())
    }

    @Test
    fun `an alarm that fires records the reminder under its due time`() {
        val memory = FakeMemory(installedAt = installMark)
        val planner = MissedListReminderPlanner(memory)
        val due = now - 60_000L

        planner.onAlarm(item(1L, due), list)

        assertEquals(setOf(reminderKey(1L, due)), memory.keys)
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
