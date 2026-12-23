package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.repository.ConversationRepository
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Stored native token counts of exchanges (#2880). */
class ConversationRepositoryExchangeTokensTest {

    private val messageDao: MessageDao = mockk(relaxed = true)
    private val repository = ConversationRepository(mockk(), mockk(), messageDao, mockk(), mockk(), mockk())

    @Test
    fun `an edit drops the chat's stored counts before the text changes`() = runTest {
        repository.updateMessage("m1", "new text")

        coVerifyOrder {
            messageDao.clearExchangeTokensInChatOf("m1")
            messageDao.updateContentAndThinking("m1", "new text", null)
        }
    }

    @Test
    fun `a count is saved on the reply`() = runTest {
        repository.saveExchangeTokens("reply-1", 240)

        coVerify(exactly = 1) { messageDao.updateExchangeTokens("reply-1", 240) }
    }
}
