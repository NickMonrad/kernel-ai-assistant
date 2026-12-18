package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2205 on device: the regex layer of [QuickIntentRouter] runs on the Android regex engine, which
 * differs from the JVM engine in unit tests. A null classifier means every RegexMatch below comes
 * from a pattern, so a pass proves the on-device regex layer routed the phrase.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterRemovalDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertRegexRoute(input: String, expectedIntent: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(expectedIntent, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" should fall through but routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun removeWalkTheDogFromRemindersRoutesToRemoveFromList() {
        assertRegexRoute("Remove walk the dog from my reminders", "remove_from_list")
    }

    @Test
    fun fillerAndPleaseLeadsStillRouteToRemoveFromList() {
        assertRegexRoute("um remove walk the dog from my reminders", "remove_from_list")
        assertRegexRoute("can you please remove walk the dog from my reminders please", "remove_from_list")
    }

    /** #2747 — "delete the reminder to X" is a regex route on the Android engine too, with its params captured. */
    @Test
    fun deleteTheReminderToCallTheVetRoutesToRemoveFromList() {
        val reminderRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
        val result = reminderRouter.route("delete the reminder to call the vet")
        assertTrue("did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("remove_from_list", intent.intentName)
        assertEquals("call the vet", intent.params["item"])
        assertEquals("reminders list", intent.params["list_name"])
        assertEquals("to-do list", intent.params["fallback_list_name"])
    }

    @Test
    fun deleteTheReminderToCallTheVetPleaseDropsPlease() {
        val reminderRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
        val result = reminderRouter.route("delete the reminder to call the vet please")
        assertTrue("did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("remove_from_list", intent.intentName)
        assertEquals("call the vet", intent.params["item"])
    }

    @Test
    fun removingATimerNeverCreatesOne() {
        assertRegexRoute("Remove the 5 minute timer", "cancel_timer_named")
        assertRegexRoute("um remove the 5 minute timer", "cancel_timer_named")
        assertRegexRoute("Get rid of the 5 minute timer", "cancel_timer_named")
        assertRegexRoute("thanks, remove the 5 minute timer", "cancel_timer_named")
    }

    @Test
    fun removingAlarmsAndRemindersNeverCreatesThem() {
        assertRegexRoute("Remove the 10 minute alarm", "cancel_alarm")
        assertRegexRoute("Remove all timers", "cancel_timer")
    }

    @Test
    fun createPhrasingWithARemovalVerbKeepsItsCreateIntent() {
        assertRegexRoute("remind me to remove the bins at 7pm", "add_reminder")
    }

    @Test
    fun pronounOrOneLetterRemovedFromRemindersFallsThrough() {
        assertFallsThrough("Remove it from my reminders")
        assertFallsThrough("delete a from my reminders")
    }

    @Test
    fun negatedQuestionFramedOrPrepositionNamedTimerRemovalDoesNotCancel() {
        assertFallsThrough("How do I remove a timer")
        assertFallsThrough("don't remove the timer")
        assertFallsThrough("Should I get rid of the egg timer")
        assertFallsThrough("Remove the batteries from the kitchen timer")
    }

    @Test
    fun vetoedTimerCancelFallsThroughInsteadOfCreatingATimer() {
        assertFallsThrough("don't cancel the 5 minute timer")
        assertFallsThrough("how do I cancel the 5 minute timer")
    }

    @Test
    fun timerNameWithAPrepositionWithoutADeterminerIsCancelled() {
        assertRegexRoute("stop the 2 minutes to go timer", "cancel_timer_named")
        assertRegexRoute("cancel the 5 minutes of rest timer", "cancel_timer_named")
    }

    @Test
    fun commaSplitStopThenSetTimerCreatesA300SecondTimer() {
        val result = router.route("stop the music, set a timer for 5 minutes")

        assertTrue("expected a regex set_timer match but routed: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("set_timer", intent.intentName)
        assertEquals("300", intent.params["duration_seconds"])
    }

    @Test
    fun cancelVerbInAQuestionWithoutATimerIsNotATimerCancel() {
        val result = router.route("what time does the rain stop")

        val intentName = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertFalse("\"what time does the rain stop\" routed to a timer cancel: $result", intentName?.startsWith("cancel_timer") == true)
    }

    @Test
    fun cancelAlarmAtA24hTimeRoutesWithThatTime() {
        val result = router.route("cancel the alarm for 19:30")

        assertTrue("expected a regex cancel_alarm match but routed: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("cancel_alarm", intent.intentName)
        assertEquals("19:30", intent.params["time"])
        assertEquals(null, intent.params["time_ambiguous"])
    }

    @Test
    fun cancelAlarmAtA12hTimeRoutesWithThatTime() {
        val pm = router.route("remove my 6 pm alarm")
        assertEquals("18:00", ((pm as QuickIntentRouter.RouteResult.RegexMatch).intent).params["time"])

        val bare = router.route("delete the 7:30 alarm")
        val intent = (bare as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("cancel_alarm", intent.intentName)
        assertEquals("07:30", intent.params["time"])
        assertEquals("true", intent.params["time_ambiguous"])
    }

    @Test
    fun cancelAlarmAtAnOClockDottedOrCompactTimeRoutesWithThatTime() {
        val oClock = (router.route("cancel the 7 o'clock alarm") as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("cancel_alarm", oClock.intentName)
        assertEquals("07:00", oClock.params["time"])
        assertEquals("true", oClock.params["time_ambiguous"])

        val dotted = (router.route("cancel the 19.30 alarm") as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("19:30", dotted.params["time"])
        assertEquals(null, dotted.params["time_ambiguous"])

        val compact = (router.route("cancel the 0730 alarm") as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("07:30", compact.params["time"])
        assertEquals(null, compact.params["time_ambiguous"])

        assertFallsThrough("cancel the 7:75 alarm")
    }

    @Test
    fun pastTenseOrVetoedAlarmOrTimerCancelFallsThrough() {
        assertFallsThrough("deleted the 5 minute timer")
        assertFallsThrough("I cancelled the alarm for 7:30 pm")
        assertFallsThrough("don't cancel the alarm for 7")
    }
}
