package com.kernel.ai.core.skills.natives

import android.content.Context
import android.util.Log
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.PlaceSlotMatcher
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #2431: a named place that no lookup finds falls through to the model (no weather reply), unless the place
 * has a close NZ match, which keeps the "Did you mean" offer. Offline or failed lookups keep today's reply.
 * The geocoder is a mocked OkHttp interceptor, so no request leaves the test.
 */
class GetWeatherNonPlaceFallthroughTest {
    private val context = mockk<Context>(relaxed = true)
    private val urls = CopyOnWriteArrayList<String>()
    private val suggester = PlaceDidYouMeanSuggester {
        PlaceSlotMatcher(
            assetLines("nz_places.txt"),
            assetLines("competitor_places.txt"),
            assetLines("linz_localities.txt"),
        )
    }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { context.applicationContext } returns context
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `non-places fall through to the model with the place named`() = runTest {
        for (place in listOf("Game of Thrones", "Hogwarts", "Mordor")) {
            urls.clear()
            val offers = PlaceQuestionOffers()
            val skill = GetWeatherSkill(context, client { _ -> 200 to "[]" }, suggester, offers)

            val result = skill.execute(SkillCall(skill.name, mapOf("location" to place)))

            assertEquals(
                SkillResult.Failure(
                    skillName = skill.name,
                    error = weatherFailureMessage(WeatherLookupFailureReason.NAMED_LOCATION_NOT_FOUND),
                    fallThroughToModel = true,
                    technicalDetail = "get_weather: no place matched \"$place\"",
                ),
                result,
                "place=$place",
            )
            assertEquals(null, offers.take(), "place=$place")
            assertTrue(urls.none { it.contains("api.open-meteo.com") }, "place=$place")
        }
    }

    @Test
    fun `a near miss of a real NZ place still offers did you mean`() = runTest {
        val skill = GetWeatherSkill(context, client { _ -> 200 to "[]" }, suggester, PlaceQuestionOffers())

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Rupeo")))

        assertEquals(SkillResult.DirectReply("Did you mean Ruapehu?"), result)
    }

    @Test
    fun `real places route to a forecast lookup, not a fall-through`() = runTest {
        val places = mapOf(
            "Auckland" to """[{"lat":"-36.85","lon":"174.76","importance":0.71,"address":{"country_code":"nz"}}]""",
            "Whakatāne" to """[{"lat":"-37.99","lon":"176.99","importance":0.45,"address":{"country_code":"nz"}}]""",
            "Paris" to """[{"lat":"48.86","lon":"2.35","importance":0.9,"address":{"country_code":"fr"}}]""",
        )
        for ((place, geocodeJson) in places) {
            urls.clear()
            val skill = GetWeatherSkill(
                context,
                client { url -> if (isGeocode(url)) (200 to geocodeJson) else (503 to "") },
                suggester,
                PlaceQuestionOffers(),
            )

            val result = skill.execute(SkillCall(skill.name, mapOf("location" to place)))

            assertTrue(urls.any { isGeocode(it) }, "place=$place")
            assertTrue(urls.any { it.contains("api.open-meteo.com") }, "place=$place")
            assertTrue(result !is SkillResult.Failure, "place=$place result=$result")
        }
    }

    @Test
    fun `an unavailable geocoder keeps the outage reply and does not fall through`() = runTest {
        val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (503 to "") else (200 to "[]") }, suggester, PlaceQuestionOffers())

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Game of Thrones")))

        assertEquals(
            SkillResult.DirectReply(weatherFailureMessage(WeatherLookupFailureReason.GEOCODE_UNAVAILABLE)),
            result,
        )
    }

    private fun isGeocode(url: String): Boolean =
        url.startsWith("https://nominatim.openstreetmap.org/search?") && !url.contains("lat=") && !url.contains("lon=")

    private fun assetLines(name: String): List<String> =
        File("src/main/assets/place_dym/$name").readLines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun client(respond: (String) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                urls.add(url)
                val (status, body) = respond(url)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("test")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
}
