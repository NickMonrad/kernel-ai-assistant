package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the #1765 system-tag strip rule on a device. Android's `java.util.regex` is ICU-backed while JVM unit
 * tests use the JDK engine, so a construct that compiles or matches differently on Android passes JVM tests
 * and fails only here. The strip pattern is a file-level val, so a compile failure would break every assistant
 * bubble. Expected strings match the JVM unit tests in MarkdownSystemTagStripTest.
 */
@RunWith(AndroidJUnit4::class)
class MarkdownSystemTagStripDeviceTest {

    @Test
    fun paired_inline_tags_keep_visible_words_on_android_regex() {
        assertEquals(
            "Edmund Hillary and Tenzing Norgay summited Everest.",
            stripSystemTags("Edmund Hillary <i>and</i> Tenzing Norgay summited Everest."),
        )
        assertEquals("Note: the summit was in 1953.", stripSystemTags("<b>Note</b>: the summit was in 1953."))
    }

    @Test
    fun routing_blocks_are_removed_with_content_on_android_regex() {
        assertEquals("Kia ora.", stripSystemTags("<think>internal reasoning</think>Kia ora."))
        assertEquals("Kia ora.", stripSystemTags("<thinking>plan the answer</thinking>Kia ora."))
        assertEquals("Kia ora.", stripSystemTags("<THINK>internal reasoning</THINK>Kia ora."))
        assertEquals("Done.", stripSystemTags("<tool_call>call:set_timer{duration:5}</tool_call>Done."))
    }

    @Test
    fun comparisons_and_generics_are_left_alone_on_android_regex() {
        assertEquals("x<y and a>b", stripSystemTags("x<y and a>b"))
        assertEquals("List<String>", stripSystemTags("List<String>"))
        assertEquals("2 < 3 and 5 > 4", stripSystemTags("2 < 3 and 5 > 4"))
    }

    @Test
    fun code_spans_and_fences_keep_their_tags_on_android_regex() {
        assertEquals("Use `</div>` to close", stripSystemTags("Use `</div>` to close"))
        assertEquals("`</think>` ends reasoning", stripSystemTags("`</think>` ends reasoning"))
        assertEquals("``a `</b>` c``", stripSystemTags("``a `</b>` c``"))
        val block = "```html\n<div>\n  <b>hi</b>\n</div>\n```"
        assertEquals(block, stripSystemTags(block))
        assertEquals("```\n<b>x</b>", stripSystemTags("```\n<b>x</b>"))
    }

    @Test
    fun routing_tags_outside_code_are_removed_on_android_regex() {
        assertEquals("Use `<br>` here.", stripSystemTags("<think>plan</think>Use `<br>` here."))
        assertEquals("Done.", stripSystemTags("<tool_call>call `x`</tool_call>Done."))
        assertEquals(
            "```\n</div>\n```",
            stripSystemTags("<think>plan</think>\n```\n</div>\n```\n<thought>x</thought>"),
        )
    }

    @Test
    fun routing_blocks_with_code_inside_are_removed_on_android_regex() {
        assertEquals("Answer with `x`.", stripSystemTags("<think>use ` for code</think>Answer with `x`."))
        assertEquals("Answer", stripSystemTags("<think>\n```\ndraft\n</think>Answer"))
        assertEquals(
            "Para `one\n\nPara two  `x`",
            stripSystemTags("Para `one\n\nPara two <think>s</think> `x`"),
        )
    }

    @Test
    fun private_use_sentinels_in_model_text_are_shown_unchanged_on_android_regex() {
        assertEquals("a \uE0007\uE001 b", stripSystemTags("a \uE0007\uE001 b"))
        assertEquals("\uE00099999999999\uE001", stripSystemTags("\uE00099999999999\uE001"))
        assertEquals("`code` \uE0000\uE001", stripSystemTags("`code` \uE0000\uE001"))
    }

    @Test
    fun fence_and_span_edge_cases_on_android_regex() {
        assertEquals(
            "```\n```\nDone\n```\nx\n```",
            stripSystemTags("```\n```\n<think>secret</think>Done\n```\nx\n```"),
        )
        assertEquals(
            "````\n```\n<b>x</b>\n````\nHi",
            stripSystemTags("````\n```\n<b>x</b>\n````\n<think>s</think>Hi"),
        )
        assertEquals(
            "```<b>``` is bold html\nAnswer",
            stripSystemTags("```<b>``` is bold html\n<think>secret</think>Answer"),
        )
        assertEquals("```\ncode", stripSystemTags("```\ncode\n\n  "))
    }

    @Test
    fun four_backtick_line_is_prose_so_routing_block_inside_is_removed_on_android_regex() {
        assertEquals("````\n\n````\nHi", stripSystemTags("````\n<think>s</think>\n````\nHi"))
        assertEquals("````a```` Hi", stripSystemTags("````a```` <think>s</think>Hi"))
        assertEquals("```\nfoo\n````\nDone", stripSystemTags("```\nfoo\n````\n<think>secret</think>Done"))
        assertEquals("```\na\n````\nb\n```\nafter", stripSystemTags("```\na\n````\nb\n```\n<think>s</think>after"))
        assertEquals(
            "```kotlin\na\n````\nExplanation\n```\nafter",
            stripSystemTags("```kotlin\na\n````\nExplanation\n```\n<think>s</think>after"),
        )
        assertEquals(
            "```\r\na\r\n````\r\nb\r\n```\r\nafter",
            stripSystemTags("```\r\na\r\n````\r\nb\r\n```\r\n<think>s</think>after"),
        )
    }

    @Test
    fun fence_closer_and_opener_follow_renderer_fence_rules_on_android_regex() {
        val infoCloser = "```\na\n```kotlin\n<think>secret</think>\n```\nAnswer"
        assertEquals(infoCloser, stripSystemTags(infoCloser))
        assertEquals("```\na\n```  \nAnswer", stripSystemTags("```\na\n```  \n<think>secret</think>Answer"))
        assertEquals(
            "``` is how a fence starts\nAnswer",
            stripSystemTags("    ``` is how a fence starts\n<think>secret</think>Answer"),
        )
        val indentedWordOpener = "- item\n  ```kotlin\n<think>secret</think>\n  ```\nAnswer"
        assertEquals(indentedWordOpener, stripSystemTags(indentedWordOpener))
    }
}
