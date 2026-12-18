package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2582 — a remind-me whose task is a stop, cancel, clear, dismiss, delete or switch-off of an alarm or timer is a
 * reminder about that task. It never routes to set_alarm, set_timer, cancel_alarm or cancel_timer. The regex layer
 * falls through to the model. Also covers the #2584 follow-ups: the "I'd like" veto and "what I said about" as explicit
 * memory phrasing.
 *
 * The router is built without a classifier, so a RegexMatch or NeedsSlot proves the pattern decided the route.
 */
class QuickIntentRouterRemindCancelTest {

    private val router = QuickIntentRouter()

    private fun routedIntent(input: String): String? = routedIntent(router, input)

    @ParameterizedTest(name = "[{index}] \"{0}\" never runs an alarm or timer command")
    @ValueSource(
        strings = [
            "remind me to cancel the alarm for 7",
            "remind me to delete the alarm for 7",
            "remind me to stop the alarm at 7",
            "remind me to clear the alarm",
            "remind me to dismiss the alarm",
            "remind me to remove the alarm for 7 tomorrow",
            "remind me to turn off the alarm at 6 tomorrow",
            "remind me to switch off the timer",
            "remind me to stop the timer",
            "remind me to cancel my timer",
            "remember to remind me to stop the timer",
            "don't forget to remind me to cancel the alarm for 7",
            "Don’t forget to remind me to cancel the alarm for 7",
            "can you remind me to switch off the timer",
            "Remind me to turn off the alarm",
        ],
    )
    fun remindWithAStopTaskNeverRunsAnAlarmOrTimerCommand(input: String) {
        // Every classifier answer is tried: a remind-cancel never reaches the classifier, so none of them can win.
        listOf(null, "set_alarm", "cancel_alarm", "cancel_timer", "set_timer").forEach { answer ->
            val withClassifier = QuickIntentRouter(classifier = answer?.let(::classifierReturning))
            val routed = routedIntent(withClassifier, input)
            assertFalse(routed in ALARM_OR_TIMER_COMMANDS, "\"$input\" with $answer routed to $routed")
            assertTrue(
                routed == null || routed == "add_reminder",
                "\"$input\" with $answer must fall through or make a reminder, was $routed",
            )
        }
    }

