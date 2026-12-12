package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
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

    /** The intent of a regex match or a slot question; the reminder slot question also names add_reminder. */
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

        @Test
        fun `don't let me forget to get up keeps its old reminder route`() {
            val result = router.route("don't let me forget to get up at 7")
            assertEquals("add_reminder", routedIntentName(result))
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
