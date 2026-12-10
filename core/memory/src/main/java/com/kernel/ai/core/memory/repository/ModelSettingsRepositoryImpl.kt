package com.kernel.ai.core.memory.repository

import android.util.Log
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.recommendedMaxTokensFor
import com.kernel.ai.core.memory.dao.ModelSettingsDao
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

private const val TAG = "ModelSettingsRepositoryImpl"

/** The LOW_POWER window before #2426. */
private const val LEGACY_LOW_POWER_CONTEXT_TOKENS = 1_000

@Singleton
class ModelSettingsRepositoryImpl @Inject constructor(
    private val dao: ModelSettingsDao,
    private val hardwareProfileDetector: HardwareProfileDetector,
) : ModelSettingsRepository {

    override suspend fun getSettings(modelId: String): ModelSettingsEntity {
        val saved = dao.getSettings(modelId) ?: return defaultSettings(modelId)
        // #2426: 1000 was the old LOW_POWER cap. No real users yet, so reset it to the tier default, no migration.
        if (saved.contextWindowSize == LEGACY_LOW_POWER_CONTEXT_TOKENS &&
            hardwareProfileDetector.profile.tier == HardwareTier.LOW_POWER
        ) {
            val reset = saved.copy(contextWindowSize = defaultSettings(modelId).contextWindowSize)
            // A failed write still returns the reset value; the next read repeats the reset.
            try {
                dao.upsertSettings(reset)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "LOW_POWER window reset not persisted", e)
            }
            return reset
        }
        return saved
    }

    override suspend fun saveSettings(entity: ModelSettingsEntity) {
        dao.upsertSettings(entity)
    }

    override suspend fun resetToDefaults(modelId: String): ModelSettingsEntity {
        val defaults = defaultSettings(modelId)
        dao.upsertSettings(defaults)
        return defaults
    }

    override fun getMaxUserProfileChars(contextWindowSize: Int): Int =
        (contextWindowSize * 0.1).toInt().coerceIn(500, 3000)

    override fun defaultSettings(modelId: String): ModelSettingsEntity {
        val profile = hardwareProfileDetector.profile
        val model = KernelModel.entries.firstOrNull { it.modelId == modelId }
        return ModelSettingsEntity(
            modelId = modelId,
            contextWindowSize = recommendedMaxTokensFor(profile.tier, model),
            temperature = 1.0f,
            topP = 0.95f,
            topK = 64,
            showThinkingProcess = profile.tier == HardwareTier.FLAGSHIP,
            speculativeDecodingEnabled = true,
            updatedAt = System.currentTimeMillis(),
        )
    }
}
