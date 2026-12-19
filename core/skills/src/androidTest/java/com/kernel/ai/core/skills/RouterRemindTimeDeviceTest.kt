package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2803 and #2745 on device: the remind-time patterns (RouterFrames) compiled and run on the Android regex engine (ICU).
 * Android rejects some constructs the desktop JVM accepts and gives \s, \b and friends Unicode meanings (#1968), so JVM
 * unit tests alone cannot prove these patterns are device-safe.
 */
@RunWith(AndroidJUnit4::class)
class RouterRemindTimeDeviceTest {

    @Test
    fun remindWhenThatKeepsTheStatementVerbatim() {
        val atFive = RouterFrames.remindClause("remind me at 5 that the bins go out")
        assertEquals("at 5", atFive?.whenText)
        assertEquals("the bins go out", atFive?.payload)
        assertTrue(atFive?.verbatim == true)

        val tomorrow = RouterFrames.remindClause("remind me tomorrow that the bins go out")
        assertEquals("tomorrow", tomorrow?.whenText)
        assertEquals("the bins go out", tomorrow?.payload)

        val friday = RouterFrames.remindClause("remind me on Friday that the bins go out")
        assertEquals("on Friday", friday?.whenText)
        assertEquals("the bins go out", friday?.payload)
    }

    @Test
    fun remindWhenThatDoesNotTakeAnotherWord() {
        // "that's" is not the head "that", and a plain "remind me that S" has no when (frame 3 keeps it).
        assertNull(RouterFrames.remindClause("remind me that's the bins day"))
        assertNull(RouterFrames.remindClause("remind me that the bins go out"))
    }

    @Test
    fun thatWhenAsksWhatIsNotAPlainClock() {
        // "half 5" is 4:30 or 5:30, so the reminder asks; a day part sets am or pm; "at 7 tomorrow morning" is 7 am.
        assertNull(RouterFrames.thatWhen("at half 5").time)
        assertNull(RouterFrames.thatWhen("tomorrow morning").time)
        assertEquals("7am", RouterFrames.thatWhen("at 7 tomorrow morning").time)
        assertEquals("tomorrow", RouterFrames.thatWhen("at 7 tomorrow morning").day)
        assertEquals("5pm", RouterFrames.thatWhen("at 5pm").time)
        // A spoken minute is asked, never read as its digit: "five past 5" is not 17:00, "ten to 6" is not 18:00.
        assertNull(RouterFrames.thatWhen("at five past 5").time)
        assertNull(RouterFrames.thatWhen("at ten to 6").time)
        assertNull(RouterFrames.thatWhen("at 20 past 6").time)
        assertNull(RouterFrames.thatWhen("this afternoon").time)
        // A trailing "N to H" keeps its calendar reading (17:50), so it is not a spoken-minute idiom that asks.
        assertFalse(RouterFrames.hasPayloadTimeIdiom("call mum at ten to 6"))
        assertTrue(RouterFrames.hasPayloadTimeIdiom("call mum at five past 5"))
        assertNull(RouterFrames.thatWhen("at 5.30").day)
        assertEquals("5:30", RouterFrames.thatWhen("at 5.30").time)
        assertEquals("noon", RouterFrames.thatWhen("at midday").time)
        assertNull(RouterFrames.thatWhen("at half 5").time)
        assertFalse(RouterFrames.hasPayloadTimeIdiom("go to the shop at 5"))
        assertTrue(RouterFrames.isThatWhen("at 5"))
        assertFalse(RouterFrames.isThatWhen("to buy milk"))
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
