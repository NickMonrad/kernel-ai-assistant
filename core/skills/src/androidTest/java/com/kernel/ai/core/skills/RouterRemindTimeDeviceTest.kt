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
