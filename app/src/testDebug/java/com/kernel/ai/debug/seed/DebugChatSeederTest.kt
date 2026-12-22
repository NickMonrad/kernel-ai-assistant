package com.kernel.ai.debug.seed

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** In-memory [SeedStore]. Mirrors the Room behaviour the seeder relies on: cascade on chat delete, one row per message. */
private class FakeSeedStore(private val embedEnabled: Boolean = true) : SeedStore {
    val conversations = linkedMapOf<String, String>()
    val messages = mutableListOf<SeedMessageRow>()
    val contents = mutableMapOf<String, String>()
    val episodic = mutableListOf<SeedEpisodicRow>()
    var core = 0
    val deletedEpisodic = mutableListOf<String>()
    val deletedChats = mutableListOf<String>()
    private val embedded = mutableSetOf<String>()

    override suspend fun conversationIds() = conversations.keys.toList()

    override suspend fun messageRows() = messages.map { it.copy(embedded = it.id in embedded) }

    override suspend fun episodicRows() = episodic.toList()

    override suspend fun coreRowCount() = core

    override suspend fun insertChat(conversationId: String, title: String, messages: List<SeedMessage>): List<String> {
        conversations[conversationId] = title
        return messages.map { m ->
            val id = "${conversationId}-m${this.messages.size}"
            this.messages += SeedMessageRow(id, conversationId, embedded = false)
            contents[id] = m.content
            id
        }
    }

    override suspend fun indexMessage(messageId: String, conversationId: String, content: String) {
        if (embedEnabled && content.isNotBlank()) embedded += messageId
    }

    override suspend fun hasEmbedding(messageId: String) = messageId in embedded

    override suspend fun deleteEpisodic(episodicId: String) {
        deletedEpisodic += episodicId
        episodic.removeAll { it.id == episodicId }
    }

    override suspend fun deleteConversation(conversationId: String) {
        deletedChats += conversationId
        conversations.remove(conversationId)
        messages.removeAll { it.conversationId == conversationId }
    }
}

class DebugChatSeederTest {

    @Test
    fun `seed writes every chat and every message embedded, and reports complete`() = runTest {
        val store = FakeSeedStore()
        val report = DebugChatSeeder(store, nonce = { "n1" }).seed(SeedRequest(chats = 5, turnsPerChat = 3, seed = 4L))

        assertEquals(5, store.conversations.size)
        assertEquals(30, report.messages)
        assertEquals(30, report.embedded)
        assertTrue(report.complete)
        assertTrue(store.conversations.keys.all(DebugChatSeedPlan::isSeededConversationId))
    }

    @Test
    fun `seed reports every message without an embedding and is not complete`() = runTest {
        val store = FakeSeedStore(embedEnabled = false)
        val report = DebugChatSeeder(store, nonce = { "n2" }).seed(SeedRequest(chats = 2, turnsPerChat = 2, seed = 4L))

        assertEquals(8, report.messages)
        assertEquals(0, report.embedded)
        assertEquals(8, report.missingMessageIds.size)
        assertFalse(report.complete)
    }

    @Test
    fun `seeded message content never collides with the recall driver values`() = runTest {
        val store = FakeSeedStore()
        DebugChatSeeder(store, nonce = { "n3" }).seed(SeedRequest(chats = 20, seed = 2L, topic = SeedTopic.MIXED))
        store.contents.values.forEach { assertFalse(DriverValueGuard.collides(it), "collides: $it") }
    }

    @Test
    fun `clear deletes only seeded chats, their messages and their episodic memories`() = runTest {
        val store = FakeSeedStore()
        val seeder = DebugChatSeeder(store, nonce = { "n4" })
        seeder.seed(SeedRequest(chats = 3, turnsPerChat = 2, seed = 9L))

        val realChat = "3f2a0c1e-9b7d-4c55-8f0e-1a2b3c4d5e6f"
        store.conversations[realChat] = "Real chat"
        store.messages += SeedMessageRow("real-m1", realChat, embedded = true)
        store.episodic += SeedEpisodicRow("ep-real", realChat)
        val seededChat = store.conversations.keys.first(DebugChatSeedPlan::isSeededConversationId)
        store.episodic += SeedEpisodicRow("ep-seeded", seededChat)

        val report = seeder.clear()

        assertEquals(3, report.chatsDeleted)
        assertEquals(1, report.episodicDeleted)
        assertEquals(listOf(realChat), store.conversations.keys.toList())
        assertEquals(listOf("real-m1"), store.messages.map { it.id })
        assertEquals(listOf(SeedEpisodicRow("ep-real", realChat)), store.episodic)
        assertEquals(listOf("ep-seeded"), store.deletedEpisodic)
        assertTrue(store.deletedChats.none { it == realChat })
    }

