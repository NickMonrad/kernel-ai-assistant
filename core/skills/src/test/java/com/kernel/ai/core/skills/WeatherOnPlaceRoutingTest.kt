package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * #2230: "weather on <place>" routes to get_weather, but "on" before a day keeps its day meaning.
 *
 * The place class is written as \p{L}/\p{M}/\p{Nd} so macrons match identically on Android's ICU engine
 * and on the JVM, where \w is ASCII-only. The macron cases below fail on the JVM if the class is \w.
 */
class WeatherOnPlaceRoutingTest {

    private val router = QuickIntentRouter()

    @ParameterizedTest(name = "\"{0}\" -> location \"{1}\"")
    @CsvSource(
        "What's the weather on Whakatāne, Whakatāne",
        "what's the weather on Whakatane, Whakatane",
        "How's the weather on Taupō, Taupō",
        "weather on Ruapehu, Ruapehu",
        "weather forecast on Hāwera, Hāwera",
        // Regression: the same place with "in" must keep routing, including macrons.
        "weather in Whakatāne, Whakatāne",
        "What's the weather in Pūkekohe, Pūkekohe",
    )
    fun `place after on or in routes to get_weather with that location`(input: String, location: String) {
        val result = router.route(input)
        assertTrue(result is QuickIntentRouter.RouteResult.RegexMatch, "\"$input\" did not match a regex: $result")
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("get_weather", intent.intentName, "intent for '$input'")
        assertEquals(location, intent.params["location"], "location for '$input'")
    }

    @ParameterizedTest(name = "\"{0}\" keeps its day meaning, no place")
    @CsvSource(
        "weather on Friday",
        "what's the weather on Friday",
        "weather on the weekend",
        "what's the weather on the weekend",
        "weather on Monday morning",
        "forecast on Saturday",
        "weather on tomorrow",
        "weather on the 5th",
    )
    fun `on before a day or weekend never becomes a place`(input: String) {
        val result = router.route(input)
        val location = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("location")
        assertEquals(null, location, "'$input' must not take a day or weekend as a place (routed: $result)")
    }
}
