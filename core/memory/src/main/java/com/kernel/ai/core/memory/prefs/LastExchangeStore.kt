package com.kernel.ai.core.memory.prefs

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "LastExchangeStore"
private const val FILE_NAME = "last_exchange"
private val Context.lastExchangeDataStore by preferencesDataStore(
    name = FILE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * The chat of the newest question and answer (#3389). It holds no words of the chat.
 *
 * [endedAt] is the time since boot, in milliseconds, so a changed clock or time zone does not matter; [bootCount] says
 * which boot. [allLocked] is true only when every turn ran, and every reply was saved, on a locked phone that may not read
 * personal things. [openYesNo] says that the last reply asked for a yes before an action.
 */
data class LastExchange(
    val chatId: String,
    val endedAt: Long,
    val bootCount: Int,
    val allLocked: Boolean,
    val openYesNo: Boolean = false,
)

/** Where [LastExchangeStore] keeps its one record. */
interface LastExchangeFile {
    suspend fun read(): LastExchange?
    suspend fun write(exchange: LastExchange)

    /** Removes the record. Needs no free space, so it works when [write] fails on a full disk. */
    suspend fun delete()
}

/**
 * Remembers the last chat, so that "Hey Jandal" soon after an answer carries on in it (#3389).
 *
 * Times are kept in memory and written in the background. The end of [LastExchange.allLocked] is written before the turn
 * goes on: a killed process must never leave a chat with unlocked turns marked as safe for a locked phone.
 */
@Singleton
class LastExchangeStore(
    private val file: LastExchangeFile,
    private val sinceBootMs: () -> Long,
    private val bootCount: () -> Int,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        file = PreferencesExchangeFile(context),
        sinceBootMs = SystemClock::elapsedRealtime,
        bootCount = { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, NO_BOOT_COUNT) },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    private val lock = Any()
    private val writes = Mutex()

    // All guarded by [lock].
    private var loaded = false
    private var current: LastExchange? = null
    private var running = false
    private var turn = 0L
    private var shownChat: String? = null
    private var chatAtRequest: String? = null

    /** The last exchange, or null when there is none or its record cannot be read. */
    suspend fun last(): LastExchange? {
        load()
        return synchronized(lock) { current }
    }

    /** Whether [exchange] ended at most [CARRY_ON_MS] ago, or is still being answered or spoken. */
    fun isRecent(exchange: LastExchange): Boolean {
        if (exchange.bootCount == NO_BOOT_COUNT || exchange.bootCount != bootCount()) return false
        val age = sinceBootMs() - exchange.endedAt
        val stillRunning = synchronized(lock) { running && current?.chatId == exchange.chatId }
        return age in 0..(if (stillRunning) LONGEST_ANSWER_MS else CARRY_ON_MS)
    }

    /** Whether [chatId] is the last chat, and its exchange is recent. */
    fun isRecent(chatId: String): Boolean = synchronized(lock) { current?.takeIf { it.chatId == chatId } }?.let(::isRecent) == true

    /** True when all of [chatId] was said on a locked phone. Any chat but the last one counts as not. */
    fun isAllLocked(chatId: String): Boolean = synchronized(lock) { current?.let { it.chatId == chatId && it.allLocked } == true }

    /** True when the last reply in [chatId] asked for a yes before an action. */
    fun hasOpenYesNo(chatId: String): Boolean = synchronized(lock) { current?.let { it.chatId == chatId && it.openYesNo } == true }

    /**
     * A turn starts in [chatId]. [isNewChat]: nothing was said in it yet. [personalAllowed]: this turn may read personal
     * things. Returns the number that [turnEnded] takes.
     */
    suspend fun turnStarted(chatId: String, isNewChat: Boolean, personalAllowed: Boolean): Long {
        load()
        var number = 0L
        update { last ->
            running = true
            number = ++turn
            val lockedSoFar = if (last?.chatId == chatId) last.allLocked else isNewChat
            exchangeNow(chatId, allLocked = lockedSoFar && !personalAllowed)
        }
        return number
    }

    /** A reply is saved in [chatId]. Called before the write, so a personal reply is never in a chat still marked as safe. */
    suspend fun replySaved(chatId: String, personalAllowed: Boolean) {
        load()
        update { last ->
            when {
                last?.chatId == chatId ->
                    exchangeNow(chatId, allLocked = last.allLocked && !personalAllowed, openYesNo = last.openYesNo)
                // Another chat is being answered now: a late reply does not take its place.
                running -> last
                else -> exchangeNow(chatId, allLocked = false)
            }
        }
    }

    /** Turn [number] of [chatId] is over, or its speech is. With [stillSpeaking] the exchange goes on until the speech ends. */
    fun turnEnded(chatId: String, number: Long, openYesNo: Boolean, stillSpeaking: Boolean) {
        synchronized(lock) {
            val last = current?.takeIf { it.chatId == chatId && number == turn } ?: return
            running = stillSpeaking
            current = last.copy(endedAt = sinceBootMs(), openYesNo = openYesNo)
        }
        scope.launch { write() }
    }

    /** The chat on the screen now, or null for [chatId] when it left the screen. */
    fun chatShown(chatId: String, shown: Boolean) = synchronized(lock) {
        if (shown) shownChat = chatId else if (shownChat == chatId) shownChat = null
    }

    /** A command came in from outside the app. It closes the chat on the screen, so that chat is noted here first. */
    fun noteChatAtRequest(spoken: Boolean) = synchronized(lock) { chatAtRequest = shownChat.takeIf { spoken } }

    /** The chat that was on the screen when the command came in. Each command takes it once. */
    fun takeChatAtRequest(): String? = synchronized(lock) { chatAtRequest.also { chatAtRequest = null } }

    private fun exchangeNow(chatId: String, allLocked: Boolean, openYesNo: Boolean = false) =
        LastExchange(chatId, sinceBootMs(), bootCount(), allLocked, openYesNo)

    private suspend fun update(change: (LastExchange?) -> LastExchange?) {
        val noLongerSafe = synchronized(lock) {
            val before = current
            val after = change(before)
            current = after
            before?.allLocked == true && after?.chatId == before.chatId && !after.allLocked
        }
        // In the store's own scope: a caller that is cancelled, or blocks the main thread, must not hold up the next write.
        val saved = scope.launch { write() }
        if (noLongerSafe) saved.join()
    }

    private suspend fun write() = writes.withLock {
        val exchange = synchronized(lock) { current } ?: return@withLock
        try {
            file.write(exchange)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not save the last exchange: ${e.javaClass.simpleName}")
            deleteOld()
        }
    }

    /** The record on disk is older than the chat and can still say that all of it was said locked. No record is a new chat. */
    private suspend fun deleteOld() = try {
        file.delete()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Could not delete the last exchange: ${e.javaClass.simpleName}")
    }

    private suspend fun load() {
        if (synchronized(lock) { loaded }) return
        val saved = try {
            file.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the last exchange: ${e.javaClass.simpleName}")
            null
        }
        synchronized(lock) {
            if (!loaded) {
                current = saved
                loaded = true
            }
        }
    }

    companion object {
        /** How long after the last answer spoken words carry on in the same chat (#3389, owner). */
        const val CARRY_ON_MS = 3 * 60_000L

        /** An answer that is still running after this long is taken as lost. */
        const val LONGEST_ANSWER_MS = 15 * 60_000L

        /** The phone did not give a boot count, so no time can be compared. */
        const val NO_BOOT_COUNT = -1
    }
}

internal class PreferencesExchangeFile(private val context: Context) : LastExchangeFile {
    private val chatId = stringPreferencesKey("chat_id")
    private val endedAt = longPreferencesKey("ended_at")
    private val bootCount = intPreferencesKey("boot_count")
    private val allLocked = booleanPreferencesKey("all_locked")
    private val openYesNo = booleanPreferencesKey("open_yes_no")

    override suspend fun read(): LastExchange? {
        val prefs = context.lastExchangeDataStore.data.first()
        return LastExchange(
            chatId = prefs[chatId] ?: return null,
            endedAt = prefs[endedAt] ?: return null,
            bootCount = prefs[bootCount] ?: return null,
            allLocked = prefs[allLocked] ?: false,
            openYesNo = prefs[openYesNo] ?: false,
        )
    }

    /** The file itself is removed: an edit of the store would have to write. The store writes the whole record the next time. */
    override suspend fun delete() {
        val file = context.preferencesDataStoreFile(FILE_NAME)
        if (!file.delete() && file.exists()) throw IOException("not deleted")
    }

    override suspend fun write(exchange: LastExchange) {
        context.lastExchangeDataStore.edit { prefs ->
            prefs[chatId] = exchange.chatId
            prefs[endedAt] = exchange.endedAt
            prefs[bootCount] = exchange.bootCount
            prefs[allLocked] = exchange.allLocked
            prefs[openYesNo] = exchange.openYesNo
        }
    }
}
