package com.kernel.ai.core.memory.vector

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2875: real bundled SQLite and sqlite-vec. `searchInRowIds` must return only the candidate rows, and its
 * top-k must match a brute-force scan of those rows. Compiled in CI; run it on a device with
 * `adb install -r` + `am instrument -w` (see .docs/agents/validation.md), not by Gradle.
 */
@RunWith(AndroidJUnit4::class)
class SqliteVecFilteredSearchAndroidTest {

    private val dims = 8

    @Test
    fun `filtered search returns only candidate rows and matches a brute-force scan`() {
        val store = SqliteVecStore(ApplicationProvider.getApplicationContext<Context>())
        val table = "filtered_${UUID.randomUUID().toString().replace('-', '_')}"
        try {
            store.createTable(table, dimensions = dims)
            // 60 rows in 3 chats of 20. Row ids 1..20 are the chat under test.
            val vectors = HashMap<Long, FloatArray>()
            for (rowId in 1L..60L) {
                val v = unit(rowId)
                vectors[rowId] = v
                store.upsert(table, rowId, v)
            }
            val candidates = (1L..20L).toList()
            val query = unit(1_000L)

            // Rows of the other chats are nearer the query than any candidate. The filter must still keep them out.
            val hits = store.searchInRowIds(table, query, k = 3, rowIds = candidates)

            assertEquals(3, hits.size)
            assertTrue("hit outside the candidate set: $hits", hits.all { it.rowId in candidates.toSet() })
            val expected = candidates
                .map { it to cosine(query, vectors.getValue(it)) }
                .sortedBy { it.second }
                .take(3)
            assertEquals(expected.map { it.first }, hits.map { it.rowId })
            expected.zip(hits).forEach { (want, got) -> assertEquals(want.second, got.distance, 1e-4f) }
        } finally {
            store.dropTable(table)
        }
    }

    @Test
    fun `filtered search with no candidates returns nothing and does not query`() {
        val store = SqliteVecStore(ApplicationProvider.getApplicationContext<Context>())
        val table = "filtered_empty_${UUID.randomUUID().toString().replace('-', '_')}"
        try {
            store.createTable(table, dimensions = dims)
            store.upsert(table, 1L, unit(1L))
            assertTrue(store.searchInRowIds(table, unit(2L), k = 3, rowIds = emptyList()).isEmpty())
        } finally {
            store.dropTable(table)
        }
    }

    /** A deterministic unit vector for [seed], spread over [dims] dimensions. */
    private fun unit(seed: Long): FloatArray {
        val raw = FloatArray(dims) { i -> (((seed * 31 + i * 17) % 97) - 48).toFloat() + 0.5f * i }
        val norm = kotlin.math.sqrt(raw.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(dims) { raw[it] / norm }
    }

    /** Cosine distance between unit vectors, as the table's cosine metric defines it. */
    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return abs(1f - dot)
    }
}
