package com.kernel.ai.core.memory.vector

import android.content.Context
import android.util.Log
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
        val threads = List(THREADS) { t ->
            Thread {
                try {
                    repeat(CALLS_PER_THREAD) { i ->
                        val row = t * 100_000L + i
                        val vector = FloatArray(DIMS) { ((row + it) % 7).toFloat() + 1f }
                        store.upsert(table, row, vector)
                        // This thread's own row was just written, so a search must return something.
                        assertTrue("search returned nothing for row $row", store.search(table, vector, 3).isNotEmpty())
                        store.delete(table, row)
                    }
                } catch (e: Throwable) {
                    errors.add(e)
                }
            }.apply { isDaemon = true; start() }
        }
        // One limit for all threads together.
        val deadline = System.nanoTime() + JOIN_TIMEOUT_MS * 1_000_000L
        threads.forEach { thread ->
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            thread.join(maxOf(1L, remainingMs))
        }
        val stillRunning = threads.count { it.isAlive }
        if (stillRunning == 0) store.dropTable(table) // a thread still inside native code must not be interrupted by a drop
        assertEquals("threads still running after ${JOIN_TIMEOUT_MS} ms (hang)", 0, stillRunning)
        assertTrue("a call failed: ${errors.firstOrNull()}", errors.isEmpty())
    }

    @Test
    fun singleCallerSearchesAreTimed() {
        val store = SqliteVecStore(context)
        val table = "timing_${UUID.randomUUID().toString().replace('-', '_')}"
        store.createTable(table, dimensions = DIMS)
        try {
            for (row in 0L until 200L) {
                store.upsert(table, row, FloatArray(DIMS) { ((row + it) % 7).toFloat() + 1f })
            }
            val query = FloatArray(DIMS) { it + 1f }
            val started = System.nanoTime()
            repeat(SEARCHES) { assertTrue(store.search(table, query, 5).isNotEmpty()) }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            // Read back with: adb logcat -d -s SqliteVecTiming
            Log.i("SqliteVecTiming", "lock=${LOCKED} searches=$SEARCHES elapsedMs=$elapsedMs filesDir=${context.filesDir}")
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
        /** Read by the timing log line; set to false only in the throwaway proof of the lock. */
        const val LOCKED = true
        const val SEARCHES = 1_000
        const val DIMS = 8
        const val THREADS = 6
        const val CALLS_PER_THREAD = 400
        const val JOIN_TIMEOUT_MS = 30_000L
    }
}
