package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SpokenClockTest {

    @Test
    fun `24 hour hundred forms read as clock times in clock context`() {
        assertEquals("tomorrow at 23:00", normalizeSpokenClock("tomorrow at twenty three hundred"))
        assertEquals("23:00", normalizeSpokenClock("twenty three hundred"))
        assertEquals("23:00", normalizeSpokenClock("twenty-three hundred"))
        assertEquals("19:00", normalizeSpokenClock("nineteen hundred"))
        assertEquals("19:00", normalizeSpokenClock("nineteen hundred hours"))
        assertEquals("07:00", normalizeSpokenClock("oh seven hundred"))
        assertEquals("07:00", normalizeSpokenClock("oh seven hundred hours"))
        assertEquals("07:00", normalizeSpokenClock("seven hundred hours"))
        assertEquals("at 07:00", normalizeSpokenClock("at seven hundred hours"))
    }

    @Test
    fun `24 hour minute forms read as clock times`() {
        assertEquals("19:30", normalizeSpokenClock("nineteen thirty"))
        assertEquals("at 19:30", normalizeSpokenClock("at nineteen thirty"))
        assertEquals("23:30", normalizeSpokenClock("twenty three thirty"))
        assertEquals("07:05", normalizeSpokenClock("oh seven oh five"))
        assertEquals("07:15", normalizeSpokenClock("oh seven fifteen"))
        assertEquals("19:05", normalizeSpokenClock("nineteen oh five"))
    }

    @Test
    fun `24 hour hour words in clock context read as digits`() {
        assertEquals("tomorrow at 23", normalizeSpokenClock("tomorrow at twenty three"))
        assertEquals("at 19", normalizeSpokenClock("at nineteen"))
    }

    @Test
    fun `number phrases outside clock context stay as spoken`() {
        assertEquals("twenty three hundred dollars", normalizeSpokenClock("twenty three hundred dollars"))
        assertEquals("two hundred dollars", normalizeSpokenClock("two hundred dollars"))
        assertEquals("work two hundred hours", normalizeSpokenClock("work two hundred hours"))
    }

    @Test
    fun `twelve hour forms are unchanged`() {
        assertEquals("7:30 pm", normalizeSpokenClock("seven thirty pm"))
        assertEquals("7 o'clock", normalizeSpokenClock("seven o'clock"))
        assertEquals("12:30", normalizeSpokenClock("twelve thirty"))
    }

    @Test
    fun `half with a digit hour is half past it in a whole reply or after at by until till around (#2993)`() {
        assertEquals("5:30", normalizeSpokenClock("half 5"))
        assertEquals("5:30 please", normalizeSpokenClock("half 5 please"))
        assertEquals("at 5:30", normalizeSpokenClock("at half 5"))
        assertEquals("by 5:30 pm", normalizeSpokenClock("by half 5 pm"))
    }

    @Test
    fun `half with a digit in a sentence or past twelve is left as said (#2993)`() {
        assertEquals("buy half 2 cakes", normalizeSpokenClock("buy half 2 cakes"))
        assertEquals("half 13", normalizeSpokenClock("half 13"))
        assertEquals("5:30", normalizeSpokenClock("half past 5"))
    }

    @Test
    fun `half with a digit reads with a day or part of day after it (#2997)`() {
        assertEquals("5:30 tomorrow", normalizeSpokenClock("half 5 tomorrow"))
        assertEquals("5:30 on friday", normalizeSpokenClock("half 5 on friday"))
        assertEquals("5:30 this arvo", normalizeSpokenClock("half 5 this arvo"))
        assertEquals("5:30 this afternoon", normalizeSpokenClock("half 5 this afternoon"))
        assertEquals("5:30 in the evening", normalizeSpokenClock("half 5 in the evening"))
        assertEquals("5:30 in the morning", normalizeSpokenClock("half 5 in the morning"))
        assertEquals("5:30 tonight", normalizeSpokenClock("half 5 tonight"))
        assertEquals("5:30 today", normalizeSpokenClock("half 5 today"))
        assertEquals("5:30 o'clock", normalizeSpokenClock("half 5 o'clock"))
        assertEquals("5:30 or so", normalizeSpokenClock("half 5 or so"))
    }

    @Test
    fun `half with a digit reads with a day or clock word before it (#2997)`() {
        assertEquals("tomorrow 5:30", normalizeSpokenClock("tomorrow half 5"))
        assertEquals("on friday 5:30", normalizeSpokenClock("on friday half 5"))
        assertEquals("about 5:30", normalizeSpokenClock("about half 5"))
        assertEquals("before 5:30", normalizeSpokenClock("before half 5"))
        assertEquals("after 5:30", normalizeSpokenClock("after half 5"))
        assertEquals("for 5:30", normalizeSpokenClock("for half 5"))
    }

    @Test
    fun `half with a digit in a sentence without a clock or day word stays as said (#2997)`() {
        assertEquals("buy half 2 cakes", normalizeSpokenClock("buy half 2 cakes"))
        assertEquals("cut half 3 slices tomorrow", normalizeSpokenClock("cut half 3 slices tomorrow"))
        assertEquals("half 13 tomorrow", normalizeSpokenClock("half 13 tomorrow"))
    }
}
