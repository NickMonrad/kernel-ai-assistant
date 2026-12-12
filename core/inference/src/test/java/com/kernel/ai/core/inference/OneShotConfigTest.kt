package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ToolProvider
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * #2550: a one-shot (`generateOnce`) call must not carry the chat's tool provider, because a
 * conversation with tools runs E-2B under tool-constrained decoding.
 */
class OneShotConfigTest {

    private val tools: ToolProvider = mockk(relaxed = true)
    private val chat = ModelConfig(
        modelPath = "model.litertlm",
        systemPrompt = "chat system prompt",
        thinkingEnabled = true,
        toolProvider = tools,
    )

    @Test
    fun `one-shot with its own system prompt drops the chat tool provider`() {
        val config = oneShotConfigFor(chat, systemPrompt = "json prompt", thinkingEnabled = false)
        assertNull(config.toolProvider)
    }

    @Test
    fun `one-shot without a system prompt keeps the chat tool provider`() {
        assertEquals(tools, oneShotConfigFor(chat, systemPrompt = null, thinkingEnabled = false).toolProvider)
        assertEquals(tools, oneShotConfigFor(chat, systemPrompt = " ", thinkingEnabled = false).toolProvider)
    }

    @Test
    fun `one-shot config uses the given system prompt and thinking flag`() {
        val config = oneShotConfigFor(chat, systemPrompt = "json prompt", thinkingEnabled = false)
        assertEquals("json prompt", config.systemPrompt)
        assertEquals(false, config.thinkingEnabled)
    }

    @Test
    fun `one-shot config keeps the chat system prompt when none is given`() {
        val config = oneShotConfigFor(chat, systemPrompt = null, thinkingEnabled = false)
        assertEquals("chat system prompt", config.systemPrompt)
    }

    @Test
    fun `blank system prompt counts as none`() {
        val config = oneShotConfigFor(chat, systemPrompt = "   ", thinkingEnabled = false)
        assertEquals("chat system prompt", config.systemPrompt)
    }

    @Test
    fun `one-shot config keeps the other chat settings`() {
        val config = oneShotConfigFor(chat, systemPrompt = null, thinkingEnabled = false)
        assertEquals(chat.modelPath, config.modelPath)
        assertEquals(chat.maxTokens, config.maxTokens)
        assertEquals(chat.backendType, config.backendType)
        assertEquals(chat.topK, config.topK)
    }
}
