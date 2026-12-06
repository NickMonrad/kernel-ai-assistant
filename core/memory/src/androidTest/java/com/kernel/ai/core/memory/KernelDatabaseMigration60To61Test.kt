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
class KernelDatabaseMigration60To61Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        KernelDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDbName = "kernel-60-61-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    /**
     * 60 -> 61 (#2389) adds the in-flight reply marker columns to conversations. Existing rows keep their data and
     * start with no marker. runMigrationsAndValidate checks the schema against the exported 61.json.
     */
    @Test
    fun `migration 60 to 61 adds nullable pending reply columns and keeps existing rows`() {
        helper.createDatabase(testDbName, 60).apply {
            execSQL(
                "INSERT INTO conversations (id, title, createdAt, updatedAt, lastDistilledAt, archivedAt, pinned, sort_order) " +
                    "VALUES ('conv-1', 'Kept', 1700000000000, 1700000000001, NULL, NULL, 0, 0)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            testDbName,
            61,
            true,
            KernelDatabase.MIGRATION_60_61,
        )
        db.query(
            "SELECT title, pendingReplyUserMsgId, pendingReplyProcessToken FROM conversations WHERE id = 'conv-1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Kept", cursor.getString(0))
            assertTrue(cursor.isNull(1))
            assertTrue(cursor.isNull(2))
        }
        db.close()
    }
}
