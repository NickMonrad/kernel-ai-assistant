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
class KernelDatabaseMigration63To64Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-63-64-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    /**
     * 63 -> 64 (#2880) adds the nullable exchange_tokens column to messages. Existing rows keep their data and start with
     * null, so their replay is costed from the text. runMigrationsAndValidate checks the schema against the exported 64.json.
     */
    @Test
    fun `migration 63 to 64 adds nullable exchange_tokens and keeps existing messages`() {
        helper.createDatabase(testDbName, 63).apply {
            execSQL(
                "INSERT INTO conversations (id, title, createdAt, updatedAt, lastDistilledAt, archivedAt, pinned, sort_order) " +
                    "VALUES ('conv-1', 'Kept', 1700000000000, 1700000000001, NULL, NULL, 0, 0)",
            )
            execSQL(
                "INSERT INTO messages (id, conversationId, role, content, thinkingText, timestamp, toolCallJson, engine_content, forget_state) " +
                    "VALUES ('msg-1', 'conv-1', 'user', 'my dog is called Biscuit', NULL, 1700000000000, NULL, NULL, 'forgotten')",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            testDbName,
            64,
            true,
            KernelDatabase.MIGRATION_63_64,
        )
        db.query("SELECT content, forget_state, exchange_tokens FROM messages WHERE id = 'msg-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("my dog is called Biscuit", cursor.getString(0))
            assertEquals("forgotten", cursor.getString(1))
            assertTrue(cursor.isNull(2))
        }
        db.close()
    }
}
