package com.kernel.ai.core.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the #2167 "set a timer" rule on a device. Android's `java.util.regex` is ICU-backed while JVM unit
 * tests use the JDK engine, so the rule must match the same inputs on both (#1968). Expected strings match
 * the JVM unit tests in `TranscriptNormaliserTest`.
 */
@RunWith(AndroidJUnit4::class)
class TranscriptNormaliserDeviceTest {

    @Test
    fun set_a_time_rewrites_on_android_regex() {
        assertEquals("set a timer", TranscriptNormaliser.normalise("set a time"))
        assertEquals("set a timer for 5 minutes", TranscriptNormaliser.normalise("set a time for 5 minutes"))
        assertEquals(
            "Set a timer for ten minutes",
            TranscriptNormaliser.normalise("Set a time for ten minutes"),
        )
        assertEquals("SET A TIMER FOR 5 MINUTES", TranscriptNormaliser.normalise("SET A TIME FOR 5 MINUTES"))
    }

    @Test
    fun set_a_time_rewrites_heads_units_and_tails_on_android_regex() {
        assertEquals("set a timer for 3 minutes", TranscriptNormaliser.normalise("set a tim for 3 minutes"))
        assertEquals("set a timer for 10 minutes", TranscriptNormaliser.normalise("see a timer for 10 minutes"))
        assertEquals("set a timer for 5 mins", TranscriptNormaliser.normalise("set a time for 5 mins"))
        assertEquals(
            "set a timer for 5 minutes and 30 seconds",
            TranscriptNormaliser.normalise("set a time for 5 minutes and 30 seconds"),
        )
        assertEquals("set a timer for forty five minutes", TranscriptNormaliser.normalise("set a time for forty five minutes"))
        assertEquals("set a timer for half an hour", TranscriptNormaliser.normalise("set a time for half an hour"))
    }

    @Test
    fun set_a_time_leaves_other_phrases_alone_on_android_regex() {
        assertEquals("set a time for 5pm", TranscriptNormaliser.normalise("set a time for 5pm"))
        assertEquals("set a time for the meeting", TranscriptNormaliser.normalise("set a time for the meeting"))
        assertEquals("set a timeline", TranscriptNormaliser.normalise("set a timeline"))
        // [0-9] not \d: an Arabic-Indic digit is not a duration amount on either engine.
        assertEquals("set a time for ٥ minutes", TranscriptNormaliser.normalise("set a time for ٥ minutes"))
    }

    /** #2167 connector, dangling and time-it rules: the same strings as the JVM tests, on the device engine. */
    @Test
    fun set_a_time_connectors_and_time_it_rewrite_on_android_regex() {
        assertEquals("Set a timer for five seconds", TranscriptNormaliser.normalise("Set a time of a five seconds"))
        assertEquals("set a timer for five seconds", TranscriptNormaliser.normalise("set a time at for five seconds"))
        assertEquals("set a timer", TranscriptNormaliser.normalise("set a time of"))
        assertEquals("set a timer for five minutes", TranscriptNormaliser.normalise("time it for five minutes"))
        assertEquals("time it right", TranscriptNormaliser.normalise("time it right"))
        assertEquals("set a time of 5 o'clock", TranscriptNormaliser.normalise("set a time of 5 o'clock"))
        assertEquals(
            "set a time of five seconds",
            TranscriptNormaliser.normalise("set a time of five seconds", timerRules = false),
        )
    }

    /** #2386: "turn on the light" heard as "turn on the line" must become the torch phrase on the device engine too. */
    @Test
    fun turn_on_the_line_rewrites_to_light_on_android_regex() {
        assertEquals("Turn on the light", TranscriptNormaliser.normalise("Turn on the line"))
        assertEquals("What? Turn on the light", TranscriptNormaliser.normalise("What? Turn on the line."))
        assertEquals("switch off my light", TranscriptNormaliser.normalise("switch off my line"))
        assertEquals("hold the line", TranscriptNormaliser.normalise("hold the line"))
    }
}
