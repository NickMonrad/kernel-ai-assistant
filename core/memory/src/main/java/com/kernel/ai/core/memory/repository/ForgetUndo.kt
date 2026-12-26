package com.kernel.ai.core.memory.repository

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
import com.kernel.ai.core.memory.entity.ImportantDateEntity
import com.kernel.ai.core.memory.entity.MemorySourceEntity
import com.kernel.ai.core.memory.entity.MessageEmbeddingEntity
import com.kernel.ai.core.memory.entity.UserProfileEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What the last "forget X" in chat removed, for a short time, so it can be undone (#2960). Only in the memory of this
 * process and never written anywhere: the forget has already deleted it from storage, and nothing may be left once the
 * time is over. It is dropped after [KEEP_MS], by any later forget or chat delete, when it is used, and when the app ends.
 */
object ForgetUndo {
    const val KEEP_MS = 10 * 60_000L

    /** Not a data class: its text must not reach a log through toString. */
    internal class Held(
        val core: List<CoreMemoryEntity>,
        val episodic: List<EpisodicMemoryEntity>,
        /** The links of the deleted memories, and those that memories which stay had to the hidden messages. */
        val links: List<MemorySourceEntity>,
        /** The text of each memory that stays and lost a link, by id. An edited memory does not get its old link back. */
        val linkedText: Map<String, String>,
        val messageIds: List<String>,
        val indexRows: List<MessageEmbeddingEntity>,
        val profile: UserProfileEntity?,
        val profileAfter: String?,
        val profileSentences: List<String>,
        val note: ForgetUndoNote,
        /** [ForgetState.forgets] when this forget committed. Another number means that a later forget ran. */
        val forgets: Long,
    ) {
        /** Those of [messageIds] that may be deleted for good (#2939). */
        val toDelete: List<String> get() = messageIds.filter { it in note.messagesToDelete }

        /** What an undo can still bring back once the messages [ids] are deleted (#2939), or null when that is nothing. */
        fun without(ids: Set<String>): Held? = Held(
            core, episodic, links, linkedText, messageIds.filter { it !in ids }, indexRows.filter { it.messageId !in ids },
            profile, profileAfter, profileSentences, note, forgets,
        ).takeIf { core.isNotEmpty() || episodic.isNotEmpty() || profile != null || note.dates.isNotEmpty() || it.messageIds.isNotEmpty() }
    }

    internal class Slot(val held: Held, val until: Long, val generation: Long) {
        var replyId: String? = null
    }

    /** Runs on during deep sleep. Tests replace it. */
    @VisibleForTesting var elapsedMs: () -> Long = { SystemClock.elapsedRealtime() }

    /** A coroutine's own delay stops during deep sleep, so the clock is read again this often once the app runs. */
    @VisibleForTesting var checkMs = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var timer: Job? = null
    private var slot: Slot? = null
    private var generation = 0L
    private val _undoableReply = MutableStateFlow<String?>(null)

    /** The message id of the reply that shows an Undo button: its forget can be undone, and the button was not tapped yet. */
    val undoableReply: StateFlow<String?> = _undoableReply

    /** After the forget's commit. */
    @Synchronized
    internal fun keep(held: Held) {
        clear()
        if (ForgetState.forgets() == held.forgets) hold(Slot(held, elapsedMs() + KEEP_MS, generation))
    }

    private fun hold(kept: Slot) {
        slot = kept
        _undoableReply.value = kept.replyId
        timer = scope.launch {
            while (true) {
                val left = kept.until - elapsedMs()
                if (left <= 0) break
                delay(minOf(left, checkMs))
            }
            expire(kept)
        }
    }

    @Synchronized
    private fun expire(kept: Slot) {
        if (slot === kept) clear()
    }

    /** The chat stored the reply to the forget. A bare "undo" straight after that reply means this forget. */
    @Synchronized
    fun repliedWith(messageId: String) {
        val kept = slot ?: return
        kept.replyId = messageId
        _undoableReply.value = messageId
    }

    /** The button was tapped: true once for a reply, so a double tap sends one undo. */
    fun tapped(messageId: String): Boolean = _undoableReply.compareAndSet(messageId, null)

    @Synchronized
    fun isReply(messageId: String): Boolean = slot?.replyId == messageId

    /** The messages that may be deleted after the forget with the reply [messageId], while it can be undone (#2939). */
    @Synchronized
    internal fun messagesToDelete(messageId: String): List<String> =
        slot?.takeIf { it.replyId == messageId && elapsedMs() < it.until && ForgetState.forgets() == it.held.forgets }?.held?.toDelete.orEmpty()

    /** Takes what is held out, so it is used once. [replyId]: only when that is the reply to this forget; null for any. */
    @Synchronized
    internal fun take(replyId: String?): Slot? {
        val kept = slot ?: return null
        if (elapsedMs() >= kept.until || ForgetState.forgets() != kept.held.forgets) {
            clear()
            return null
        }
        if (replyId != null && replyId != kept.replyId) return null
        timer?.cancel()
        slot = null
        _undoableReply.value = null
        return kept
    }

    /** The undo failed and changed nothing. Kept for the rest of its time, unless something ended it meanwhile. */
    @Synchronized
    internal fun putBack(kept: Slot) {
        if (slot == null && kept.generation == generation && elapsedMs() < kept.until) hold(kept)
    }

    /** Some of its messages were deleted (#2939): only [rest] can still be undone, for the rest of the time. */
    internal fun putBackRest(kept: Slot, rest: Held) =
        putBack(Slot(rest, kept.until, kept.generation).also { it.replyId = kept.replyId })

    /** Ends the undo and drops what was held. */
    @Synchronized
    fun clear() {
        generation++
        timer?.cancel()
        timer = null
        slot = null
        _undoableReply.value = null
    }
}

/**
 * What the reply to an undo needs to know about a forget (#2960). [memoryIds] and [summaryIds] are the memories and the chat
 * summaries as the question named them. [dates] are the saved dates that go too. [replacement] was saved in their place (#3051).
 */
class ForgetUndoNote(
    val memoryIds: Set<String>,
    val summaryIds: Set<String> = emptySet(),
    val dates: List<ImportantDateEntity> = emptyList(),
    val replacement: String? = null,
    /** The hidden messages that state the forgotten fact. No other hidden message may be deleted (#2939). */
    val messagesToDelete: Set<String> = emptySet(),
)

/** The messages that were deleted after a forget (#2939). */
class DeletedMessages(
    val count: Int,
    /** The forget can still be undone, without these messages. */
    val canUndo: Boolean,
    /** Chats whose title was the start of a deleted message. They have no title now. */
    val untitledChats: Set<String>,
    /** A chat of a deleted message still has a title, which may tell the fact. */
    val hasTitleLeft: Boolean,
)

/** What an undo brought back, and what it could not (#2960). [dates] are still to be saved by the caller. */
class ForgetUndone(
    val memories: List<String>,
    val summaries: Int,
    val lostSummaries: Int,
    val messages: Int,
    val lostMessages: Int,
    val profile: List<String>,
    /** The profile was changed after the forget, so [profile] was not put back. */
    val isProfileLost: Boolean,
    val dates: List<ImportantDateEntity>,
    val replacement: String?,
)
