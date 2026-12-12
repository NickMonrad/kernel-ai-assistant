package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2567 on device: "don't forget to remind me to …" and "don't let me forget to …" are reminders, and
 * "don't forget <fact>" stays a memory. The regex-only rewrite and the reminder patterns must run on the Android
 * regex engine (ICU). A null classifier means every route comes from a pattern.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterForgetReminderDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertReminder(input: String) {
        val result = router.route(input)
        val intentName = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertEquals("\"$input\" must route to add_reminder, was $result", "add_reminder", intentName)
    }

    private fun assertMemory(input: String, intentName: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(input, intentName, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    @Test
    fun forgottenRemindersRouteToAddReminder() {
        assertReminder("don't forget to remind me to call mum at 5")
        assertReminder("please don't forget to remind me to call mum at 5pm")
        assertReminder("don't let me forget to call mum at 5pm")
        assertReminder("remember to remind me to call mum at 5pm")
    }

    @Test
    fun forgottenFactsStillSaveMemory() {
        assertMemory("don't forget that I'm allergic to nuts", "save_memory")
        assertMemory("remember that Sarah can't play on Saturdays", "save_memory")
        assertMemory("don't forget to buy milk", "save_memory")
    }
}
