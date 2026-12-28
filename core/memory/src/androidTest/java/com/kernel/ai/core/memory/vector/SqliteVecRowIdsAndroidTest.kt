package com.kernel.ai.core.memory.vector

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real sqlite-vec behind the integrity check (#2940 B4): the rowid scan must list exactly the rows that have a vector.
 */
@RunWith(AndroidJUnit4::class)
class SqliteVecRowIdsAndroidTest {
    private val store = SqliteVecStore(ApplicationProvider.getApplicationContext<Context>())

    private fun uniqueTable(): String = "rowids_${UUID.randomUUID().toString().replace('-', '_')}"

    @Test
    fun `rowIds lists exactly the rows that have a vector`() {
        val table = uniqueTable()
        try {
            store.createTable(table, dimensions = 3)
            store.upsert(table, 1L, floatArrayOf(1f, 0f, 0f))
            store.upsert(table, 2L, floatArrayOf(0f, 1f, 0f))
            store.upsert(table, 3L, floatArrayOf(0f, 0f, 1f))
            store.delete(table, 2L)

            assertEquals(setOf(1L, 3L), store.rowIds(table))
        } finally {
            store.dropTable(table)
        }
    }

    @Test
    fun `rowIds of an empty table is empty`() {
        val table = uniqueTable()
        try {
            store.createTable(table, dimensions = 3)

            assertEquals(emptySet<Long>(), store.rowIds(table))
        } finally {
            store.dropTable(table)
        }
    }

    @Test
    fun `hasTable is true for a created table and false once it is dropped`() {
        val table = uniqueTable()
        store.createTable(table, dimensions = 3)
        assertTrue(store.hasTable(table))

        store.dropTable(table)

        assertFalse(store.hasTable(table))
    }

    @Test
    fun `a rowid scan over five thousand vectors matches the expected set from the Room tables`() {
        // Measures the integrity scan at the size the #2940 review asked for: the scan must find every row.
        val table = uniqueTable()
        try {
            store.createTable(table, dimensions = 3)
            val expected = (1L..5_000L).toSet()
            expected.forEach { store.upsert(table, it, floatArrayOf(it.toFloat(), 1f, 0f)) }
            val started = System.nanoTime()
            val found = store.rowIds(table)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            android.util.Log.i("SqliteVecRowIds", "rowIds over 5000 vectors took ${elapsedMs} ms")

            assertEquals(expected, found)
        } finally {
            store.dropTable(table)
        }
    }
}
