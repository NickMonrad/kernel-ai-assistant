package com.kernel.ai.memoryeval

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import android.widget.TextView
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.thermal.ThermalStatusSource
import com.kernel.ai.core.memory.dao.ConversationDao
import com.kernel.ai.core.memory.dao.EpisodicMemoryDao
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent

/** Hilt only: none of Jandal's startup jobs, and a data folder of its own because the package is its own. */
@HiltAndroidApp
class MemoryEvalApplication : Application()

/** Keeps the screen on and the process in the foreground while a run is going. */
class MemoryEvalActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContentView(TextView(this).apply {
            setPadding(48, 192, 48, 48)
            textSize = 20f
            text = "Memory evaluation is running. Keep this screen open."
        })
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MemoryEvalEntryPoint {
    fun inferenceEngine(): InferenceEngine
    fun embeddingEngine(): EmbeddingEngine
    fun conversationDao(): ConversationDao
    fun messageDao(): MessageDao
    fun episodicMemoryDao(): EpisodicMemoryDao
    fun conversationRepository(): ConversationRepository
    fun memoryRepository(): MemoryRepository
    fun mealPlanSessionRepository(): MealPlanSessionRepository
    fun modelSettingsRepository(): ModelSettingsRepository
    fun hardwareProfileDetector(): HardwareProfileDetector
    fun thermalStatusSource(): ThermalStatusSource
}
