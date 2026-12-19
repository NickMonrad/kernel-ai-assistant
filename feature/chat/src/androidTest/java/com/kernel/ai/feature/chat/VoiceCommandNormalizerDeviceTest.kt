package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the #2795 voice normaliser on a device. Android's `java.util.regex` is ICU-backed while JVM unit
 * tests use the JDK engine, so a construct that compiles or matches differently on Android passes JVM tests
 * and fails only here. The #2795 fix added positional time-cue, spoken-time-shape and meridiem regexes
 * (TIME_CUE_BEFORE_NUMBER, SPOKEN_TIME_SHAPE, AM_AFTER_24H_TIME, SPOKEN_24H_WITH_MERIDIEM); this exercises
 * them end-to-end through [VoiceCommandNormalizer.normalize] on the device regex engine. Cases mirror the
 * JVM tests in VoiceCommandNormalizerTest.
 */
@RunWith(AndroidJUnit4::class)
class VoiceCommandNormalizerDeviceTest {

    /** #2795: a 13-23 hour with "am" conflicts and must stay words so the router asks, never set an alarm. */
    @Test
    fun am_after_a_24_hour_time_stays_words_on_android_regex() {
        assertEquals("remind me at sixteen forty five am", VoiceCommandNormalizer.normalize("remind me at sixteen forty five am"))
        assertEquals("remind me at fifteen twenty am", VoiceCommandNormalizer.normalize("remind me at fifteen twenty am"))
    }

    /** #2795: a conflicting "pm" is dropped, including the dotted "p.m." form. */
    @Test
    fun pm_after_a_24_hour_time_is_dropped_on_android_regex() {
        assertEquals("remind me at 16:45", VoiceCommandNormalizer.normalize("remind me at sixteen forty five pm"))
        assertEquals("remind me at 16:45", VoiceCommandNormalizer.normalize("remind me at sixteen forty five p.m."))
    }

    /** #2795: compound hours (twenty one/two/three) followed by minutes are 24-hour times after a cue. */
    @Test
    fun compound_hours_after_a_cue_are_times_on_android_regex() {
        assertEquals("set an alarm for 21:15", VoiceCommandNormalizer.normalize("set an alarm for twenty one fifteen"))
        assertEquals("set an alarm for 22:30", VoiceCommandNormalizer.normalize("set an alarm for twenty two thirty"))
        assertEquals("set an alarm for 23:45", VoiceCommandNormalizer.normalize("set an alarm for twenty three forty five"))
    }

    /** #2795: the time cue is positional; an alarm phrasing without "for" right before the time still cues. */
    @Test
    fun alarm_phrasings_without_for_are_time_context_on_android_regex() {
        assertEquals("set an alarm for tomorrow 16:30", VoiceCommandNormalizer.normalize("set an alarm for tomorrow sixteen thirty"))
        assertEquals("set alarm 16:30", VoiceCommandNormalizer.normalize("set alarm sixteen thirty"))
    }

    /** #2795: a context word anywhere in the sentence is not a cue; the year after "time" stays a year. */
    @Test
    fun a_year_after_the_word_time_is_not_a_clock_time_on_android_regex() {
        assertEquals(
            "what time did the war end in 1945",
            VoiceCommandNormalizer.normalize("what time did the war end in nineteen forty five"),
        )
    }

    /** #2795: outside a cue, "twenty NN" single tens words are years except "twenty thirty", which stays words. */
    @Test
    fun year_readings_outside_a_cue_on_android_regex() {
        assertEquals("2020", VoiceCommandNormalizer.normalize("twenty twenty"))
        assertEquals("2010", VoiceCommandNormalizer.normalize("twenty ten"))
        assertEquals("2015", VoiceCommandNormalizer.normalize("twenty fifteen"))
        assertEquals("1990", VoiceCommandNormalizer.normalize("nineteen ninety"))
        assertEquals("twenty thirty", VoiceCommandNormalizer.normalize("twenty thirty"))
        assertEquals("add twenty thirty litre bags", VoiceCommandNormalizer.normalize("add twenty thirty litre bags"))
    }

    /** #2795: after a cue the same phrase is a 24-hour time, and invalid minutes stay words. */
    @Test
    fun cued_times_and_invalid_minutes_on_android_regex() {
        assertEquals("remind me at 20:15", VoiceCommandNormalizer.normalize("remind me at twenty fifteen"))
        assertEquals("remind me at nineteen ninety", VoiceCommandNormalizer.normalize("remind me at nineteen ninety"))
    }

    /** #2795: outside a cue a time-shaped phrase in arithmetic sums as on main, not a clock time. */
    @Test
    fun arithmetic_outside_a_cue_sums_on_android_regex() {
        assertEquals("what is 45 plus 2", VoiceCommandNormalizer.normalize("what is fifteen thirty plus two"))
    }
}