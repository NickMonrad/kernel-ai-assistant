package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/** #3408: "and call it rice" names the timer, the alarm or the list, and is no phone call. */
class CallItNameRouterTest {

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> (listOf(result.intent.intentName) + SHOWN.mapNotNull { result.intent.params[it] }).joinToString(" ")
        is RouteResult.NeedsSlot -> (listOf("ask ${result.missingSlot.name} ${result.intent.intentName}") + SHOWN.mapNotNull { result.intent.params[it] }).joinToString(" ")
        is RouteResult.Clauses -> (result.clauses.map { show(it.result) } + result.skipped.map { "[$it]" }).joinToString(" + ")
        is RouteResult.FallThrough -> result.frame?.let { "refused" } ?: "model"
        else -> "$result"
    }

    private fun check(phrase: String, expected: String) {
        for (now in listOf(LocalDateTime.of(2027, 1, 7, 9, 0), LocalDateTime.of(2027, 1, 7, 4, 7), LocalDateTime.of(2027, 1, 7, 23, 59))) {
            val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })
            assertEquals(expected, show(router.route(phrase)), "$phrase at $now")
        }
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set a 20 minute timer and call it rice|set_timer 1200 rice",
            "set a timer for 20 minutes and call it rice|set_timer 1200 rice",
            "set a 20 minute timer and name it rice|set_timer 1200 rice",
            "Set a timer for 20 minutes. Call it rice.|set_timer 1200 rice",
            "can you set a 20 minute timer and call it rice please|set_timer 1200 rice",
            "set a 20 minute timer and call the timer fried rice|set_timer 1200 fried rice",
            "set a timer and call it rice for 20 minutes|set_timer 1200 rice",
            "set a 10 minute timer and call it Nan's scones|set_timer 600 Nan's scones",
            "set an alarm for 7am and call it gym|set_alarm 7:00 gym",
            "set an alarm for 7am tomorrow and name it work|set_alarm tomorrow 7:00 work",
            "make a list and call it camping|create_list camping",
            "set a timer and call it rice|ask duration_seconds set_timer rice",
            "set a timer called rice|ask duration_seconds set_timer rice",
            "set a 20 minute timer and call it rice and turn on the torch|set_timer 1200 rice + toggle_flashlight_on",
            "set a 5 minute timer and call it eggs, and set a timer for 10 minutes and call it toast|set_timer 300 eggs + set_timer 600 toast",
        ],
    )
    fun `the name is a name`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set a 20 minute timer and call it off|model",
            "set a 20 minute timer and call it a day|model",
            "set an alarm for 7am and call it off|model",
            "set a 20 minute timer and call it after Mum|model",
            "set a 20 minute timer and name it after Mum|set_timer 1200",
            "Remind me to check the rice at 5pm. Call it dinner.|model",
        ],
    )
    fun `what is no name is no call either`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set a timer for 20 minutes and call Mum|set_timer 1200 + make_call Mum",
            "set a timer for 20 minutes and call Aroha|set_timer 1200 + make_call Aroha",
            "set a timer for 20 minutes and call IT support|set_timer 1200 + make_call IT support",
            "set a timer for 20 minutes and call it support|set_timer 1200 + make_call it support",
            "set a timer for 20 minutes and call the alarm company|set_timer 1200 + make_call the alarm company",
            "set a 20 minute timer and call it rice and call Mum|set_timer 1200 rice + make_call Mum",
        ],
    )
    fun `a call to somebody is still made`(phrase: String, expected: String) = check(phrase, expected)

    private companion object {
        val SHOWN = listOf("day", "time", "duration_seconds", "label", "list_name", "contact")
    }
}
