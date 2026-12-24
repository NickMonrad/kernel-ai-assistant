package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.KernelAIToolSet
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk

/**
 * A relaxed toolset mock whose framed gate runs each generation's block (#2668). A relaxed mock would return without
 * running it, so no generation would run in tests that drive a real turn.
 */
internal fun mockFramedGateToolSet(): KernelAIToolSet =
    mockk<KernelAIToolSet>(relaxed = true).also {
        coEvery { it.withFramedTurnGate<Any?>(any(), any()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
        // A relaxed mock would name a random permission as missing.
        every { it.lastToolCapabilityRequired() } returns null
    }
