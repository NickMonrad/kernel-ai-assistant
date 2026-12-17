package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2582 on device: a remind-me whose task stops, cancels, clears, dismisses, deletes or switches off an alarm or timer
 * never routes to set_alarm, set_timer, cancel_alarm or cancel_timer, through the regex layer of [QuickIntentRouter] on
 * the Android regex engine (ICU). Also the #2584 follow-ups: the "I'd like" veto with a curly apostrophe, "what I said
 * about" as explicit memory, and genuine alarm and timer commands still routing.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterRemindCancelDeviceTest {

    private val router = QuickIntentRouter()

    private fun routedIntent(input: String): String? =
        when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    private fun assertNoAlarmOrTimerCommand(input: String) {
        val routed = routedIntent(input)
        assertTrue(
            "\"$input\" must not run an alarm or timer command, was $routed",
            routed !in ALARM_OR_TIMER_COMMANDS,
        )
    }

    @Test
    fun remindWithAStopTaskNeverRunsAnAlarmOrTimerCommand() {
        listOf(
            "remind me to cancel the alarm for 7",
            "remind me to delete the alarm for 7",
            "remember to remind me to stop the timer",
            "remind me to turn off the alarm at 6 tomorrow",
            "can you remind me to switch off the timer",
            "don't forget to remind me to cancel the alarm for 7",
            "Don’t forget to remind me to cancel the alarm for 7",
            "remind me later to cancel the alarm",
            "remind us to stop the timer",
            "remind me in 5 minutes to turn off the oven timer",
        ).forEach(::assertNoAlarmOrTimerCommand)
    }

    @Test
    fun setAReminderOrRememberLeadWithAStopTaskNeverRunsAnAlarmOrTimerCommand() {
        listOf(
            "set a reminder to cancel the alarm for 7",
            "remember to stop the timer",
            "remember that I need to stop the timer at 5",
            "remember that I’m going to stop the timer at 5",
            "set a reminder for 5pm to cancel the alarm",
            "set a reminder at 5pm to stop the timer",
            "please remember to switch off my timer",
            "remember to buy milk, and stop the timer",
            "remember to switch the timer off",
            "set me a reminder to cancel the alarm for 7",
            "set reminder to cancel the alarm for 7",
            "add a reminder to stop the timer",
            "could you set a reminder to cancel the alarm for 7",
        ).forEach(::assertNoAlarmOrTimerCommand)
        assertEquals("save_memory", routedIntent("remember to stop the timer"))
        assertEquals("save_memory", routedIntent("remember to buy milk, and stop the timer"))
    }

    @Test
    fun genuineAlarmAndTimerCommandsStillRoute() {
        assertEquals("cancel_alarm", routedIntent("cancel the alarm for 7"))
        assertEquals("cancel_timer", routedIntent("stop the timer"))
        assertEquals("set_alarm", routedIntent("set an alarm for 7"))
        assertEquals("add_reminder", routedIntent("remind me at 7 to call mum"))
    }

    @Test
    fun iWouldLikeWithoutASpaceIsARequestNotAMemory() {
        listOf("forget that I'd like a timer for 5 minutes", "forget that I’d like a timer for 5 minutes").forEach { input ->
            assertTrue("\"$input\" must not be forget_memory", routedIntent(input) != "forget_memory")
        }
    }

    @Test
    fun forgetWhatISaidAboutTheTimerIsExplicitMemory() {
        val result = router.route("forget what I said about the timer")
        assertTrue("was $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("forget_memory", intent.intentName)
        assertEquals("the timer", intent.params["query"])
    }

    private companion object {
        val ALARM_OR_TIMER_COMMANDS = setOf("set_alarm", "cancel_alarm", "cancel_timer", "cancel_timer_named", "set_timer")
    }
}
