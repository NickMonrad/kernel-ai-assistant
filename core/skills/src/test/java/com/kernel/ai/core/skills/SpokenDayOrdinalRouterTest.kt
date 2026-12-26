package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/**
 * #2729: a spoken day ordinal ("on the twentieth") reads as the digit ordinal ("on the 20th") in a reminder's date. Each
 * form gives the same params as its digit form. A bare word that is not in a date position ("first thing tomorrow") is
 * not a date. Fixed clock: Fri 18 Dec 2026 21:30.
 */
class SpokenDayOrdinalRouterTest {

    private val friday2130 = LocalDateTime.of(2026, 12, 18, 21, 30)

    private fun params(phrase: String): Map<String, String> {
        val result = QuickIntentRouter(clock = { friday2130 }).route(phrase)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$phrase')")
            .intent.params
    }

    private fun dayOf(phrase: String): String? {
        val result = QuickIntentRouter(clock = { friday2130 }).route(phrase)
        return (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("day")
    }

    @Test
    fun `the vet at 7 on the twentieth gives the 20th at 19 00`() {
        val p = params("remind me to call the vet at 7 on the twentieth")
        assertEquals("call the vet", p["item"])
        assertEquals("20th", p["day"])
        assertEquals("19:00", p["time"])
    }

    @ParameterizedTest(name = "{0} -> day {1}")
    @CsvSource(
        "the first,1st",
        "the second,2nd",
        "the third,3rd",
        "the fourth,4th",
        "the eleventh,11th",
        "the twelfth,12th",
        "the thirteenth,13th",
        "the nineteenth,19th",
        "the twentieth,20th",
        "the twenty first,21st",
        "the twenty-first,21st",
        "the twentyfirst,21st",
        "the twenty second,22nd",
        "the twenty-third,23rd",
        "the twenty-eighth,28th",
        "the thirtieth,30th",
        "the thirty first,31st",
        "the thirty-first,31st",
    )
    fun `each spoken ordinal after the reads as its digit ordinal`(phrase: String, expected: String) {
        assertEquals(expected, dayOf("remind me to pay rent on $phrase at 7"))
        assertEquals(expected, dayOf("remind me to pay rent $phrase at 7"))
    }

    @ParameterizedTest(name = "{0} -> day {1}")
    @CsvSource(
        "the twentieth of December,20th of December",
        "December twentieth,December 20th",
        "twentieth December,20th December",
        "thirty-first of December,31st of December",
        "the twenty first of December,21st of December",
        "december twenty-first,December 21st",
        "twenty first march,21st March",
    )
    fun `a spoken ordinal next to a month reads as the digit form`(phrase: String, expected: String) {
        assertEquals(expected, dayOf("remind me to pay rent on $phrase at 7"))
    }

    @Test
    fun `the spoken form and the digit form give the same params`() {
        val spoken = params("remind me to call the vet at 7 on the twentieth of December")
        val digit = params("remind me to call the vet at 7 on the 20th of December")
        assertEquals(digit, spoken)
    }

    @Test
    fun `an invalid spoken day gives the same params as its digit form`() {
        val spoken = params("remind me to pay rent on the thirty-first of February at 7")
        val digit = params("remind me to pay rent on the 31st of February at 7")
        assertEquals(digit, spoken)
        assertEquals("31st of February", spoken["day"])
    }

    @Test
    fun `the spoken twentieth in a weekday phrase reads as the digit day`() {
        assertEquals("20th", dayOf("remind me on sunday the twentieth at 7 to call mum"))
    }

    @Test
    fun `first in first thing tomorrow is not a date`() {
        assertNotEquals("1st", dayOf("remind me to call mum at 7 first thing tomorrow"))
        assertNotEquals("1st", dayOf("remind me first thing tomorrow to call mum at 7"))
    }

    @Test
    fun `first in the first one is not a date`() {
        assertNotEquals("1st", dayOf("remind me to take the first one at 7"))
        assertNotEquals("1st", dayOf("remind me to call the first aid kit at 7"))
    }

    @Test
    fun `a word ordinal with no date cue is not read as a date`() {
        assertNotEquals("20th", dayOf("remind me to call mum at 7 twentieth"))
    }
}
