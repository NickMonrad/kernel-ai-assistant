package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NzTruthSeeding"

/** Longest a seeding run waits for the chat model to load before it goes on without that wait (#3331). */
internal const val CHAT_READY_WAIT_MS = 5 * 60_000L

/** Quiet time the chat model needs before seeding resumes after a load or an answer (#3331). */
internal const val CHAT_SETTLE_MS = 2_000L

/** Pause before the facts the embedding engine did not take are tried again (#3331). */
internal const val SEED_RETRY_DELAY_MS = 30_000L

/** Rounds of retries for facts the embedding engine did not take, before the run stops until the next app start (#3331). */
internal const val MAX_SEED_ROUNDS = 20

/**
 * Application-scoped singleton responsible for seeding NZ truth memories on first launch.
 *
 * Previously this ran in [viewModelScope], which meant the seeding coroutine was cancelled
 * whenever the user navigated away mid-seed, leaving the SharedPrefs flag unset and causing
 * an infinite delete-and-reseed loop on every subsequent ViewModel creation.
 *
 * This service owns its own [CoroutineScope] (SupervisorJob + Dispatchers.IO) so seeding
 * survives ViewModel recreation and completes exactly once per seed-guard version.
 *
 * Seeding starts once the chat model is loaded and idle, and pauses while a load or an answer runs (#3331). A run that
 * stops part way resumes from the facts still missing; the flag is set only when every fact is stored.
 */
@Singleton
class NzTruthSeedingService @Inject constructor(
    private val jandalPersona: JandalPersona,
    private val memoryRepository: MemoryRepository,
    private val embeddingEngine: EmbeddingEngine,
    private val inferenceEngine: InferenceEngine,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _isSeeding = MutableStateFlow(false)
    val isSeeding: StateFlow<Boolean> = _isSeeding.asStateFlow()

    /** Busy while the chat model is not loaded or is generating. */
    private val chatBusy: Flow<Boolean> =
        combine(inferenceEngine.isReady, inferenceEngine.isGenerating) { ready, generating -> !ready || generating }

    /**
     * Launches seeding in the background if it hasn't completed yet.
     * Safe to call multiple times — only one seeding job runs at a time.
     */
    fun seedIfNeeded() {
        if (_isSeeding.value) return
        scope.launch { doSeedIfNeeded() }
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

                // Start only once the chat model is loaded and idle, so seeding never competes with a load or an answer (#3331).
                var waitForLoad = pauseForChat(waitForLoad = true)
                val truths = jandalPersona.nzTruths
                val known = memoryRepository.getAllKiwiMemories().filter { it.source == "jandal_persona" }
                val currentIds = truths.map { it.id }.toSet()
                // Facts stored by an earlier, unfinished run with vectors and current ids are kept: the run continues (#3331).
                val resumable = known.isNotEmpty() && known.all { it.vectorized && it.id in currentIds }
                if (!resumable) {
                    // Wipe any stale entries from a previous seed-guard version before re-seeding.
                    if (known.isNotEmpty()) {
                        Log.i(TAG, "Clearing ${known.size} stale jandal_persona entries from kiwi table before re-seeding")
                        memoryRepository.deleteAllKiwiMemoriesBySource("jandal_persona")
                    }
                    // Clean up any legacy jandal_persona entries from core_memories (pre-#500 versions).
                    val legacyCoreCount = memoryRepository.countCoreMemoriesBySource("jandal_persona")
                    if (legacyCoreCount > 0) {
                        Log.i(TAG, "Cleaning up $legacyCoreCount legacy jandal_persona entries from core_memories")
                        memoryRepository.deleteAllCoreMemoriesBySource("jandal_persona")
                    }
                    // Always reset the kiwi vec table to purge ghost entries from any previous seeding cycles.
                    memoryRepository.resetKiwiVecTable()
                }
                val keptIds = if (resumable) known.map { it.id }.toSet() else emptySet()
                if (resumable) Log.i(TAG, "Resuming NZ truth seeding: ${keptIds.size} facts already stored")

                var missing = truths.filter { it.id !in keptIds }
                var round = 0
                while (missing.isNotEmpty()) {
                    val notStored = mutableListOf<JandalPersona.NzTruthEntry>()
                    for (truth in missing) {
                        waitForLoad = pauseForChat(waitForLoad)
                        val vector = embeddingEngine.embedDocument(truth.vectorText).takeIf { it.isNotEmpty() }
                        if (vector == null) {
                            notStored += truth // embedding engine not ready; try again later
                            continue
                        }
                        val now = System.currentTimeMillis()
                        val entity = KiwiMemoryEntity(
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
                        )
                        memoryRepository.upsertKiwiMemory(entity, vector)
                    }
                    missing = notStored
                    if (missing.isEmpty()) break
                    round++
                    if (round >= MAX_SEED_ROUNDS) break
                    Log.i(TAG, "${missing.size} NZ truth memories not stored yet; retrying")
                    delay(SEED_RETRY_DELAY_MS)
                }

                if (missing.isEmpty()) {
                    jandalPersona.markTruthsSeeded()
                    Log.i(TAG, "Seeded ${truths.size} NZ truth memories into kiwi_memories table")
                } else {
                    Log.w(TAG, "${missing.size} NZ truth memories still missing; seeding resumes on next app start")
                }
            }
        } finally {
            _isSeeding.value = false
        }
    }

    /**
     * Pauses while the chat model is loading (when [waitForLoad]) or generating. Returns whether a load may still be waited
     * for: once the wait runs out the model is treated as never loading, so a missing model cannot hold seeding back (#3331).
     */
    private suspend fun pauseForChat(waitForLoad: Boolean): Boolean {
        val busy = if (waitForLoad) chatBusy else inferenceEngine.isGenerating
        if (!busy.first()) return waitForLoad
        val quiet = withTimeoutOrNull(CHAT_READY_WAIT_MS) {
            do {
                busy.first { !it }
            } while (withTimeoutOrNull(CHAT_SETTLE_MS) { busy.first { it } } != null)
        }
        return quiet != null && waitForLoad
    }
}
