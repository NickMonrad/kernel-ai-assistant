package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2831: a space before the final punctuation (" .", " ?", " !") must not stop a route from matching or leak the
 * punctuation into a parameter. The route must be the same as the route of the phrase without the space.
 * Dictated payloads (message bodies, notes, memories) keep their words.
 */
class QuickIntentRouterSpaceBeforePunctuationTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun assertRoutes(input: String, intent: String, params: Map<String, String>) {
        val result = router.route(input)
        val matched = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent
            else -> null
        }
        assertTrue(matched != null, "expected $intent for '$input', got $result")
        assertEquals(intent, matched!!.intentName, input)
        for ((key, value) in params) assertEquals(value, matched.params[key], "$input: param $key")
        for ((key, value) in matched.params) {
            assertTrue(!Regex("""[.!?]\s*$""").containsMatchIn(value), "$input: param $key has trailing punctuation: '$value'")
        }
    }

    @ParameterizedTest
    @CsvSource(
        "convert 100 USD to NZD ?, convert_currency, amount=100|from_currency=USD|to_currency=NZD",
        "add milk to my shopping list ., add_to_list, item=milk|list_name=shopping list",
        "add milk to my shopping list !, add_to_list, item=milk|list_name=shopping list",
        "put eggs on the grocery list ., add_to_list, item=eggs|list_name=grocery list",
        "plan my meals ., start_meal_planner, none",
        "what's the weather ?, get_weather, none",
        "what's the forecast ?, get_weather, forecast_days=3",
        "call mum ., make_call, contact=mum",
        "play some music ., play_media, query=some music",
        "turn off the lights ., smart_home_off, device=lights",
        "how many days until Christmas ?, get_date_diff, target_date=Christmas|direction=until",
        "what's 3 plus 4 ., calculate_arithmetic, expression=3 plus 4",
        "remember that I love you ., save_memory, content=I love you",
        "text mum I love you ., send_sms, contact=mum|message=I love you",
        "note that the car is blue ., save_memory, content=the car is blue",
    )
    fun `a space before the final punctuation routes and leaks no punctuation`(input: String, intent: String, params: String) {
        val expected = if (params == "none") emptyMap() else params.split("|").associate { it.substringBefore("=") to it.substringAfter("=") }
        assertRoutes(input, intent, expected)
    }

    /**
     * Weather and date questions with no slot fall through in both forms on main. The space must not change that.
     */
    @ParameterizedTest
    @ValueSource(strings = ["weather tomorrow", "what's the date today"])
    fun `a space before the final punctuation falls through as the phrase without it does`(base: String) {
        val bare = router.route(base)
        val spaced = router.route("$base ?")
        assertTrue(bare is QuickIntentRouter.RouteResult.FallThrough, "baseline: $base -> $bare")
        assertTrue(spaced is QuickIntentRouter.RouteResult.FallThrough, "spaced: $base ? -> $spaced")
    }

    @ParameterizedTest
    @ValueSource(strings = ["call mum", "play some music", "turn off the lights", "convert 100 USD to NZD", "add milk to my shopping list", "what's the weather"])
    fun `the spaced and bare forms give the same intent and params`(base: String) {
        val bare = router.route(base) as? QuickIntentRouter.RouteResult.RegexMatch
        val spaced = router.route("$base .") as? QuickIntentRouter.RouteResult.RegexMatch
        assertTrue(bare != null && spaced != null, "both forms should match for '$base'")
        assertEquals(bare!!.intent.intentName, spaced!!.intent.intentName, base)
        assertEquals(bare.intent.params, spaced.intent.params, base)
    }

    /** A dictated email subject is a payload: its trailing "?" is the user's words. The body is missing, so the route asks for it. */
    @Test
    fun `a dictated email subject keeps its question mark`() {
        val raw = router.route("send an email to Sam with subject are we still on ?")
        assertTrue(raw is QuickIntentRouter.RouteResult.NeedsSlot, "expected NeedsSlot for send_email, got $raw")
        val intent = (raw as QuickIntentRouter.RouteResult.NeedsSlot).intent
        assertEquals("send_email", intent.intentName)
        assertEquals("are we still on?", intent.params["subject"])
    }
}
