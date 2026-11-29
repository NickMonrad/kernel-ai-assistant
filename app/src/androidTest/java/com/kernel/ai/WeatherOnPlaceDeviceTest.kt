package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2230 on device: "weather on <place>" through the Android regex engine. The place class is \p{L}-based, so macron
 * places route on ICU the same way they do on the JVM. A null classifier means every RegexMatch comes from a pattern.
 */
@RunWith(AndroidJUnit4::class)
class WeatherOnPlaceDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertWeatherLocation(input: String, location: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("get_weather", intent.intentName)
        assertEquals("location for '$input'", location, intent.params["location"])
    }

    private fun assertNoPlace(input: String) {
        val result = router.route(input)
        val location = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("location")
        assertNull("'$input' must not take a day or weekend as a place (routed: $result)", location)
    }

    @Test
    fun whatsTheWeatherOnWhakatane_withMacron_routesToPlace() {
        assertWeatherLocation("What's the weather on Whakatāne", "Whakatāne")
    }

    @Test
    fun weatherOnTaupo_routesToPlace() {
        assertWeatherLocation("weather on Taupō", "Taupō")
    }

    @Test
    fun weatherInWhakatane_withMacron_stillRoutes() {
        assertWeatherLocation("weather in Whakatāne", "Whakatāne")
    }

    @Test
    fun weatherOnDaysAndWeekend_keepDayMeaning() {
        assertNoPlace("weather on Friday")
        assertNoPlace("weather on the weekend")
        assertNoPlace("weather on Monday morning")
    }

    @Test
    fun sevenDayForecastForMacronPlace_routesToPlaceWithDays() {
        // #2230 shaped yes: "7 day forecast for Rupeo" becomes "7 day forecast for Ruapehu"; the macron form routes too.
        assertWeatherLocation("7 day forecast for Whakatāne", "Whakatāne")
        val intent = (router.route("7 day forecast for Whakatāne") as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("7", intent.params["forecast_days"])
    }
}
