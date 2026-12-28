package com.kernel.ai.core.memory.notification

import com.kernel.ai.core.memory.entity.ListItemEntity

/**
 * What the list reminder path remembers across restarts (#2209): which reminders were shown, and when this version was
 * installed. [ListReminderDeliveryStore] is the production implementation.
 */
interface ListReminderMemory {
    fun delivered(): Set<String>

    /** Records [keys] as shown. */
    fun markDelivered(keys: Collection<String>)

    /** Drops keys whose reminder no longer exists at that time. [items] must include done and deleted rows. */
    fun prune(items: List<ListItemEntity>)

    /** The install mark: the stored value, or [defaultMs] saved as the mark the first time it is asked for. */
    fun installMark(defaultMs: Long): Long
}
