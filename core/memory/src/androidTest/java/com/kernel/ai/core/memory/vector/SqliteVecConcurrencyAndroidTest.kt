package com.kernel.ai.core.memory.vector

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** #2963: one store, many threads; and a failed write must not leave the database's write open. */
@RunWith(AndroidJUnit4::class)
class SqliteVecConcurrencyAndroidTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun manyThreadsUsingOneStoreFinishEveryCallWithoutErrorOrHang() {
        val store = SqliteVecStore(context)
        val table = "concurrency_${UUID.randomUUID().toString().replace('-', '_')}"
        store.createTable(table, dimensions = DIMS)
        val errors = ConcurrentLinkedQueue<Throwable>()
        try {
            val threads = List(THREADS) { t ->
                Thread {
                    try {
                        repeat(CALLS_PER_THREAD) { i ->
                            val row = t * 100_000L + i
                            val vector = FloatArray(DIMS) { ((row + it) % 7).toFloat() + 1f }
                            store.upsert(table, row, vector)
                            store.search(table, vector, 3)
                            store.delete(table, row)
                        }
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }.apply { isDaemon = true; start() }
            }
            threads.forEach { it.join(JOIN_TIMEOUT_MS) }
            val stillRunning = threads.count { it.isAlive }
            assertEquals("threads still running after ${JOIN_TIMEOUT_MS} ms (hang)", 0, stillRunning)
            assertTrue("a call failed: ${errors.firstOrNull()}", errors.isEmpty())
        } finally {
            store.dropTable(table)
        }
    }

    @Test
    fun aFailedUpsertLeavesNothingOpenForAnotherConnection() {
        val store = SqliteVecStore(context)
        val table = "failed_write_${UUID.randomUUID().toString().replace('-', '_')}"
        store.createTable(table, dimensions = 4)
        try {
            try {
                store.upsert(table, 1L, floatArrayOf(1f, 0f)) // wrong dimensions: must fail
                fail("a wrong-dimension upsert should have failed")
            } catch (expected: IllegalStateException) {
                // expected
            }
            store.upsert(table, 2L, floatArrayOf(0f, 1f, 0f, 0f))

            // A second connection sees only committed rows. The good row must be among them.
            val path = File(context.filesDir, "kernel_vectors.db").absolutePath
            val other = VectorStoreJni.openDatabase(path)
            assertTrue("second connection did not open", other != 0L)
            try {
                val raw = VectorStoreJni.search(other, table, floatArrayOf(0f, 1f, 0f, 0f), 5)
                val visible = (raw.indices step 2).map { raw[it].toLong() }
                assertTrue("good row 2 is not committed; visible rows: $visible", 2L in visible)
            } finally {
                VectorStoreJni.closeDatabase(other)
            }
        } finally {
            store.dropTable(table)
        }
    }

    private companion object {
        const val DIMS = 8
        const val THREADS = 6
        const val CALLS_PER_THREAD = 400
        const val JOIN_TIMEOUT_MS = 30_000L
    }
}
