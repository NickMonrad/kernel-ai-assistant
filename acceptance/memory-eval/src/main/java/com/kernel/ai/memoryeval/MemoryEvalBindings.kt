package com.kernel.ai.memoryeval

import com.kernel.ai.core.inference.HeyJandalSwitch
import com.kernel.ai.core.memory.clock.ClockPlatformState
import com.kernel.ai.core.memory.clock.ClockScheduledEvent
import com.kernel.ai.core.memory.clock.ClockScheduler
import com.kernel.ai.core.memory.clock.SchedulingResult
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** The memory module's graph needs a scheduler and the inference engine needs the wake-word switch, which the main app provides. Nothing here sets an alarm or listens. */
@Module
@InstallIn(SingletonComponent::class)
object MemoryEvalBindings {
    @Provides
    @Singleton
    fun noClock(): ClockScheduler = object : ClockScheduler {
        override fun getPlatformState() = ClockPlatformState(
            canScheduleExactAlarms = false,
            notificationsEnabled = false,
            canUseFullScreenIntent = false,
        )

        override fun schedule(event: ClockScheduledEvent): SchedulingResult<Unit> = error("The memory evaluation app has no clock.")

        override fun cancel(event: ClockScheduledEvent) = Unit
    }

    /** The inference engine asks for the user's Hey Jandal switch. This app has no wake word, so it is always off, as the engine's default. */
    @Provides
    @Singleton
    fun heyJandalSwitch(): HeyJandalSwitch = HeyJandalSwitch { false }
}
