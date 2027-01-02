package com.kernel.ai.core.memory.turn

import com.kernel.ai.core.memory.entity.MessageEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When a marker left behind means that the user got no answer (#2389, #3384). */
class InterruptedTurnTest {
    private fun message(id: String, role: String) =
        MessageEntity(id = id, conversationId = "c", role = role, content = "text", thinkingText = null, timestamp = 1L)

    @Test
    fun `a question with nothing after it was cut off`() {
        assertTrue(isCutOff("question", "process", message("question", "user")))
        assertFalse(isCutOff("question", "process", message("answer", "assistant")))
    }

    @Test
    fun `a request whose alarm was set and whose recipe never came was cut off`() {
        val marker = markerAfterParts("process", "alarm-card")
        assertTrue(isCutOff("question", marker, message("alarm-card", "assistant")))
        assertFalse(isCutOff("question", marker, message("recipe", "assistant")))
        assertEquals("process", markerProcess(marker))
        assertEquals("process", markerProcess("process"))
    }
}
