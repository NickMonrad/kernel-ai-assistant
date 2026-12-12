package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate

/**
 * #2567 — "don't forget to remind me to …" and "don't let me forget to …" are reminders, not memories.
 * "don't forget <fact>" and "remember <fact>" stay memory writes.
 */
class QuickIntentRouterForgetReminderTest {

    private val router = QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(12, 0) })

    /** The intent of a regex match or a slot question, or null for anything else (a fall-through). */
    private fun routedIntentName(result: QuickIntentRouter.RouteResult): String? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        else -> null
    }

    private fun regexMatch(text: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(text)
        return assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "route('$text')").intent
    }

    @Nested
    @DisplayName("forgotten reminders route to add_reminder with the task and time")
    inner class ForgottenReminders {

        @Test
        fun `don't forget to remind me to call mum at 5 keeps the task and the time`() {
            val intent = regexMatch("don't forget to remind me to call mum at 5")
            assertEquals("add_reminder", intent.intentName)
            assertEquals("call mum", intent.params["item"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `please don't forget to remind me to call mum at 5 routes the same way`() {
            val intent = regexMatch("please don't forget to remind me to call mum at 5")
            assertEquals("add_reminder", intent.intentName)
            assertEquals("call mum", intent.params["item"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `don't let me forget to call mum at 5pm keeps the task and the time`() {
            val intent = regexMatch("don't let me forget to call mum at 5pm")
            assertEquals("add_reminder", intent.intentName)
            assertEquals("call mum", intent.params["item"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `remember to remind me to call mum at 5pm routes the same way`() {
            val intent = regexMatch("remember to remind me to call mum at 5pm")
            assertEquals("add_reminder", intent.intentName)
            assertEquals("call mum", intent.params["item"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `don't let me forget about lunch at 1 sets lunch at 13 00`() {
            val intent = regexMatch("don't let me forget about lunch at 1")
            assertEquals("add_reminder", intent.intentName)
            assertEquals("lunch", intent.params["item"])
            assertEquals("13:00", intent.params["time"])
        }

        @ParameterizedTest(name = "\"{0}\" with no time asks for the time")
        @ValueSource(
            strings = [
                "don't let me forget to call mum",
                "don't forget to remind me to call mum",
            ],
        )
        fun `forgotten reminder without a time asks for the time`(input: String) {
            val result = router.route(input)
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "route('$input')")
            assertEquals("add_reminder", needsSlot.intent.intentName)
            assertEquals("call mum", needsSlot.intent.params["item"])
        }

        @ParameterizedTest(name = "\"{0}\" asks for the item")
        @ValueSource(strings = ["don't forget to remind me", "remember to remind me"])
        fun `bare forgotten or remembered remind me asks for the item`(input: String) {
            val result = router.route(input)
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "route('$input')")
            assertEquals("add_reminder", needsSlot.intent.intentName)
            assertEquals("item", needsSlot.missingSlot.name)
        }

        @Test
        fun `don't forget to remind me to set a timer becomes add_reminder`() {
            assertEquals("add_reminder", routedIntentName(router.route("don't forget to remind me to set a timer")))
        }
    }

    @Nested
    @DisplayName("forgotten reminders that name a clause or a day fall through")
    inner class FallThroughs {

        @ParameterizedTest(name = "\"{0}\" falls through")
        @ValueSource(
            strings = [
                "don't forget to remind me that I have a dentist tomorrow",
                "don't forget to remind me that the bins go out tomorrow",
                "you didn't remind me to call mum",
            ],
        )
        fun `clause or day forms and a negated reminder fall through`(input: String) {
            assertEquals(null, routedIntentName(router.route(input)), "route('$input')")
        }
    }

    @Nested
    @DisplayName("a forgotten wake-up or get-up routes like the plain form")
    inner class WakeUp {

        @ParameterizedTest(name = "\"{0}\" routes like its plain form")
        @ValueSource(
            strings = [
                "get up at 7",
                "wake up at 6",
                "wake the kids up at 6",
                "getting up at 7",
            ],
        )
        fun `forgotten wake or get up matches the plain remind me to form`(task: String) {
            val forgotten = routedIntentName(router.route("don't let me forget to $task"))
            val plain = routedIntentName(router.route("remind me to $task"))
            assertEquals(plain, forgotten, "don't let me forget to $task")
        }

        @Test
        fun `don't let me forget to wake up at 6 falls through like remind me to wake up at 6`() {
            assertEquals(null, routedIntentName(router.route("don't let me forget to wake up at 6")))
        }
    }

    @Nested
    @DisplayName("a forgotten day-only reminder routes like the plain remind me to form")
    inner class DayOnly {

        @ParameterizedTest(name = "\"{0}\" routes like the plain form")
        @ValueSource(strings = ["call mum tomorrow", "lunch at 1"])
        fun `forgotten day-only or time form matches the plain remind me to form`(task: String) {
            val forgotten = routedIntentName(router.route("don't let me forget to $task"))
            val plain = routedIntentName(router.route("remind me to $task"))
            assertEquals(plain, forgotten, "don't let me forget to $task")
        }

        @Test
        fun `forgotten tomorrow reminder becomes add_reminder`() {
            assertEquals("add_reminder", routedIntentName(router.route("don't forget to remind me to call mum tomorrow")))
        }
    }

    @Nested
    @DisplayName("a forgotten alarm or timer cancel is never rewritten into a reminder")
    inner class AlarmOrTimerCancel {

        @ParameterizedTest(name = "\"{0}\" does not set an alarm or timer")
        @ValueSource(
            strings = [
                "don't let me forget to cancel the alarm for 7",
                "don't let me forget to remove the timer for 5 minutes",
                "don't let me forget to delete the alarm at 7",
                "don't let me forget to stop the timer",
                "don't let me forget to turn off the alarm",
                "don't let me forget to clear the alarm for 7",
                "don't let me forget to dismiss the alarm for 7",
            ],
        )
        fun `cancel of an alarm or timer does not create one`(input: String) {
            val name = routedIntentName(router.route(input))
            assertNotEquals("set_alarm", name, "route('$input')")
            assertNotEquals("set_timer", name, "route('$input')")
        }
    }

    @Nested
    @DisplayName("forgotten facts and plain memories still save memory")
    inner class MemoriesStay {

        @ParameterizedTest(name = "\"{0}\" saves memory")
        @ValueSource(
            strings = [
                "don't forget that I'm allergic to nuts",
                "remember that Sarah can't play on Saturdays",
                "don't forget to buy milk",
            ],
        )
        fun `forgotten or remembered fact saves memory`(input: String) {
            assertEquals("save_memory", regexMatch(input).intentName, "intent for '$input'")
        }

        @Test
        fun `don't forget my wife's birthday is 3 March saves an important date, not a reminder`() {
            assertEquals("save_important_date", regexMatch("don't forget my wife's birthday is 3 March").intentName)
        }
    }
}