    private fun classifierReturning(intentName: String) = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, 0.95f)
    }

    private fun routedIntent(router: QuickIntentRouter, input: String): String? =
        when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    /**
     * #2694: "remind us", "later" and "in N minutes" are remind heads now. Their stop tasks are reminders about the task
     * (later asks when, the relative time sets the reminder), never an alarm or timer command under any classifier answer.
     */
    @Test
    fun relativeAndUsRemindStopTasksAreRemindersNeverAlarmOrTimerCommands() {
        listOf(
            "remind me later to cancel the alarm",
            "remind us to stop the timer",
            "remind me in 5 minutes to turn off the oven timer",
        ).forEach { input ->
            listOf(null, "set_alarm", "cancel_alarm", "cancel_timer", "set_timer").forEach { answer ->
                val withClassifier = QuickIntentRouter(classifier = answer?.let(::classifierReturning))
                assertEquals("add_reminder", routedIntent(withClassifier, input), "\"$input\" with $answer")
            }
        }
    }

    @Test
    fun genuineAlarmAndTimerCommandsStillRoute() {
        assertEquals("cancel_alarm", routedIntent("cancel the alarm for 7"))
        assertEquals("cancel_timer", routedIntent("stop the timer"))
        assertEquals("set_alarm", routedIntent("set an alarm for 7"))
    }

    @Test
    fun remindWithAFutureTaskStillMakesAReminderOrAlarm() {
        assertEquals("add_reminder", routedIntent("remind me at 7 to call mum"))
    }

    @Test
    fun iWouldLikeWithoutASpaceIsAFirstPersonRequestNotAMemory() {
        listOf(
            "forget that I'd like a timer for 5 minutes",
            "forget that I’d like a timer for 5 minutes",
            "forget that I would like a timer for 5 minutes",
        ).forEach { input ->
            val routed = routedIntent(input)
            assertFalse(routed == "forget_memory", "\"$input\" must not route to forget_memory, was $routed")
        }
    }

    @Test
    fun forgetWhatISaidAboutTheTimerIsExplicitMemory() {
        val result = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("forget what I said about the timer"),
        )
        assertEquals("forget_memory", result.intent.intentName)
        assertEquals("the timer", result.intent.params["query"])
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never runs an alarm or timer command")
    @ValueSource(
        strings = [
            "remember to turn off the alarm at 8",
            "set a reminder to stop the timer",
            "remember to remove the alarm at 7",
            "remember to stop the timer",
            "remember to cancel the alarm for 7",
            "remember to turn off the timer",
            "remember that I need to stop the timer at 5",
            "remember that I’m going to stop the timer at 5",
            "Remember that I need to switch off the alarm at 6",
            "set a reminder for 5pm to cancel the alarm",
            "set a reminder at 5pm to stop the timer",
            "please remember to switch off my timer",
            "remember to buy milk, and stop the timer",
            "remember to buy milk and stop the timer",
            "remember to switch the timer off",
            "set me a reminder to cancel the alarm for 7",
            "set reminder to cancel the alarm for 7",
            "add a reminder to stop the timer",
            "could you set a reminder to turn off the alarm at 8",
            "remember to stop the band practice timer",
        ],
    )
    fun rememberAndReminderLeadsWithAStopTaskNeverRunAnAlarmOrTimerCommand(input: String) {
        listOf(null, "set_alarm", "cancel_alarm", "cancel_timer", "set_timer").forEach { answer ->
            val withClassifier = QuickIntentRouter(classifier = answer?.let(::classifierReturning))
            val routed = routedIntent(withClassifier, input)
            assertFalse(routed in ALARM_OR_TIMER_COMMANDS, "\"$input\" with $answer routed to $routed")
        }
    }

    @Test
    fun setAReminderToStopAnAlarmFallsThroughOrMakesAReminder() {
        listOf(null, "set_alarm", "cancel_alarm", "cancel_timer", "set_timer").forEach { answer ->
            val withClassifier = QuickIntentRouter(classifier = answer?.let(::classifierReturning))
            val routed = routedIntent(withClassifier, "set a reminder to dismiss the alarm at 8")
            assertTrue(routed == null || routed == "add_reminder", "with $answer routed to $routed")
        }
    }

    @Test
    fun rememberToStopTheTimerIsATodoItemAndNeverRuns() {
        assertEquals("add_to_list", routedIntent("remember to stop the timer"))
        assertEquals("save_memory", routedIntent("remember that I need to stop the timer at 5"))
        assertEquals("save_memory", routedIntent("remember that I’m going to stop the timer at 5"))
    }

    @Test
    fun aStopAfterACommaOrAndIsNotAStopOfTheRememberedTask() {
        // ADR 0023 PR a2.2: a remember payload joined to a command is split; the command is its own clause.
        // Owner ruling D1 (joined requests do both): the stop is its own clause, the remembered task stays a memory.
        assertEquals(listOf("add_to_list", "cancel_timer"), clauseIntents(router.route("remember to buy milk, and stop the timer")))
        assertEquals(listOf("add_to_list", "cancel_timer"), clauseIntents(router.route("remember to buy milk and stop the timer")))
    }

    @Test
    fun aRememberToWithAnAndCommandFallsThroughAndNoTimerRuns() {
        // Owner ruling D1: a bare "and" ends the remember payload. The joined input is not routed as a set_timer here: it
        // falls through (null), so no timer runs from this turn.
        val routed = routedIntent("remember to clear the table and set a timer for 10 minutes")
        assertEquals(null, routed, "the timer must not run from a remember frame, was $routed")
    }

    @Test
    fun aTimerSetAfterACommaOrSemicolonIsStillASetTimer() {
        // A comma after a remember payload that is not a command keeps main's routing (ADR 0023 PR a2.2).
        // "remember to clear the table" is not a command, so the request keeps main's routing (no joined clauses).
        assertEquals(null, routedIntent("remember to clear the table, set a timer for 10 minutes"))
        // A semicolon is a strong separator (ADR step 2): the timer is its own clause, after the list add (ADR 0023 PR a2.2).
        assertEquals("set_timer", clauseIntents(router.route("remember to clear the table; set a timer for 10 minutes")).last())
    }

    @Test
    fun politePrefixOnASetReminderStillFallsThroughOrMakesAReminder() {
        val routed = routedIntent("could you set a reminder to switch off the alarm at 8")
        assertTrue(routed == null || routed == "add_reminder", "was $routed")
    }

    @Test
    fun aBandPracticeTimerNameIsATodoItemNotCancelled() {
        assertEquals("add_to_list", routedIntent("remember to stop the band practice timer"))
    }

    @Test
    fun genuineAlarmCommandsWithReminderLeadsOutsideTheStopTaskStillRoute() {
        assertEquals("add_reminder", routedIntent("set a reminder for 7 tonight to buy milk"))
        assertEquals("cancel_alarm", routedIntent("cancel the alarm for 7"))
        assertEquals("set_alarm", routedIntent("set an alarm for 7"))
    }

    private companion object {
        val ALARM_OR_TIMER_COMMANDS = setOf("set_alarm", "cancel_alarm", "cancel_timer", "cancel_timer_named", "set_timer")
    }
}
