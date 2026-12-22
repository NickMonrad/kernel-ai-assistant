package com.kernel.ai.core.memory.vector

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SqliteVecStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : VectorStore {

    /**
     * One native connection serves every call, and the bundled SQLite is built for multi-thread use (SQLITE_THREADSAFE=2),
     * which forbids two threads sharing a connection. Every native call, including the lazy open, runs under this lock.
     * Nothing suspending, embedding or touching Room runs inside it (#2963).
     */
    private val nativeLock = Any()
    private val handle: Long by lazy { openDb() }

    private fun openDb(): Long {
        val version = try {
            VectorStoreJni.getVersion()
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load kernelvec JNI lib", e)
            return 0L
        }
        Log.i(TAG, "sqlite-vec $version loaded")

        val dbFile = File(context.filesDir, "kernel_vectors.db")
        val h = VectorStoreJni.openDatabase(dbFile.absolutePath)
        if (h == 0L) Log.e(TAG, "Failed to open vector database")
        return h
    }

    override fun createTable(tableName: String, dimensions: Int) {
        execOrThrow(
            "CREATE VIRTUAL TABLE IF NOT EXISTS $tableName USING vec0(embedding float[$dimensions] distance_metric=cosine)"
        )
    }

    override fun upsert(tableName: String, rowId: Long, embedding: FloatArray) {
        val failure = synchronized(nativeLock) { VectorStoreJni.upsert(handle, tableName, rowId, embedding) }
        failure?.let { error("VectorStore upsert failed: $it") }
    }

    override fun delete(tableName: String, rowId: Long) {
        val failure = synchronized(nativeLock) { VectorStoreJni.deleteRow(handle, tableName, rowId) }
        failure?.let { error("VectorStore delete failed: $it") }
    }

    override fun search(tableName: String, query: FloatArray, k: Int): List<VectorSearchResult> {
        val raw = synchronized(nativeLock) { VectorStoreJni.search(handle, tableName, query, k) }
        return buildList {
            var i = 0
            while (i < raw.size) {
                add(VectorSearchResult(rowId = raw[i].toLong(), distance = raw[i + 1].toFloat()))
                i += 2
            }
        }
    }

    override fun searchInRowIds(
        tableName: String,
        query: FloatArray,
        k: Int,
        rowIds: List<Long>,
    ): List<VectorSearchResult> {
        if (rowIds.isEmpty() || k <= 0) return emptyList()
        val raw = synchronized(nativeLock) {
            VectorStoreJni.searchInRowIds(handle, tableName, query, k, rowIds.toLongArray())
        }
        return buildList {
            var i = 0
            while (i < raw.size) {
                add(VectorSearchResult(rowId = raw[i].toLong(), distance = raw[i + 1].toFloat()))
                i += 2
            }
        }
    }

    override fun dropTable(tableName: String) {
        execOrThrow("DROP TABLE IF EXISTS $tableName")
    }

    override fun hasTable(tableName: String): Boolean {
        val answer = synchronized(nativeLock) { VectorStoreJni.tableExists(handle, tableName) }
        check(answer >= 0) { "VectorStore table check failed for $tableName" }
        return answer == 1
    }

    override fun rowIds(tableName: String): Set<Long> {
        val ids = synchronized(nativeLock) { VectorStoreJni.rowIds(handle, tableName) }
        checkNotNull(ids) { "VectorStore rowid scan failed for $tableName" }
        return ids.toHashSet()
    }

    private fun execOrThrow(sql: String) {
        val failure = synchronized(nativeLock) { VectorStoreJni.exec(handle, sql) }
        failure?.let { error("VectorStore exec failed: $it\nSQL: $sql") }
    }

    companion object {
        private const val TAG = "SqliteVecStore"
    }
}

