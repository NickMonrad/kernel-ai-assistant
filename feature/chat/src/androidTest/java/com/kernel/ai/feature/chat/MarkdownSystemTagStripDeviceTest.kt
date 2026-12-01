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
}
