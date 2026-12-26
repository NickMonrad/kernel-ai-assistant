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
class KernelDatabaseMigration64To65Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-64-65-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    /**
     * 64 -> 65 (#2988) adds index_excluded to messages. Existing rows keep their data and start at 0, so nothing that is
     * searchable today is lost. runMigrationsAndValidate checks the schema against the exported 65.json.
     */
    @Test
    fun `migration 64 to 65 adds index_excluded and leaves existing messages searchable`() {
        helper.createDatabase(testDbName, 64).apply {
            execSQL(
                "INSERT INTO conversations (id, title, createdAt, updatedAt, lastDistilledAt, archivedAt, pinned, sort_order) " +
                    "VALUES ('conv-1', 'Kept', 1700000000000, 1700000000001, NULL, NULL, 0, 0)",
            )
            execSQL(
                "INSERT INTO messages (id, conversationId, role, content, thinkingText, timestamp, toolCallJson, engine_content, forget_state, exchange_tokens) " +
                    "VALUES ('msg-1', 'conv-1', 'user', 'my dog is called Biscuit', NULL, 1700000000000, NULL, NULL, 'forgotten', 57)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            testDbName,
            65,
            true,
            KernelDatabase.MIGRATION_64_65,
        )
        db.query("SELECT content, forget_state, exchange_tokens, index_excluded FROM messages WHERE id = 'msg-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("my dog is called Biscuit", cursor.getString(0))
            assertEquals("forgotten", cursor.getString(1))
            assertEquals(57, cursor.getInt(2))
            assertEquals(0, cursor.getInt(3))
        }
        db.close()
    }
}
