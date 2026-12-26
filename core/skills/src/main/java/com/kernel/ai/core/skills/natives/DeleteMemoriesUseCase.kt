package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMemorySource
import com.kernel.ai.core.memory.repository.ForgetMessageSource
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Deletes memories from the Memory screen, with the chat messages that would bring them back (#3116). It ends in the same
 * transaction as "forget X" (#2954): the messages stay visible in the chat, but are no longer summarised, searched or
 * replayed. The screen shows no list of messages, so only those that [messagesToForget] is sure of go.
 */
class DeleteMemoriesUseCase @Inject constructor(
    private val memoryRepository: MemoryRepository,
    private val userProfileRepository: UserProfileRepository,
) {
    /**
     * The screen asks "Delete memory?". As for the question of "forget X", a chat summary that is being written now is
     * dropped, so it cannot save the fact while the user decides (#2939). The chat is summarised again later.
     */
    fun asked() {
        askedAt = System.currentTimeMillis()
        memoryRepository.forgetAsked()
    }

    @Volatile private var askedAt = Long.MAX_VALUE

    /** Runs to the end once the user has confirmed, also when they leave the screen. */
    suspend fun delete(coreIds: List<String> = emptyList(), episodicIds: List<String> = emptyList()) {
        if (coreIds.isEmpty() && episodicIds.isEmpty()) return
        val questionAt = askedAt
        forget(coreIds, episodicIds) { memories, name ->
            // A summary that began after the question and is stored by now can hold the same fact again.
            val since = memoryRepository.observeEpisodicMemories().first().filter { it.createdAt >= questionAt && it.id !in episodicIds }
            episodicIds + withContext(Dispatchers.Default) { rowsStating(memories, since.map { it.id to it.content }, name) }
        }
    }

    /** Every episodic memory, whatever the screen's search shows, archived ones too. */
    suspend fun deleteAllEpisodic() = forget(emptyList()) { _, _ -> memoryRepository.observeEpisodicMemories().first().map { it.id } }

    private suspend fun forget(
        coreIds: List<String>,
        shown: List<String> = emptyList(),
        episodicToForget: suspend (List<ForgetMemorySource>, ForgetUserName) -> List<String>,
    ) = withContext(NonCancellable) {
        // From before the messages are read, so a reply saved in between is marked too (#3050), and no summary is stored
        // until the transaction is over.
        ForgetState.whileForgetting {
            val name = ForgetUserName(userProfileRepository.getName())
            // This read is a transaction: it waits for a summary that is being stored, so the rows read next have it.
            val asked = memoryRepository.memoriesToForget(coreIds, shown)
            val episodicIds = episodicToForget(asked, name)
            if (coreIds.isEmpty() && episodicIds.isEmpty()) return@whileForgetting
            val memories = if (episodicIds == shown) asked else memoryRepository.memoriesToForget(coreIds, episodicIds)
            val stored = memoryRepository.messagesForForgetMatching(excludeMessageId = null)
            val messageIds = withContext(Dispatchers.Default) { messagesToForget(memories, stored, name) }
            memoryRepository.forgetMemoriesAndMessages(coreIds, episodicIds, messageIds.toList())
        }
    }

    companion object {
        /**
         * The messages that go with [memories]:
         * - those a core memory is linked to: the link was made because the message states it;
         * - linked or not, any message that states a whole memory, such as Jandal's reply, or the message behind a memory
         *   saved before links existed. See [ForgetMessageMatcher.messagesStating]. The links of a chat summary add nothing:
         *   it is linked to every message of its run, and most of them are about something else.
         *
         * When a summary fits none of its messages, none are marked. They are not summarised again: a stored run moves the
         * chat's stamp past every message it read.
         */
        fun messagesToForget(
            memories: List<ForgetMemorySource>,
            stored: List<ForgetMessageSource>,
            name: ForgetUserName,
        ): Set<String> {
            val linked = memories.filter { it.isCore }.flatMap { it.messageIds }
            val facts = memories.filter { it.isUserFact }.flatMap { factsOf(it, name) }
            return linked.toSet() + ForgetMessageMatcher.messagesStating(facts, stored, name.stems)
        }

        /**
         * Of the messages that a forget in chat hid, those it may offer to delete for good (#2939): each states the forgotten fact,
         * or is what a forgotten memory was made from ([sourceIds]). One that only shares words with it is hidden, and stays.
         */
        internal fun messagesToDelete(plan: ForgetPlan, deletion: ForgetDeletion, sourceIds: Set<String>): Set<String> {
            val ids = deletion.messages.map { it.id }.toSet()
            // Those were read as giving this person's day, not found by their words (#2958).
            if (plan.aboutDate) return ids
            val hidden = deletion.messages.map { ForgetMessageSource(it.id, it.conversationId, it.role, it.text) }
            val memories = deletion.memories.map { ForgetMemorySource(it.id, it.text, it.isCore, isUserFact = true, messageIds = emptyList()) }
            val request = ForgetMemorySource("", plan.query, isCore = false, isUserFact = plan.statesFact, messageIds = emptyList())
            // "✓ Saved: "My ferret is called Biscuit"." With the closing quote, so "I have a car" is not found in "I have a car to sell".
            val quoting = hidden.filter { m -> memories.any { "\"${it.content.trimEnd('.', '!')}\"" in m.content.replace(QUOTE_END, "\"") } }
            return messagesToForget(memories + request, hidden, plan.name) + quoting.map { it.id } + (sourceIds intersect ids)
        }

        /** The ids of the summary [rows] that state the whole of one of [memories]: "The user lives in Karori". */
        internal fun rowsStating(memories: List<ForgetMemorySource>, rows: List<Pair<String, String>>, name: ForgetUserName): Set<String> =
            ForgetMessageMatcher.messagesStating(
                memories.filter { it.isUserFact }.flatMap { factsOf(it, name) },
                rows.map { (id, text) -> ForgetMessageSource(id, "", "user", name.shorten(text)) },
                name.stems + "user",
            )

        /** The statements in a memory. One that starts with "he" or "they" does not say who, so it is left out. */
        private fun factsOf(memory: ForgetMemorySource, name: ForgetUserName): List<String> =
            ForgetMemoryMatcher.clauses(name.shorten(memory.content))
                .filter { it.substringBefore(' ').lowercase().substringBefore('\'').substringBefore('’') !in UNNAMED }

        private val QUOTE_END = Regex("[.!]+\"")
        private val UNNAMED = setOf("he", "she", "they", "it", "his", "her", "their", "its", "this", "that", "there")
    }
}
