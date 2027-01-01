package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3359: a greeting ended by a full stop or an exclamation mark is a lead, the same as one ended by a comma. */
class GreetingFullStopRouterTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2027, 1, 1, 9, 0) })

    private fun outcome(phrase: String): String = when (val result = router.route(phrase)) {
        is RouteResult.RegexMatch -> "run ${result.intent}"
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name} ${result.intent}"
        is RouteResult.FallThrough -> "model ${result.frame}"
        else -> result.toString()
    }

    @ParameterizedTest
    @CsvSource(
        "Good morning. Remind me to call Mum at 9, Good morning, Remind me to call Mum at 9",
        "Good morning! Set an alarm for 7am, Good morning, Set an alarm for 7am",
        "Kia ora. Remind me to call Mum at 9, Kia ora, Remind me to call Mum at 9",
        "Good night. Set an alarm for 7am, Good night, Set an alarm for 7am",
        "Good night! Set a timer for 5 minutes, Good night, Set a timer for 5 minutes",
    )
    fun `a greeting with a full stop or bang reads as the same command as with a comma`(withStop: String, greeting: String, request: String) {
        val bare = outcome(request)
        assertTrue(!bare.startsWith("model"), "baseline: $request goes to the model")
        assertEquals(bare, outcome(withStop), withStop)
        assertEquals(outcome("$greeting, $request"), outcome(withStop), withStop)
    }

    @ParameterizedTest
    @ValueSource(strings = ["Good morning.", "Good night!", "Kia ora!", "Good night", "Good morning"])
    fun `a greeting alone is unchanged`(greeting: String) {
        assertEquals("model null", outcome(greeting))
    }

    /** #3359: "Good night" with only a space after it is a device name today, so it must route as on dev. */
    @Test
    fun `good night mode on is not a greeting`() {
        assertEquals("Good night mode on", RouterLeads.strip("Good night mode on").text)
    }

    @Test
    fun `good night with a comma or Jandal before a command is a greeting`() {
        assertEquals(outcome("turn off the lights"), outcome("Good night, turn off the lights"))
        assertEquals(outcome("turn off the lights"), outcome("Good night Jandal, turn off the lights"))
    }

    @Test
    fun `good night with ordinary talk after it stays ordinary talk`() {
        assertEquals(outcome("I love you"), outcome("Good night. I love you"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Set an alarm for 7am. Make a list", "Set an alarm for 7am. Make a list.", "Can you set an alarm for 7am? Make a list",
            "Set alarm. Make a list.", "Turn off the music. Skip.",
        ],
    )
    fun `two commands or a question and a command after a greeting read as without it`(rest: String) {
        assertEquals(outcome(rest), outcome("Good morning. $rest"), rest)
        assertEquals(outcome(rest), outcome("Kia ora! $rest"), rest)
    }
}
