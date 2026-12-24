package com.kernel.ai.core.memory

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** #1828: 65 -> 66 adds what a memory cannot learn later, and the whole chain still opens. Made-up data only. */
@RunWith(AndroidJUnit4::class)
class KernelDatabaseMigration65To66Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-65-66-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    @Test
    fun `migration 65 to 66 keeps every memory and claims nothing it does not know`() {
        helper.createDatabase(testDbName, 65).apply {
            conversation("done", lastDistilledAt = 2_000)
            conversation("never", lastDistilledAt = null)
            message("before", "done", timestamp = 1_000)
            message("at", "done", timestamp = 2_000)
            message("after", "done", timestamp = 2_001)
            message("other", "never", timestamp = 1_000)
            core("core-1", source = "agent")
            core("core-2", source = "user")
            episodic("ep-1", "done")
            close()
        }

        val db = helper.runMigrationsAndValidate(testDbName, 66, true, KernelDatabase.MIGRATION_65_66)

        assertEquals(
            listOf("core-1|fact core-1|900|910|3|agent|1", "core-2|fact core-2|900|910|3|user|1"),
            db.rows("SELECT id, content, createdAt, lastAccessedAt, accessCount, source, vectorized FROM core_memories ORDER BY id"),
        )
        assertEquals(
            listOf("ep-1|done|summary ep-1|900|3|910|1"),
            db.rows("SELECT id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized FROM episodic_memories"),
        )
        for (table in listOf("core_memories", "episodic_memories")) {
            assertEquals(
                listOf("active|null|null|null|unknown|null"),
                db.rows("SELECT DISTINCT status, superseded_by, said_at, valid_to, origin, last_confirmed_at FROM $table"),
            )
        }
        assertEquals(emptyList<String>(), db.rows("SELECT * FROM memory_sources"))
        assertEquals(
            listOf("after|null", "at|2000", "before|2000", "other|null"),
            db.rows("SELECT id, distilled_at FROM messages ORDER BY id"),
        )
        db.close()
    }

    @Test
    fun `migration 65 to 66 is fast with thousands of rows and loses none`() {
        helper.createDatabase(testDbName, 65).apply {
            beginTransaction()
            for (c in 0 until 200) conversation("c$c", lastDistilledAt = if (c % 2 == 0) 50L else null)
            for (m in 0 until 20_000) message("m$m", "c${m % 200}", timestamp = (m / 200).toLong())
            for (i in 0 until 3_000) core("core-$i", source = "agent")
            for (i in 0 until 3_000) episodic("ep-$i", "c${i % 200}")
            setTransactionSuccessful()
            endTransaction()
            close()
        }

        val start = SystemClock.elapsedRealtime()
        val db = helper.runMigrationsAndValidate(testDbName, 66, true, KernelDatabase.MIGRATION_65_66)
        val tookMs = SystemClock.elapsedRealtime() - start

        assertEquals(
            listOf("20000|3000|3000"),
            db.rows(
                "SELECT (SELECT COUNT(*) FROM messages), (SELECT COUNT(*) FROM core_memories), " +
                    "(SELECT COUNT(*) FROM episodic_memories)",
            ),
        )
        // 100 distilled chats, each with messages at 0..50 up to its stamp.
        assertEquals(listOf("5100"), db.rows("SELECT COUNT(*) FROM messages WHERE distilled_at = 50"))
        db.close()
        assertTrue("took $tookMs ms", tookMs < 3_000)
    }

    /** From 4, the first version after the one automatic migration, through the list the app itself installs. */
    @Test
    fun `the whole chain from 4 keeps chats and memories and opens with Room`() = runBlocking {
        helper.createDatabase(testDbName, 4).apply {
            execSQL("INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES ('chat', 'Kept', 1, 2)")
            execSQL(
                "INSERT INTO messages (id, conversationId, role, content, thinkingText, timestamp) " +
                    "VALUES ('msg', 'chat', 'user', 'the spare key is under the pot', NULL, 5)",
            )
            execSQL(
                "INSERT INTO core_memories (id, content, createdAt, lastAccessedAt, accessCount, source) " +
                    "VALUES ('core', 'likes green tea', 6, 7, 2, 'user')",
            )
            execSQL(
                "INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount) " +
                    "VALUES ('ep', 'chat', 'The spare key is under the pot.', 8, 1)",
            )
            close()
        }
        val latest = KernelDatabase.ALL_MIGRATIONS.maxOf { it.endVersion }
        helper.runMigrationsAndValidate(testDbName, latest, true, *KernelDatabase.ALL_MIGRATIONS).close()

        // Room refuses to open a file whose version is behind the @Database version, so this also catches a missing step.
        val room = Room.databaseBuilder(context, KernelDatabase::class.java, testDbName)
            .addMigrations(*KernelDatabase.ALL_MIGRATIONS)
            .build()
        try {
            assertEquals("the spare key is under the pot", room.messageDao().getByConversation("chat").single().content)
            val core = room.coreMemoryDao().getAll().single { it.id == "core" }
            assertEquals("likes green tea", core.content)
            assertEquals(6L, core.createdAt)
            assertEquals("active", core.status)
            assertEquals("unknown", core.origin)
            assertNull(core.saidAt)
            assertEquals("The spare key is under the pot.", room.episodicMemoryDao().getByConversation("chat").single().content)
        } finally {
            room.close()
        }
    }

    private fun SupportSQLiteDatabase.conversation(id: String, lastDistilledAt: Long?) = execSQL(
        "INSERT INTO conversations (id, title, createdAt, updatedAt, lastDistilledAt, archivedAt, pinned, sort_order) " +
            "VALUES (?, 'Kept', 1, 1, ?, NULL, 0, 0)",
        arrayOf<Any?>(id, lastDistilledAt),
    )

    private fun SupportSQLiteDatabase.message(id: String, conversationId: String, timestamp: Long) = execSQL(
        "INSERT INTO messages (id, conversationId, role, content, thinkingText, timestamp, index_excluded) " +
            "VALUES (?, ?, 'user', 'text', NULL, ?, 0)",
        arrayOf<Any?>(id, conversationId, timestamp),
    )

    private fun SupportSQLiteDatabase.core(id: String, source: String) = execSQL(
        "INSERT INTO core_memories (id, content, createdAt, lastAccessedAt, accessCount, source, vectorized, category, term, " +
            "definition, triggerContext, vibeLevel, metadataJson) VALUES (?, ?, 900, 910, 3, ?, 1, 'user', '', '', '', 1, '{}')",
        arrayOf<Any?>(id, "fact $id", source),
    )

    private fun SupportSQLiteDatabase.episodic(id: String, conversationId: String) = execSQL(
        "INSERT INTO episodic_memories (id, conversationId, content, createdAt, accessCount, lastAccessedAt, vectorized) " +
            "VALUES (?, ?, ?, 900, 3, 910, 1)",
        arrayOf<Any?>(id, conversationId, "summary $id"),
    )

    /** Every row as its columns joined by "|", with "null" for a null. */
    private fun SupportSQLiteDatabase.rows(sql: String): List<String> = query(sql).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add((0 until cursor.columnCount).joinToString("|") { if (cursor.isNull(it)) "null" else cursor.getString(it) })
            }
        }
    }
}
