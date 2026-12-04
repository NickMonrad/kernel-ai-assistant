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

    @Test
    fun `closing tag inside inline code is shown unchanged`() {
        assertEquals("Use `</div>` to close", stripSystemTags("Use `</div>` to close"))
    }

    @Test
    fun `routing think tag inside inline code is shown unchanged`() {
        assertEquals("`</think>` ends reasoning", stripSystemTags("`</think>` ends reasoning"))
    }

    @Test
    fun `double backtick span keeps its single backticks and tag`() {
        assertEquals("``a `</b>` c``", stripSystemTags("``a `</b>` c``"))
    }

    @Test
    fun `tags inside a fenced html block are shown unchanged`() {
        val block = "```html\n<div>\n  <b>hi</b>\n</div>\n```"
        assertEquals(block, stripSystemTags(block))
    }

    @Test
    fun `unclosed fence keeps its tags while streaming`() {
        assertEquals("```\n<b>x</b>", stripSystemTags("```\n<b>x</b>"))
    }

    @Test
    fun `routing tags outside code are removed while code keeps its tags`() {
        assertEquals("Use `<br>` here.", stripSystemTags("<think>plan</think>Use `<br>` here."))
    }

    @Test
    fun `routing block wrapping an inline code span is removed with its content`() {
        assertEquals("Done.", stripSystemTags("<tool_call>call `x`</tool_call>Done."))
    }

    @Test
    fun `fenced block between routing blocks keeps its tags`() {
        assertEquals(
            "```\n</div>\n```",
            stripSystemTags("<think>plan</think>\n```\n</div>\n```\n<thought>x</thought>"),
        )
    }

    @Test
    fun `think block whose inline code span holds its close tag is removed`() {
        assertEquals(
            "Answer with `x`.",
            stripSystemTags("<think>use ` for code</think>Answer with `x`."),
        )
    }

    @Test
    fun `think block whose fence is unclosed is removed`() {
        assertEquals("Answer", stripSystemTags("<think>\n```\ndraft\n</think>Answer"))
    }

    @Test
    fun `think block is removed when a code span would cross a paragraph break`() {
        assertEquals(
            "Para `one\n\nPara two  `x`",
            stripSystemTags("Para `one\n\nPara two <think>s</think> `x`"),
        )
    }

    @Test
    fun `private-use sentinels in model text are shown unchanged`() {
        assertEquals("a \uE0007\uE001 b", stripSystemTags("a \uE0007\uE001 b"))
        assertEquals("\uE00099999999999\uE001", stripSystemTags("\uE00099999999999\uE001"))
        assertEquals("`code` \uE0000\uE001", stripSystemTags("`code` \uE0000\uE001"))
    }

    @Test
    fun `empty fence closed on the next line does not hide the following routing block`() {
        assertEquals(
            "```\n```\nDone\n```\nx\n```",
            stripSystemTags("```\n```\n<think>secret</think>Done\n```\nx\n```"),
        )
    }

    @Test
    fun `four backtick line is prose so a routing block inside it is removed`() {
        assertEquals(
            "````\n\n````\nHi",
            stripSystemTags("````\n<think>s</think>\n````\nHi"),
        )
    }

    @Test
    fun `four backtick run closes a three backtick fence so the routing block after it is removed`() {
        assertEquals(
            "````\n```\n<b>x</b>\n````\nHi",
            stripSystemTags("````\n```\n<b>x</b>\n````\n<think>s</think>Hi"),
        )
    }

    @Test
    fun `four backtick closer of an open fence hides the routing block after it`() {
        assertEquals(
            "```\nfoo\n````\nDone",
            stripSystemTags("```\nfoo\n````\n<think>secret</think>Done"),
        )
    }

    @Test
    fun `four backtick closer then a three backtick line does not hide a later routing block`() {
        assertEquals(
            "```\na\n````\nb\n```\nafter",
            stripSystemTags("```\na\n````\nb\n```\n<think>s</think>after"),
        )
    }

    @Test
    fun `four backtick closer with an info-string opener does not hide a later routing block`() {
        assertEquals(
            "```kotlin\na\n````\nExplanation\n```\nafter",
            stripSystemTags("```kotlin\na\n````\nExplanation\n```\n<think>s</think>after"),
        )
    }

    @Test
    fun `four backtick closer with CRLF line endings does not hide a later routing block`() {
        assertEquals(
            "```\r\na\r\n````\r\nb\r\n```\r\nafter",
            stripSystemTags("```\r\na\r\n````\r\nb\r\n```\r\n<think>s</think>after"),
        )
    }

    @Test
    fun `four backtick run neither opens nor closes an inline code span`() {
        assertEquals("````a```` Hi", stripSystemTags("````a```` <think>s</think>Hi"))
    }

    @Test
    fun `line starting with an inline backtick span is not a fence`() {
        assertEquals(
            "```<b>``` is bold html\nAnswer",
            stripSystemTags("```<b>``` is bold html\n<think>secret</think>Answer"),
        )
    }

    @Test
    fun `trailing whitespace is trimmed after an unclosed fence`() {
        assertEquals("```\ncode", stripSystemTags("```\ncode\n\n  "))
    }

    @Test
    fun `self-closing tag inside code is kept while one outside is removed`() {
        assertEquals("Use `<br>` and", stripSystemTags("Use `<br>` and <br>"))
    }

    @Test
    fun `fence closer with an info string does not close the fence`() {
        val text = "```\na\n```kotlin\n<think>secret</think>\n```\nAnswer"
        assertEquals("```\na\n```kotlin\n<think>secret</think>\n```\nAnswer", stripSystemTags(text))
    }

    @Test
    fun `fence closer followed by trailing spaces still closes the fence`() {
        assertEquals(
            "```\na\n```  \nAnswer",
            stripSystemTags("```\na\n```  \n<think>secret</think>Answer"),
        )
    }

    @Test
    fun `fence opener with a free-text info string is prose so its routing block is removed`() {
        assertEquals(
            "``` is how a fence starts\nAnswer",
            stripSystemTags("    ``` is how a fence starts\n<think>secret</think>Answer"),
        )
    }

    @Test
    fun `indented fence opener with a word info string keeps its routing block as code`() {
        val text = "- item\n  ```kotlin\n<think>secret</think>\n  ```\nAnswer"
        assertEquals(text, stripSystemTags(text))
    }
}
