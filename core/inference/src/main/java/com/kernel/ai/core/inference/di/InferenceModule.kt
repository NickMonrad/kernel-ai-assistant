package com.kernel.ai.core.inference.di

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.LiteRtEmbeddingEngine
import com.kernel.ai.core.inference.LiteRtInferenceEngine
import com.kernel.ai.core.inference.thermal.PowerManagerThermalStatusSource
import com.kernel.ai.core.inference.thermal.ThermalGovernor
import com.kernel.ai.core.inference.thermal.ThermalStatusSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class InferenceModule {

    @Binds
    @Singleton
    abstract fun bindInferenceEngine(impl: LiteRtInferenceEngine): InferenceEngine

    @Binds
    @Singleton
    abstract fun bindEmbeddingEngine(impl: LiteRtEmbeddingEngine): EmbeddingEngine

    @Binds
    @Singleton
    abstract fun bindThermalStatusSource(impl: PowerManagerThermalStatusSource): ThermalStatusSource

    companion object {
        @Provides
        @Singleton
        fun provideThermalGovernor(source: ThermalStatusSource): ThermalGovernor = ThermalGovernor(source)
    }
}
