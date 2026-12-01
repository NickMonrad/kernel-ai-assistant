package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownSystemTagStripTest {
    @Test
    fun `inline html emphasis keeps its visible words`() {
        val result = stripSystemTags("Edmund Hillary <i>and</i> Tenzing Norgay summited Everest.")

        assertTrue(result.contains("Edmund Hillary"))
        assertTrue(result.contains("and"))
        assertTrue(result.contains("Tenzing Norgay summited Everest."))
    }

    @Test
    fun `routing think block is removed with its content`() {
        assertEquals("Kia ora.", stripSystemTags("<think>internal reasoning</think>Kia ora."))
    }

    @Test
    fun `routing snake case tool block is removed with its content`() {
        assertEquals(
            "Done.",
            stripSystemTags("<tool_call>call:set_timer{duration:5}</tool_call>Done."),
        )
    }
}
