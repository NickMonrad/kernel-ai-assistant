package com.kernel.ai.feature.settings

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import com.kernel.ai.core.memory.dao.ListNameDao

private const val TAG = "ListsUiPreferences"

/** Item sort used when a list has no saved preference, or a saved value that cannot be decoded. */
val DEFAULT_ITEM_SORT = ItemSort.CREATED_NEWEST

/**
 * Device-local presentation preferences for the Lists drill-in screen.
 *
 * These are UI preferences only. They are deliberately kept out of the synced list/item state:
 * no change record is emitted, nothing is reconciled, and nothing is sent to remote providers.
 */
@Singleton
class ListsUiPreferences @Inject constructor(
    @Named("lists") private val dataStore: DataStore<Preferences>,
    private val listNameDao: ListNameDao,
) {
    /** Dispatcher for DataStore IO; replaced by the test scheduler in unit tests. */
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    /** Epoch millis for the quick-entry hint's idle reset; replaced by a fixed value in unit tests. */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /**
     * Saved item sort for [listId], or [DEFAULT_ITEM_SORT] when unset or undecodable.
     *
     * When a list with an initial sort is recreated under the same canonical title and default,
     * its explicit preference is carried forward from the newest deleted row.
     */
    suspend fun itemSortFor(listId: Long): ItemSort = withContext(ioDispatcher) {
        val storedPreferences = preferences()
        val stored = storedPreferences[itemSortKeyOf(listId)]
        if (stored != null) return@withContext decodeItemSort(stored)

        val list = listNameDao.getById(listId) ?: return@withContext DEFAULT_ITEM_SORT
        val previousStored = list.defaultItemSort?.let { defaultSort ->
            listNameDao.getDeletedByCanonicalTitleAndDefaultItemSort(list.canonicalTitle, defaultSort)
                .firstNotNullOfOrNull { previous -> storedPreferences[itemSortKeyOf(previous.id)] }
        }
        if (previousStored != null) {
            dataStore.edit { it[itemSortKeyOf(listId)] = previousStored }
            return@withContext decodeItemSort(previousStored)
        }

        list.defaultItemSort?.let(::decodeItemSort) ?: DEFAULT_ITEM_SORT
    }

    /** Saves the explicit sort for [listId] as device-local presentation state. */
    suspend fun setItemSort(listId: Long, sort: ItemSort) {
        withContext(ioDispatcher) {
            dataStore.edit { it[itemSortKeyOf(listId)] = sort.name }
        }
    }

    /** Stable item IDs of locally collapsed parent groups for [listId]. */
    suspend fun collapsedParentItemIdsFor(listId: Long): Set<String> = withContext(ioDispatcher) {
        preferences()[collapsedParentItemIdsKeyOf(listId)].orEmpty().toSet()
    }

    /** Persists the collapsed-parent set as device-local presentation state. */
    suspend fun setCollapsedParentItemIds(listId: Long, itemIds: Set<String>) {
        withContext(ioDispatcher) {
            val key = collapsedParentItemIdsKeyOf(listId)
            dataStore.edit { preferences ->
                if (itemIds.isEmpty()) preferences.remove(key) else preferences[key] = itemIds.toSet()
            }
        }
    }

    /** Atomically adds or removes one stable parent ID from the device-local collapsed set. */
    suspend fun setParentCollapsed(listId: Long, itemId: String, collapsed: Boolean) {
        withContext(ioDispatcher) {
            val key = collapsedParentItemIdsKeyOf(listId)
            dataStore.edit { preferences ->
                val updated = preferences[key].orEmpty().toMutableSet().apply {
                    if (collapsed) add(itemId) else remove(itemId)
                }
                if (updated.isEmpty()) preferences.remove(key) else preferences[key] = updated
            }
        }
    }

    /**
     * Whether the Enter-to-add hint is retired on this device: dismissed, or Enter used on the first
     * add of enough sheets. Shared across lists, because the hint is taught once per device.
     */
    fun observeQuickEntryHintRetired(): Flow<Boolean> = dataStore.data
        .catch { error ->
            if (error is IOException) {
                Log.e(TAG, "Lists preferences read failed, falling back to defaults", error)
                emit(emptyPreferences())
            } else throw error
        }
        .map { preferences ->
            quickEntryHintRetired(
                sheetsWithEnterAdd = activeQuickEntryOccasions(
                    storedOccasions = preferences[QUICK_ENTRY_SHEET_ENTER_ADDS_KEY] ?: 0,
                    lastAddAtMs = preferences[QUICK_ENTRY_LAST_ADD_KEY],
                    nowMs = clock(),
                ),
                dismissed = preferences[QUICK_ENTRY_HINT_DISMISSED_KEY] == true,
            )
        }

    /** Records one quick-entry add. [countsAsOccasion] marks a sheet's first Enter-add. */
    suspend fun recordQuickEntryAdd(countsAsOccasion: Boolean) {
        withContext(ioDispatcher) {
            val now = clock()
            dataStore.edit { prefs ->
                prefs[QUICK_ENTRY_SHEET_ENTER_ADDS_KEY] = quickEntryOccasionsAfterAdd(
                    storedOccasions = prefs[QUICK_ENTRY_SHEET_ENTER_ADDS_KEY] ?: 0,
                    lastAddAtMs = prefs[QUICK_ENTRY_LAST_ADD_KEY],
                    nowMs = now,
                    countsAsOccasion = countsAsOccasion,
                )
                prefs[QUICK_ENTRY_LAST_ADD_KEY] = now
            }
        }
    }

    /** Retires the Enter hint for good on this device. */
    suspend fun dismissQuickEntryHint() {
        withContext(ioDispatcher) {
            dataStore.edit { it[QUICK_ENTRY_HINT_DISMISSED_KEY] = true }
        }
    }

    private suspend fun preferences(): Preferences = dataStore.data
        .catch { error ->
            if (error is IOException) {
                Log.e(TAG, "Lists preferences read failed, falling back to defaults", error)
                emit(emptyPreferences())
            } else throw error
        }
        .first()
}

/** Preference key holding stable collapsed parent item IDs for one list. */
internal fun collapsedParentItemIdsKeyOf(listId: Long) =
    stringSetPreferencesKey("collapsed_parent_item_ids_$listId")

/** Preference key holding one list's saved [ItemSort] name. */
internal fun itemSortKeyOf(listId: Long) = stringPreferencesKey("item_sort_$listId")
private fun decodeItemSort(value: String): ItemSort =
    ItemSort.entries.firstOrNull { it.name == value } ?: DEFAULT_ITEM_SORT

/** Preference key: how many sheets have had an Enter-add on this device. */
private val QUICK_ENTRY_SHEET_ENTER_ADDS_KEY = intPreferencesKey("quick_entry_sheets_with_enter_add")

/** Preference key: whether the Enter hint was dismissed on this device. */
private val QUICK_ENTRY_HINT_DISMISSED_KEY = booleanPreferencesKey("quick_entry_hint_dismissed")

/** Preference key: epoch millis of the latest quick-entry add; an idle gap restarts the hint count. */
private val QUICK_ENTRY_LAST_ADD_KEY = longPreferencesKey("quick_entry_last_add_at_ms")
