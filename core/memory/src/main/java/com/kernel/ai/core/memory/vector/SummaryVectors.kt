package com.kernel.ai.core.memory.vector

import android.util.Log
import com.kernel.ai.core.memory.dao.ChatSummaryDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Removes the vector of every chat summary whose row is gone (#2881). Call it after the commit of anything that deletes
 * summaries, a chat delete too. The vectors are read before the rows, so the vector of a summary saved meanwhile stays. A
 * failure is logged: such a vector has no text and is never searched, and the next call or integrity check removes it.
 */
internal suspend fun VectorStore.dropStraySummaryVectors(summaries: ChatSummaryDao): Unit = withContext(Dispatchers.IO) {
    val table = EmbeddingIndexMigration.CHAT_SUMMARY_TABLE
    runCatching {
        if (!hasTable(table)) return@withContext
        val present = rowIds(table)
        if (present.isEmpty()) return@withContext
        (present - summaries.getAllRowIds().toSet()).forEach { delete(table, it) }
    }.onFailure { Log.w("ChatSummary", "Could not remove the vectors of deleted chat summaries: ${it.message}") }
    Unit
}
