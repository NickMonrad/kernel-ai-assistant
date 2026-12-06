package com.kernel.ai.feature.chat

import com.kernel.ai.core.memory.repository.ConversationRepository
import io.mockk.coEvery

/**
 * Routes the user-message save through the mocked addMessage, so tests that stub addMessage for user turns see the message
 * ids. The in-flight marker is not modelled here; ChatViewModelInitTest models it with persisted state (#2389).
 */
internal fun ConversationRepository.routeUserMessagesThroughAddMessage(): ConversationRepository {
    val repository = this
    coEvery { repository.addUserMessageMarkingPending(any(), any(), any(), any()) } coAnswers {
        repository.addMessage(firstArg(), "user", thirdArg(), null, null)
        secondArg()
    }
    return repository
}
