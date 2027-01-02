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
        // No tool ran: the real toolset returns null here (#3120). A relaxed mock would invent an access need.
        every { it.terminalToolCapabilityRequiredInCurrentAttempt() } returns null
        every { it.terminalToolUserFailureInCurrentAttempt() } returns null
        every { it.gateRefusalsInTurn() } returns emptySet()
        // #3347: the real toolset corrects no timer length here. A relaxed mock would invent one.
        every { it.timerArgsFromMessage(any(), any()) } returns null
        // #3326: the same for an alarm change.
        every { it.alarmChangeFromMessage(any(), any()) } returns null
        // #3404: no call written as text runs here.
        every { it.lookupArgumentsFromText(any(), any()) } returns null
    }
