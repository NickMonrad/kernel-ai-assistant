package com.kernel.ai.core.skills.intent

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val TAG = "LockedActionPrefs"
private val Context.lockedActionPrefsDataStore by preferencesDataStore(name = "locked_action_preferences")

/**
 * The lock-screen opt-in and its one-time prompts (#2673). Off by default. [cachedOptIn] is read synchronously by the
 * gate on every action, so [setOptIn] writes it through as well as to DataStore.
 */
@Singleton
class LockedActionPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val optInKey = booleanPreferencesKey("locked_action_opt_in")
    private val explainedKey = booleanPreferencesKey("locked_action_explained")
    private val offerPendingKey = booleanPreferencesKey("locked_action_offer_pending")
    private val offeredKey = booleanPreferencesKey("locked_action_offered")

    private val store get() = context.lockedActionPrefsDataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile var cachedOptIn: Boolean = false
        private set

    private fun read(block: (Preferences) -> Boolean): Flow<Boolean> = store.data
        .catch { e ->
            if (e is IOException) {
                Log.e(TAG, "Failed reading locked-action preferences; using defaults", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map(block)

    /** "Let Jandal do things while your phone is locked". False until the user turns it on while unlocked. */
    val optIn: Flow<Boolean> = read { it[optInKey] ?: false }

    /** The one-time explanation has been shown (when the setting was first turned on). */
    val explained: Flow<Boolean> = read { it[explainedKey] ?: false }

    /** A locked turn was blocked and the one-time offer is waiting for the next unlock. */
    val offerPending: Flow<Boolean> = read { (it[offerPendingKey] ?: false) && it[offeredKey] != true }

    // Must stay below optIn: the IO collector reads it, and a property is null until its initialiser has run (#2720).
    init {
        scope.launch { optIn.collect { cachedOptIn = it } }
    }

    suspend fun setOptIn(enabled: Boolean) {
        cachedOptIn = enabled
        store.edit { it[optInKey] = enabled }
    }

    suspend fun markExplained() {
        store.edit { it[explainedKey] = true }
    }

    /** Called when a locked turn is blocked: the offer is shown after the next unlock, once only. */
    suspend fun markBlockedWhileLocked() {
        store.edit { prefs -> if (prefs[offeredKey] != true) prefs[offerPendingKey] = true }
    }

    /** The offer has been shown or dismissed. It is never shown again. */
    suspend fun markOffered() {
        store.edit {
            it[offeredKey] = true
            it[offerPendingKey] = false
        }
    }
}
