package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.NzShippedVectors
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NzTruthSeeding"

/**
 * Application-scoped singleton responsible for seeding NZ truth memories on first launch.
 *
 * Previously this ran in [viewModelScope], which meant the seeding coroutine was cancelled
 * whenever the user navigated away mid-seed, leaving the SharedPrefs flag unset and causing
 * an infinite delete-and-reseed loop on every subsequent ViewModel creation.
 *
 * This service owns its own [CoroutineScope] (SupervisorJob + Dispatchers.IO) so seeding
 * survives ViewModel recreation and completes exactly once per seed-guard version.
 */
@Singleton
class NzTruthSeedingService @Inject constructor(
    private val jandalPersona: JandalPersona,
    private val memoryRepository: MemoryRepository,
    private val embeddingEngine: EmbeddingEngine,
    private val shippedVectors: NzShippedVectors,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _isSeeding = MutableStateFlow(false)
    val isSeeding: StateFlow<Boolean> = _isSeeding.asStateFlow()

    /**
     * Launches seeding in the background if it hasn't completed yet.
     * Safe to call multiple times — only one seeding job runs at a time.
     */
    fun seedIfNeeded() {
        if (_isSeeding.value) return
        scope.launch { seedSafely() }
    }

    /**
     * One seed attempt that never throws. A failure is logged by exception class only and leaves the seeded flag
     * unset, so the next start tries again (#3331 M1). An uncaught exception here would close the app on every chat.
     */
    internal suspend fun seedSafely() {
        try {
            doSeedIfNeeded()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "NZ truth seeding failed (${e.javaClass.simpleName}); it will retry on the next start")
        }
    }

    internal suspend fun doSeedIfNeeded() {
        _isSeeding.value = true
        try {
            mutex.withLock {
                if (jandalPersona.isTruthsSeeded) {
                    // Guard against stale flag: DB may have been wiped (e.g. migration) while
                    // SharedPreferences flag remained true. Re-seed if no jandal_persona kiwi memories present.
                    val seededCount = memoryRepository.getAllKiwiMemories()
                        .count { it.source == "jandal_persona" }
                    if (seededCount > 0) return
                    Log.w(TAG, "truths_seeded flag was set but DB has 0 jandal_persona kiwi memories — re-seeding")
                    jandalPersona.resetTruthsSeeded()
                }

                // Vectors first: the shipped ones (#3331) need no engine. A fact with neither leaves the stored seed as it is,
                // no flag is set, and the next start tries again.
                val truths = jandalPersona.nzTruths
                if (truths.isEmpty()) {
                    Log.w(TAG, "No NZ truth entries loaded; not seeding")
                    return
                }
                val rows = ArrayList<Pair<KiwiMemoryEntity, FloatArray>>(truths.size)
                var shipped = 0
                for (truth in truths) {
                    val fromAsset = shippedVectors.vectorFor(truth.id, truth.vectorText)
                    val vector = fromAsset ?: embeddingEngine.embedDocument(truth.vectorText).takeIf { it.isNotEmpty() }
                    if (vector == null) {
                        Log.w(TAG, "No vector for ${truth.id} (engine not ready); seeding will retry on the next start")
                        return
                    }
                    if (fromAsset != null) shipped++
                    val now = System.currentTimeMillis()
                    rows += KiwiMemoryEntity(
                        id = truth.id,
                        content = truth.vectorText,
                        source = JandalPersona.SOURCE,
                        category = "agent_identity",
                        term = truth.term,
                        definition = truth.definition,
                        triggerContext = truth.triggerContext,
                        vibeLevel = truth.vibeLevel,
                        metadataJson = truth.metadataJson,
                        createdAt = now,
                        lastAccessedAt = now,
                    ) to vector
                }

                // Wipe any stale entries from a previous seed-guard version before re-seeding.
                val staleCount = memoryRepository.getAllKiwiMemories()
                    .count { it.source == "jandal_persona" }
                if (staleCount > 0) {
                    Log.i(TAG, "Clearing $staleCount stale jandal_persona entries from kiwi table before re-seeding")
                    memoryRepository.deleteAllKiwiMemoriesBySource("jandal_persona")
                }
                // Clean up any legacy jandal_persona entries from core_memories (pre-#500 versions).
                val legacyCoreCount = memoryRepository.countCoreMemoriesBySource("jandal_persona")
                if (legacyCoreCount > 0) {
                    Log.i(TAG, "Cleaning up $legacyCoreCount legacy jandal_persona entries from core_memories")
                    memoryRepository.deleteAllCoreMemoriesBySource("jandal_persona")
                }
                // The rows above and their vectors are removed by deleteAllKiwiMemoriesBySource. The vec table is not dropped
                // here: a drop during a start races the integrity scan, which then finds no table (#3352 check 2).

                // One insert for all rows. A vector that cannot be written leaves its row unvectorized and the index
                // repair fills it from the shipped vector. The flag below is the commit marker for the whole seed.
                memoryRepository.insertKiwiRowsWithVectors(rows)
                jandalPersona.markTruthsSeeded()
                Log.i(TAG, "Seeded ${rows.size} NZ truth memories ($shipped from shipped vectors)")
            }
        } finally {
            _isSeeding.value = false
        }
    }
}
