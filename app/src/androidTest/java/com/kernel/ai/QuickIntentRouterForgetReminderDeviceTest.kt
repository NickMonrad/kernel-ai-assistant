package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * #2567 on device: "don't forget to remind me to …" and "don't let me forget to …" are reminders, and
 * "don't forget <fact>" stays a memory. "you didn't remind me to …" falls through. The regex-only rewrite and the
 * reminder patterns must run on the Android regex engine (ICU). A null classifier means every route comes from a
 * pattern. The clock is midday, so a bare "5" reads as 17:00.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterForgetReminderDeviceTest {

    private val router = QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(12, 0) })

    @Test
    fun forgottenReminderWithTimeRoutesToAddReminder() {
        val result = router.route("don't forget to remind me to call mum at 5")
        assertTrue("must be a regex match, was $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("add_reminder", intent.intentName)
        assertEquals("call mum", intent.params["item"])
        assertEquals("17:00", intent.params["time"])
    }

    @Test
    fun forgottenReminderWithoutTimeAsksForTheTime() {
        val result = router.route("don't let me forget to call mum")
        assertTrue("must ask a slot question, was $result", result is QuickIntentRouter.RouteResult.NeedsSlot)
        assertEquals("add_reminder", (result as QuickIntentRouter.RouteResult.NeedsSlot).intent.intentName)
    }

    @Test
    fun forgottenFactSavesMemory() {
        val result = router.route("don't forget that I'm allergic to nuts")
        assertTrue("must be a regex match, was $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals("save_memory", (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun negatedReminderFallsThrough() {
        val result = router.route("you didn't remind me to call mum")
        assertTrue("must fall through, was $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }
}
