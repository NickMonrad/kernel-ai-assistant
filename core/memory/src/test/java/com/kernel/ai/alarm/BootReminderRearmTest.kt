package com.kernel.ai.alarm

import com.kernel.ai.core.memory.entity.ListItemEntity
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BootReminderRearmTest {
    private val now = 1_750_000_000_000L

    @Test
    fun `past reminder is not rearmed at boot so it does not re-fire`() {
        val item = ListItemEntity(listId = 1L, text = "buy milk", notificationTime = now - 60_000L)

        assertFalse(isBootReminderRearmable(item, now))
    }

    @Test
    fun `reminder due exactly at boot is not rearmed`() {
        val item = ListItemEntity(listId = 1L, text = "buy milk", notificationTime = now)

        assertFalse(isBootReminderRearmable(item, now))
    }

    @Test
    fun `future reminder is rearmed at boot`() {
        val item = ListItemEntity(listId = 1L, text = "buy milk", notificationTime = now + 60_000L)

        assertTrue(isBootReminderRearmable(item, now))
    }

    @Test
    fun `checked reminder is not rearmed even when its time is in the future`() {
        val item = ListItemEntity(
            listId = 1L,
            text = "buy milk",
            checked = true,
            notificationTime = now + 60_000L,
        )

        assertFalse(isBootReminderRearmable(item, now))
    }

    @Test
    fun `item without a reminder time is not rearmed`() {
        val item = ListItemEntity(listId = 1L, text = "buy milk", notificationTime = null)

        assertFalse(isBootReminderRearmable(item, now))
    }
}
