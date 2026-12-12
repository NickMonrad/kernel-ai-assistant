package com.kernel.ai.core.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Inflect number-run regex on Android's ICU engine (#2501 review). Its word boundaries are letter-or-digit classes,
 * so ICU and the JVM agree. These probes match the JVM test `number_run_probes_match_on_the_jvm`. "ā7" is the probe
 * that differs when `\w` is used: ICU counts "ā" as a word character, the JVM does not.
 */
@RunWith(AndroidJUnit4::class)
class NumberRunRegexDeviceTest {

    @Test
    fun ordinary_numbers_and_digit_groups_are_not_runs_on_icu() {
        assertEquals(emptyList<String>(), runs("The count says 1,234,567 at the last census"))
        assertEquals(emptyList<String>(), runs("Please remind me at 7:45 to leave"))
        assertEquals(emptyList<String>(), runs("The bill came to 234,567 dollars"))
    }

    @Test
    fun number_word_phrases_are_runs_on_icu() {
        assertEquals(listOf("fifteen thousand"), runs("roughly fifteen thousand people"))
        assertEquals(listOf("fifteen thousand"), runs("about fifteen thousand people"))
    }

    @Test
    fun a_macron_neighbour_is_not_a_run_on_icu() {
        assertEquals(emptyList<String>(), runs("ā7 seven"))
    }

    @Test
    fun a_word_before_a_digit_run_is_not_part_of_it_on_icu() {
        assertEquals(listOf("5 seven"), runs("rima 5 seven"))
    }

    private fun runs(text: String): List<String> =
        InflectMicroTextFrontend.numberRunRanges(text).map { text.substring(it.first, it.last + 1) }
}
