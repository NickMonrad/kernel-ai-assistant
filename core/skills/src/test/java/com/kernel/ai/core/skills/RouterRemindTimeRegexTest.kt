package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * JVM mirror of RouterRemindTimeDeviceTest (#2803, #2745, #2807). The device test runs on the Android regex engine only in
 * androidTest, so these assertions run here too, on the same RouterFrames functions.
 */
class RouterRemindTimeRegexTest {

    @Test
    fun remindWhenThatKeepsTheStatementVerbatim() {
        val atFive = RouterFrames.remindClause("remind me at 5 that the bins go out")
        assertEquals("at 5", atFive?.whenText)
        assertEquals("the bins go out", atFive?.payload)
        assertTrue(atFive?.verbatim == true)
        assertEquals("tomorrow", RouterFrames.remindClause("remind me tomorrow that the bins go out")?.whenText)
        assertEquals("on Friday", RouterFrames.remindClause("remind me on Friday that the bins go out")?.whenText)
    }

    @Test
    fun remindWhenThatDoesNotTakeAnotherWord() {
        assertNull(RouterFrames.remindClause("remind me that's the bins day"))
        assertNull(RouterFrames.remindClause("remind me that the bins go out"))
    }

    @Test
    fun thatWhenAsksWhatIsNotAPlainClock() {
        assertNull(RouterFrames.thatWhen("at half 5").time)
        assertNull(RouterFrames.thatWhen("tomorrow morning").time)
        assertEquals("7am", RouterFrames.thatWhen("at 7 tomorrow morning").time)
        assertEquals("tomorrow", RouterFrames.thatWhen("at 7 tomorrow morning").day)
        assertEquals("5pm", RouterFrames.thatWhen("at 5pm").time)
        assertNull(RouterFrames.thatWhen("at five past 5").time)
        assertNull(RouterFrames.thatWhen("at ten to 6").time)
        assertNull(RouterFrames.thatWhen("at 20 past 6").time)
        assertNull(RouterFrames.thatWhen("this afternoon").time)
        assertTrue(RouterFrames.hasPayloadTimeIdiom("call mum at five past 5"))
        assertFalse(RouterFrames.hasPayloadTimeIdiom("call mum at ten to 6"))
        assertFalse(RouterFrames.hasPayloadTimeIdiom("go to the shop at 5"))
        assertTrue(RouterFrames.isThatWhen("at 5"))
        assertFalse(RouterFrames.isThatWhen("to buy milk"))
        // Round 4 (#2807): a dotted time reads like a colon time, and midday is noon.
        assertNull(RouterFrames.thatWhen("at 5.30").day)
        assertEquals("5:30", RouterFrames.thatWhen("at 5.30").time)
        assertEquals("noon", RouterFrames.thatWhen("at midday").time)
        assertTrue(RouterFrames.hasTimeIdiom("at half 5"))
        assertTrue(RouterFrames.hasTimeIdiom("at quarter to 6"))
        assertFalse(RouterFrames.hasTimeIdiom("at half past 5"))
    }

    @Test
    fun cancelNounMustFollowTheVerb() {
        assertFalse(RouterFrames.isCancelClockTask("stop by the shop for timer batteries at 5"))
        assertFalse(RouterFrames.isCancelClockTask("remove the alarm clock batteries at 5"))
        assertFalse(RouterFrames.isCancelClockTask("clear the table before the alarm at 5"))
        assertTrue(RouterFrames.isCancelClockTask("cancel the oven timer at 5"))
        assertTrue(RouterFrames.isCancelClockTask("cancel the alarm at 6 thanks"))
    }

    @Test
    fun cancelTaskKeepsItsTimeAndSplitsItsDay() {
        assertTrue(RouterFrames.isCancelClockTask("cancel the alarm at 6"))
        assertTrue(RouterFrames.isCancelClockTask("stop the timer at 5"))
        assertTrue(RouterFrames.isCancelClockTask("turn off the alarm at 7pm"))
        assertFalse(RouterFrames.isCancelClockTask("turn off the lights at 5"))
        assertFalse(RouterFrames.isCancelClockTask("call mum at 5"))
        val day = RouterFrames.cancelTaskDay("cancel the alarm on friday")
        assertEquals("cancel the alarm", day.item)
        assertEquals("friday", day.day)
        val timed = RouterFrames.cancelTaskDay("cancel the alarm at 6pm tomorrow")
        assertEquals("cancel the alarm at 6pm", timed.item)
        assertEquals("tomorrow", timed.day)
        val none = RouterFrames.cancelTaskDay("stop the timer at 5")
        assertEquals("stop the timer at 5", none.item)
        assertNull(none.day)
    }
}
