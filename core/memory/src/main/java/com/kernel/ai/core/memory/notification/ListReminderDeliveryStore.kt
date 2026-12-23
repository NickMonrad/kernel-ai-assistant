package com.kernel.ai.core.memory.notification

import android.content.Context
import com.kernel.ai.core.memory.entity.ListItemEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers which list reminders were already shown (#2209), in SharedPreferences rather than a Room column, so no
 * schema change is needed. Writes are committed before the caller returns, so a reminder shown just before a restart is
 * still recorded.
 */
@Singleton
class ListReminderDeliveryStore @Inject constructor(
    @ApplicationContext context: Context,
) : ListReminderMemory {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    override fun delivered(): Set<String> = synchronized(lock) { prefs.getStringSet(KEY_DELIVERED, emptySet()).orEmpty().toSet() }

    /** Records [keys] as shown. Keys already recorded are unchanged. */
    override fun markDelivered(keys: Collection<String>) {
        if (keys.isEmpty()) return
        synchronized(lock) { write(markDelivered(delivered(), keys)) }
    }

    /** Drops keys whose reminder no longer exists at that time. [items] must include done and deleted rows. */
    override fun prune(items: List<ListItemEntity>) {
        synchronized(lock) { write(pruneDelivered(delivered(), items)) }
    }

    override fun installMark(defaultMs: Long): Long = synchronized(lock) {
        if (prefs.contains(KEY_INSTALL_MARK)) {
            prefs.getLong(KEY_INSTALL_MARK, defaultMs)
        } else {
            defaultMs.also { prefs.edit().putLong(KEY_INSTALL_MARK, it).commit() }
        }
    }

    private fun write(keys: Set<String>) {
        prefs.edit().putStringSet(KEY_DELIVERED, keys.toSet()).commit()
    }

    private companion object {
        const val PREFS_NAME = "list_reminder_delivery"
        const val KEY_DELIVERED = "delivered"
        const val KEY_INSTALL_MARK = "install_mark_ms"
    }
}
