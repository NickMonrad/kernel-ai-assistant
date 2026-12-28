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
class KernelDatabaseMigration62To63Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-62-63-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    /**
     * 62 -> 63 (#2939) adds the nullable forget_state column to messages. Existing rows keep their data and start with
     * null: visible, indexed and replayed as before. runMigrationsAndValidate checks the schema against the exported 63.json.
     */
    @Test
    fun `migration 62 to 63 adds nullable forget_state and keeps existing messages`() {
        helper.createDatabase(testDbName, 62).apply {
            execSQL(
                "INSERT INTO conversations (id, title, createdAt, updatedAt, lastDistilledAt, archivedAt, pinned, sort_order) " +
                    "VALUES ('conv-1', 'Kept', 1700000000000, 1700000000001, NULL, NULL, 0, 0)",
            )
            execSQL(
                "INSERT INTO messages (id, conversationId, role, content, thinkingText, timestamp, toolCallJson, engine_content) " +
                    "VALUES ('msg-1', 'conv-1', 'user', 'my dog is called Biscuit', NULL, 1700000000000, NULL, NULL)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            testDbName,
            63,
            true,
            KernelDatabase.MIGRATION_62_63,
        )
        db.query("SELECT content, forget_state FROM messages WHERE id = 'msg-1'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("my dog is called Biscuit", cursor.getString(0))
            assertTrue(cursor.isNull(1))
        }
        db.close()
    }
}
