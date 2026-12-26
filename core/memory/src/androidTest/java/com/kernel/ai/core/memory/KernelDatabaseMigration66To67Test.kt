package com.kernel.ai.core.memory

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kernel.ai.core.memory.entity.ChatSummaryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** #2881: 66 -> 67 adds the summary table and touches no row, also from 62, the version of the build on Google Play. Made-up data. */
@RunWith(AndroidJUnit4::class)
class KernelDatabaseMigration66To67Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-66-67-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    @Test
    fun `migration 66 to 67 only adds an empty table`() {
        helper.createDatabase(testDbName, 66).apply {
            seedChat(", index_excluded, forget_state", ", 1, 'forgotten'")
            execSQL(
                "INSERT INTO memory_sources (core_memory_id, message_id, conversation_id, said_at) VALUES ('core', 'msg', 'chat', 5)",
            )
        }.let { db ->
            val before = db.tables()
            db.close()
            val after = helper.runMigrationsAndValidate(testDbName, 67, true, KernelDatabase.MIGRATION_66_67)
            assertEquals(before + ("chat_summaries" to emptyList()), after.tables())
            after.close()
        }
    }

    @Test
    fun `the live build's 62 updates to the current version, keeps its data and stores a summary`() = runBlocking {
        helper.createDatabase(testDbName, 62).apply {
            seedChat("", "")
            close()
        }
        helper.runMigrationsAndValidate(testDbName, 67, true, *KernelDatabase.ALL_MIGRATIONS).close()

        val room = Room.databaseBuilder(context, KernelDatabase::class.java, testDbName).addMigrations(*KernelDatabase.ALL_MIGRATIONS).build()
        try {
            assertEquals("the spare key is under the pot", room.messageDao().getByConversation("chat").single().content)
            assertEquals("likes green tea", room.coreMemoryDao().getAll().single { it.id == "core" }.content)
            assertEquals("The key is under the pot.", room.episodicMemoryDao().getByConversation("chat").single().content)
            assertNull(room.chatSummaryDao().latest("chat"))

            room.chatSummaryDao().insert(
                ChatSummaryEntity(
                    conversationId = "chat", firstMessageId = "msg", lastMessageId = "msg", generation = 1, schemaVersion = 1,
                    text = "About a key.", createdAt = 9,
                ),
            )
            assertEquals(setOf("msg"), room.chatSummaryDao().coveredMessageIds(room.chatSummaryDao().latest("chat")!!))
            room.conversationDao().delete(room.conversationDao().getById("chat")!!)
            assertEquals(emptyList<Long>(), room.chatSummaryDao().getAllRowIds())
        } finally {
            room.close()
        }
    }

    private fun SupportSQLiteDatabase.seedChat(messageColumns: String, messageValues: String) {
        execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt, pinned, sort_order) VALUES ('chat', 'Kept', 1, 2, 1, 3)")
        execSQL(
            "INSERT INTO messages (id, conversationId, role, content, timestamp, engine_content$messageColumns) " +
                "VALUES ('msg', 'chat', 'user', 'the spare key is under the pot', 5, 'engine'$messageValues)",
        )
        execSQL("INSERT INTO message_embeddings (messageId, conversationId) VALUES ('msg', 'chat')")
        execSQL(
            "INSERT INTO core_memories (id, content, createdAt, lastAccessedAt, accessCount, source, vectorized, category, term, " +
                "definition, triggerContext, vibeLevel, metadataJson) VALUES ('core', 'likes green tea', 6, 7, 2, 'user', 1, 'user', '', '', '', 1, '{}')",
        )
        execSQL(
            "INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized) " +
                "VALUES ('ep', 'chat', 'The key is under the pot.', 8, 1, 9, 1)",
        )
    }

    /** Every table with every row, by the names in the database itself. */
    private fun SupportSQLiteDatabase.tables(): Map<String, List<String>> =
        rows("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')")
            .associateWith { rows("SELECT * FROM `$it` ORDER BY rowid") }

    private fun SupportSQLiteDatabase.rows(sql: String): List<String> = query(sql).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).joinToString("|") { if (cursor.isNull(it)) "null" else cursor.getString(it) })
            }
        }
    }
}