    @Test
    fun `clear with nothing seeded deletes nothing`() = runTest {
        val store = FakeSeedStore()
        store.conversations["3f2a0c1e"] = "Real"
        val report = DebugChatSeeder(store).clear()
        assertEquals(0, report.chatsDeleted)
        assertEquals(setOf("3f2a0c1e"), store.conversations.keys)
    }

    @Test
    fun `status counts seeded and all chats, embedded and unembedded messages, episodic and core rows`() = runTest {
        val seededChat = DebugChatSeedPlan.conversationId(1L, 1, "x")
        val realChat = "real-chat"
        val messages = listOf(
            SeedMessageRow("s1", seededChat, embedded = true),
            SeedMessageRow("s2", seededChat, embedded = false),
            SeedMessageRow("r1", realChat, embedded = true),
            SeedMessageRow("r2", realChat, embedded = true),
            SeedMessageRow("r3", realChat, embedded = false),
        )
        val episodic = listOf(SeedEpisodicRow("e1", seededChat), SeedEpisodicRow("e2", realChat))

        val status = DebugChatSeeder.statusOf(
            conversationIds = listOf(seededChat, realChat),
            messages = messages,
            episodic = episodic,
            coreRows = 4,
        )

        assertEquals(1, status.seededChats)
        assertEquals(2, status.allChats)
        assertEquals(2, status.seededMessages)
        assertEquals(1, status.seededMessagesEmbedded)
        assertEquals(1, status.seededMessagesWithoutEmbedding)
        assertEquals(5, status.allMessages)
        assertEquals(3, status.allMessagesEmbedded)
        assertEquals(2, status.allMessagesWithoutEmbedding)
        assertEquals(2, status.episodicRows)
        assertEquals(1, status.seededEpisodicRows)
        assertEquals(4, status.coreRows)
    }

    @Test
    fun `status from the seeder reflects what was seeded`() = runTest {
        val store = FakeSeedStore()
        val seeder = DebugChatSeeder(store, nonce = { "n5" })
        seeder.seed(SeedRequest(chats = 4, turnsPerChat = 3, seed = 6L))
        val status = seeder.status()
        assertEquals(4, status.seededChats)
        assertEquals(4, status.allChats)
        assertEquals(24, status.seededMessages)
        assertEquals(24, status.seededMessagesEmbedded)
        assertEquals(0, status.seededMessagesWithoutEmbedding)
    }

    @Test
    fun `second seed is refused while seeded chats exist and adds nothing`() = runTest {
        val store = FakeSeedStore()
        val seeder = DebugChatSeeder(store, nonce = { "n6" })
        seeder.seed(SeedRequest(chats = 2, turnsPerChat = 2, seed = 4L))
        val before = store.conversations.size

        var refusal: SeedRefusedException? = null
        try {
            seeder.seed(SeedRequest(chats = 2, turnsPerChat = 2, seed = 4L))
        } catch (error: SeedRefusedException) {
            refusal = error
        }
        assertTrue(refusal?.message?.contains("run CLEAR") == true)
        assertEquals(before, store.conversations.size)
    }

    @Test
    fun `clear removes episodic rows whose chat is already gone`() = runTest {
        val store = FakeSeedStore()
        val seeder = DebugChatSeeder(store, nonce = { "n7" })
        store.episodic += SeedEpisodicRow("ep-orphan", DebugChatSeedPlan.conversationId(3L, 1, "gone"))
        store.episodic += SeedEpisodicRow("ep-real", "3f2a0c1e-9b7d-4c55-8f0e-1a2b3c4d5e6f")

        val report = seeder.clear()

        assertEquals(0, report.chatsDeleted)
        assertEquals(1, report.episodicDeleted)
        assertEquals(listOf("ep-orphan"), store.deletedEpisodic)
        assertEquals(listOf(SeedEpisodicRow("ep-real", "3f2a0c1e-9b7d-4c55-8f0e-1a2b3c4d5e6f")), store.episodic)
    }

    @Test
    fun `status counts an orphaned seeded episodic row as seeded`() = runTest {
        val store = FakeSeedStore()
        store.episodic += SeedEpisodicRow("ep-orphan", DebugChatSeedPlan.conversationId(3L, 1, "gone"))
        val status = DebugChatSeeder(store).status()
        assertEquals(1, status.episodicRows)
        assertEquals(1, status.seededEpisodicRows)
    }
}
