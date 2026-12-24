package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #2938: talk about past weather asks for no weather. */
class PastWeatherTest {

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "The hills behind the town were green after the rain, and the streams were running fast enough that the footbridge felt a little shaky underfoot.",
            "it rained all weekend and the kids went mad",
            "we had great weather in Nelson",
            "the wind blew the trampoline over last night",
            "Nana's roof got wet in the storm",
            "it was a sunny day when we got married",
            "the weather in Dunedin was freezing last week",
            "it rained and the wind blew all night",
        ],
    )
    fun `past weather that is only told`(text: String) = assertTrue(PastWeather.isOnlyTold(text))

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "was it raining in Taupo?",
            "how was the weather in Napier yesterday",
            "it was freezing last night, will it snow tomorrow",
            "the rain was heavy this morning, what's it like in Dunedin",
            "I was wondering about the weather",
            "it was windy yesterday and it's still windy",
            "what's the weather",
            "weather in Dunedin",
            "check the weather in Nelson, it rained there",
            "the kids had a great time at the park",
            "it rained yesterday weather for Sunday",
            "it was cold last night weather in Napier",
            "that was good weather in Nelson",
            "the weather was awful yesterday weather for Taupo",
            "we had rain last night temperature in Hamilton",
            "it was windy yesterday rain on Sunday",
            "we got home weather in Rotorua",
            "they got wet weather in Napier",
        ],
    )
    fun `anything that may ask keeps its route`(text: String) = assertFalse(PastWeather.isOnlyTold(text))
}
