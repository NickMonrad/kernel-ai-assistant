package com.kernel.ai.core.memory.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3069: the catch-up run reads [ConversationDao.getUndistilledCandidates]. A chat skipped for heat must stay in it, a
 * deleted chat and a chat whose messages were all forgotten must not, and a chat distilled since its last change must not.
 * Real in-memory Room database; no model is loaded.
 */
@RunWith(AndroidJUnit4::class)
class UndistilledCandidatesAndroidTest {

    private lateinit var database: KernelDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, KernelDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a chat skipped for heat stays a candidate, a deleted or fully forgotten chat does not, and a distilled chat does not`() = runBlocking {
        val conversations = database.conversationDao()
        val messages = database.messageDao()

        // Skipped for heat: never distilled, four model-facing messages. It must stay a candidate.
        seedChat(id = "skipped", forgottenIds = emptySet())
        // Deleted after the skip: the row and its messages are gone.
        seedChat(id = "deleted", forgottenIds = emptySet())
        conversations.delete(conversations.getById("deleted") ?: error("seeded chat missing"))
        // Every message forgotten: nothing model-facing is left to summarise.
        seedChat(id = "forgotten", forgottenIds = setOf("forgotten-1", "forgotten-2", "forgotten-3", "forgotten-4"))
        // Distilled after its last change: not waiting.
        seedChat(id = "distilled", forgottenIds = emptySet(), lastDistilledAt = 500L, updatedAt = 100L)

        val candidates = conversations.getUndistilledCandidates(minMessages = 4).map { it.id }

        assertEquals(listOf("skipped"), candidates)
        assertEquals(0, messages.getModelFacingByConversation("deleted").size)
    }

    private suspend fun seedChat(
        id: String,
        forgottenIds: Set<String>,
        lastDistilledAt: Long? = null,
        updatedAt: Long = 100L,
    ) {
        database.conversationDao().insert(
            ConversationEntity(id = id, title = null, createdAt = 1L, updatedAt = updatedAt, lastDistilledAt = lastDistilledAt),
        )
        (1..4).forEach { n ->
            val messageId = forgottenIds.elementAtOrNull(n - 1) ?: "$id-$n"
            database.messageDao().insert(
                MessageEntity(
                    id = messageId,
                    conversationId = id,
                    role = if (n % 2 == 1) "user" else "assistant",
                    content = "message $n",
                    thinkingText = null,
                    timestamp = 200L + n,
                    forgetState = if (messageId in forgottenIds) "forgotten" else null,
                ),
            )
        }
    }
}
