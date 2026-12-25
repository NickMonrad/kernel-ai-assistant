package com.kernel.ai.core.memory.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.KernelDatabase
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** #3151: an untitled chat is listed only when the user's first message matches. Real in-memory Room database, made-up chats. */
@RunWith(AndroidJUnit4::class)
class ConversationSearchAndroidTest {

    private lateinit var database: KernelDatabase
    private val dao get() = database.conversationDao()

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
    fun untitledChatIsListedOnlyWhenItsFirstMessageMatches() = runBlocking {
        seed("titled", title = "Rain jacket sizes", "hello")
        seed("untitled-match", title = null, "Which jacket is warmest?", "A down one.")
        seed("untitled-later", title = null, "What is for dinner?", "Wear a jacket.")
        seed("empty", title = null)

        assertEquals(setOf("titled", "untitled-match"), active("jacket"))
        assertEquals(setOf("titled", "untitled-match"), dao.searchByTitle("jacket").first().map { it.id }.toSet())
        assertEquals(emptySet<String>(), active("zzqx"))
        // A title decides alone: the first message of a titled chat is not searched.
        assertEquals(emptySet<String>(), active("hello"))
    }

    @Test
    fun forgottenFirstMessageIsNotSearched() = runBlocking {
        seed("forgotten", title = null, "My kayak is orange", "Noted, an orange kayak.", "How do I store a paddle?", firstForgotten = true)

        assertEquals(emptySet<String>(), active("kayak"))
        // Jandal's reply can repeat the forgotten fact, so it doesn't count. The user's next message does.
        assertEquals(emptySet<String>(), active("noted"))
        assertEquals(setOf("forgotten"), active("paddle"))
    }

    @Test
    fun archivedSearchFollowsTheSameRule() = runBlocking {
        seed("archived-match", title = null, "Tent repair", archivedAt = 5L)
        seed("archived-other", title = null, "Bread recipe", archivedAt = 5L)
        seed("open-match", title = null, "Tent pegs")

        assertEquals(setOf("archived-match"), dao.searchArchived("tent").first().map { it.id }.toSet())
        assertEquals(setOf("open-match"), active("tent"))
    }

    @Test
    fun escapedWildcardsAreReadAsText() = runBlocking {
        seed("percent", title = null, "Is 50% off a good deal?")
        seed("plain", title = null, "Is 500 a good price?")

        assertEquals(setOf("percent"), active("50\\%"))
    }

    private suspend fun active(query: String): Set<String> = dao.searchActive(query).first().map { it.id }.toSet()

    private suspend fun seed(
        id: String,
        title: String?,
        vararg contents: String,
        archivedAt: Long? = null,
        firstForgotten: Boolean = false,
    ) {
        dao.insert(ConversationEntity(id = id, title = title, createdAt = 1L, updatedAt = 1L, archivedAt = archivedAt))
        contents.forEachIndexed { n, content ->
            database.messageDao().insert(
                MessageEntity(
                    id = "$id-$n",
                    conversationId = id,
                    role = if (n % 2 == 0) "user" else "assistant",
                    content = content,
                    thinkingText = null,
                    timestamp = 10L + n,
                    forgetState = if (n == 0 && firstForgotten) "forgotten" else null,
                ),
            )
        }
    }
}
