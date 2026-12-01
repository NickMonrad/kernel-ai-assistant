package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MarkdownSystemTagStripTest {
    @Test
    fun `inline html emphasis keeps its visible words without tags`() {
        assertEquals(
            "Edmund Hillary and Tenzing Norgay summited Everest.",
            stripSystemTags("Edmund Hillary <i>and</i> Tenzing Norgay summited Everest."),
        )
    }

    @Test
    fun `html bold keeps its visible words without tags`() {
        assertEquals("Note: the summit was in 1953.", stripSystemTags("<b>Note</b>: the summit was in 1953."))
    }

    @Test
    fun `routing think block is removed with its content`() {
        assertEquals("Kia ora.", stripSystemTags("<think>internal reasoning</think>Kia ora."))
    }

    @Test
    fun `routing thinking block is removed with its content`() {
        assertEquals("Kia ora.", stripSystemTags("<thinking>plan the answer</thinking>Kia ora."))
    }

    @Test
    fun `uppercase routing think block is removed with its content`() {
        assertEquals("Kia ora.", stripSystemTags("<THINK>internal reasoning</THINK>Kia ora."))
    }

    @Test
    fun `routing snake case tool block is removed with its content`() {
        assertEquals(
            "Done.",
            stripSystemTags("<tool_call>call:set_timer{duration:5}</tool_call>Done."),
        )
    }

    @Test
    fun `less-than and greater-than comparisons are left alone`() {
        assertEquals("x<y and a>b", stripSystemTags("x<y and a>b"))
    }

    @Test
    fun `generic type brackets are left alone`() {
        assertEquals("List<String>", stripSystemTags("List<String>"))
    }

    @Test
    fun `spaced comparison operators are left alone`() {
        assertEquals("2 < 3 and 5 > 4", stripSystemTags("2 < 3 and 5 > 4"))
    }
}
