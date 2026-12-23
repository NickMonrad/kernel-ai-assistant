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
    fun asked() = memoryRepository.forgetAsked()

    /** Runs to the end once the user has confirmed, also when they leave the screen. */
    suspend fun delete(coreIds: List<String> = emptyList(), episodicIds: List<String> = emptyList()) {
        if (coreIds.isEmpty() && episodicIds.isEmpty()) return
        withContext(NonCancellable) {
            // From before the messages are read, so a reply saved in between is marked too (#3050).
            ForgetState.whileForgetting {
                val memories = memoryRepository.memoriesToForget(coreIds, episodicIds)
                val stored = memoryRepository.messagesForForgetMatching(excludeMessageId = null)
                val name = ForgetUserName(userProfileRepository.getName())
                val messageIds = withContext(Dispatchers.Default) { messagesToForget(memories, stored, name) }
                memoryRepository.forgetMemoriesAndMessages(coreIds, episodicIds, messageIds.toList())
            }
        }
    }

    /** Every episodic memory, whatever the screen's search shows. */
    suspend fun deleteAllEpisodic() = withContext(NonCancellable) {
        delete(episodicIds = memoryRepository.observeEpisodicMemories().first().map { it.id })
    }

    companion object {
        /**
         * The messages that go with [memories]:
         * - those a core memory is linked to: the link was made because the message states it;
         * - of those a chat summary is linked to, only the ones that "forget X" finds for its text. A summary is linked to
         *   every message of its run, and most of them are about something else;
         * - linked or not, any message that states a whole memory, such as Jandal's reply, or the message behind a memory
         *   saved before links existed. See [ForgetMessageMatcher.messagesStating].
         *
         * When a summary fits none of its messages, none are marked. They are not summarised again: a stored run moves the
         * chat's stamp past every message it read.
         */
        fun messagesToForget(
            memories: List<ForgetMemorySource>,
            stored: List<ForgetMessageSource>,
            name: ForgetUserName,
        ): Set<String> {
            val byId = stored.associateBy { it.id }
            val linked = memories.flatMap { memory ->
                if (memory.isCore) return@flatMap memory.messageIds
                val run = memory.messageIds.mapNotNull(byId::get)
                factsOf(memory, name).filter(ForgetMemoryMatcher::isSpecificEnough)
                    .flatMap { ForgetMessageMatcher.matchingMessages(it, run, name.stems) }.map { it.id }
            }
            val facts = memories.filter { it.isUserFact }.flatMap { factsOf(it, name) }
            return linked.toSet() + ForgetMessageMatcher.messagesStating(facts, stored, name.stems)
        }

        /** The statements in a memory. One that starts with "he" or "they" does not say who, so it is left out. */
        private fun factsOf(memory: ForgetMemorySource, name: ForgetUserName): List<String> =
            ForgetMemoryMatcher.clauses(name.shorten(memory.content))
                .filter { it.substringBefore(' ').lowercase().substringBefore('\'').substringBefore('’') !in UNNAMED }

        private val UNNAMED = setOf("he", "she", "they", "it", "his", "her", "their", "its", "this", "that", "there")
    }
}
