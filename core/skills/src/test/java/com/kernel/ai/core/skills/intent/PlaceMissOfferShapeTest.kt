package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2230: a geocoder-miss offer keeps the shape of the request it came from, so a yes runs the same request. */
class PlaceMissOfferShapeTest {

    private val ruapehu = PlaceSuggestion("Ruapehu", 0..4)

    @Test
    fun `yes keeps a 7 day forecast request and swaps only the place`() {
        val question = lookupMissQuestion("Rupeo", ruapehu).shapedAfter("7 day forecast for Rupeo")

        assertEquals("7 day forecast for Ruapehu", question.suggestedText)
        assertEquals("7 day forecast for Rupeo", question.originalText)
        assertEquals("Did you mean Ruapehu?", question.prompt)
        assertTrue(question.lookupMiss)
    }

    @Test
    fun `the place is replaced case-insensitively and the rest of the request is kept`() {
        val question = lookupMissQuestion("Rupeo", ruapehu).shapedAfter("What's the weather like in rupeo tonight?")

        assertEquals("What's the weather like in Ruapehu tonight?", question.suggestedText)
    }

    @Test
    fun `a heard place that is not a whole word in the request is not replaced`() {
        val question = lookupMissQuestion("Rupeo", ruapehu).shapedAfter("weather in Rupeoville")

        assertEquals("weather in Ruapehu", question.suggestedText)
    }

    @Test
    fun `a question without a heard place is returned unchanged`() {
        val preRoute = PendingPlaceDidYouMean(
            originalText = "navigate to Porirwa",
            suggestedText = "navigate to Porirua",
            suggestedPlace = "Porirua",
        )

        assertEquals(preRoute, preRoute.shapedAfter("7 day forecast for Rupeo"))
    }

    @Test
    fun `a 7 day forecast for the suggested place routes to the weather skill for that place`() {
        val match = QuickIntentRouter().route("7 day forecast for Ruapehu") as QuickIntentRouter.RouteResult.RegexMatch

        assertEquals("get_weather", match.intent.intentName)
        assertEquals("Ruapehu", match.intent.params["location"])
        assertEquals("7", match.intent.params["forecast_days"])
    }

    @Test
    fun `a 7 day forecast for a macron place routes to that place`() {
        // The place class must match letters beyond ASCII; an ASCII \w class drops "ā" and falls through.
        val match = QuickIntentRouter().route("7 day forecast for Whakatāne") as QuickIntentRouter.RouteResult.RegexMatch

        assertEquals("Whakatāne", match.intent.params["location"])
    }
}
