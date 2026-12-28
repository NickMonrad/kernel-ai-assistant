package com.kernel.ai.core.skills.natives

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.ActivityCompat
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #3249: words for "where I am" use the phone's location, and are never looked up as a place name. */
class GetWeatherOwnPlaceTest {
    private val context = mockk<Context>(relaxed = true)
    private val requests = AtomicInteger()

    @BeforeEach
    fun setUp() {
        mockkStatic(ActivityCompat::class)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { context.applicationContext } returns context
        every {
            ActivityCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        } returns PackageManager.PERMISSION_DENIED
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        unmockkStatic(ActivityCompat::class)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "my location", "My Location", "my current location", "our present location", "my exact location", "current location",
            "your location", "the user's location", "this location", "in my location", "my location right now",
            "my area", "my local area", "this area", "the area", "my town", "my city", "my suburb", "my region",
            "my neighbourhood", "my neighborhood", "my place", "home", "my home", "work", "here", "right here", "around here",
            "near here", "near me", "around me", "nearby", "outside", "where I am", "where I'm at", "where I’m at", "where I",
            "my current city", "my current area", "our present town", "my current suburb", "current town", "user location",
            "the user's current city", "my phone's location", "my phone’s current location", "device location", "town", "in town",
            "where I live", "where we live", "where we are", " near me. ",
        ],
    )
    fun `words for where I am ask for the location permission and look nothing up`(place: String) = runTest {
        val skill = GetWeatherUnifiedSkill(GetWeatherSkill(context, client()))

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to place, "day" to "tomorrow")))

        assertEquals(
            SkillResult.CapabilityRequired(CapabilityKey.WeatherCurrentLocation, "get_weather_gps", emptyMap()),
            result,
        )
        assertEquals(0, requests.get())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Wellington", "Near Mountain", "Home Hill", "Workington", "Hereford", "Outside Wellington", "Mexico City", "Area 51",
            "Cape Town", "Wellington near me", "Townsville", "Town Hill", "Current River", "my home town", "my hometown", "The Entrance", "Nearby Island",
        ],
    )
    fun `a real place name is still looked up`(place: String) = runTest {
        val skill = GetWeatherSkill(context, client())

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to place)))

        assertEquals("get_weather: no place matched \"$place\"", (result as SkillResult.Failure).technicalDetail)
        assertEquals(1, requests.get())
    }

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("[]".toResponseBody("application/json".toMediaType())).build()
        }
        .build()
}
