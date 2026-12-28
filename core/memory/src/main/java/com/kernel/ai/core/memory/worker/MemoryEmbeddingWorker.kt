package com.kernel.ai.core.memory.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.kernel.ai.core.memory.vector.EmbeddingIndexMigration
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

private const val TAG = "MemoryEmbeddingWorker"
const val WORK_NAME_BACKFILL = "memory_embedding_backfill"

/**
 * Brings the semantic indexes current at app start: repairs unvectorized rows, or finishes a rebuild that was
 * interrupted (#2940). WorkManager retries a failed pass a bounded number of times; later saves and searches
 * retry it too, so the work never loops.
 */
@HiltWorker
class MemoryEmbeddingWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val indexMigration: EmbeddingIndexMigration,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        indexMigration.ensureCurrent()
        when {
            indexMigration.awaitRepair() -> Result.success()
            runAttemptCount < MAX_ATTEMPTS -> Result.retry()
            else -> Result.failure()
        }
    } catch (e: Exception) {
        Log.e(TAG, "Semantic index repair failed", e)
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}
