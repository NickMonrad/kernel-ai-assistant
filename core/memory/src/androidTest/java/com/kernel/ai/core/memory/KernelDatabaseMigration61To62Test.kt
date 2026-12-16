package com.kernel.ai.core.memory

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KernelDatabaseMigration61To62Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-61-62-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    /**
     * 61 -> 62 (#2668) adds the nullable engine_content column to messages. Existing rows keep their data and start with
     * null, so a message saved before this migration replays its full text. runMigrationsAndValidate checks the schema
     * against the exported 62.json.
     */
    @Test
    fun `migration 61 to 62 adds nullable engine_content and keeps existing messages`() {
        helper.createDatabase(testDbName, 61).apply {
            execSQL(
                "INSERT INTO conversations (id, title, createdAt, updatedAt, lastDistilledAt, archivedAt, pinned, sort_order) " +
                    "VALUES ('conv-1', 'Kept', 1700000000000, 1700000000001, NULL, NULL, 0, 0)",
            )
            execSQL(
                "INSERT INTO messages (id, conversationId, role, content, thinkingText, timestamp, toolCallJson) " +
                    "VALUES ('msg-1', 'conv-1', 'user', 'remember to stop the timer', NULL, 1700000000000, NULL)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            testDbName,
            62,
            true,
            KernelDatabase.MIGRATION_61_62,
        )
        db.query("SELECT content, engine_content FROM messages WHERE id = 'msg-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("remember to stop the timer", cursor.getString(0))
            assertTrue(cursor.isNull(1))
        }
        db.close()
    }
}
