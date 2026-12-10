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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** #2093: a geocoder miss on a near-miss NZ name asks "Did you mean …?" instead of failing, and a yes or no is handled by the chat turn. */
class GetWeatherPlaceMissOfferTest {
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
    fun `geocoder miss on a near-miss NZ name asks Did you mean and stores the offer`() = runTest {
        val offers = PlaceQuestionOffers()
        val skill = GetWeatherSkill(context, client { _ -> 200 to "[]" }, suggester, offers)

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Rupeo")))

        assertEquals(SkillResult.DirectReply("Did you mean Ruapehu?"), result)
        val question = offers.take()
        assertEquals("Ruapehu", question?.suggestedPlace)
        assertEquals("weather in Ruapehu", question?.suggestedText)
        assertTrue(question?.lookupMiss == true)
        // The miss is answered from the bundled list: no forecast is fetched before the user says yes.
        assertTrue(urls.none { it.contains("api.open-meteo.com") })
    }

    @Test
    fun `geocoder miss with no close NZ name falls through to the model and stores no offer`() = runTest {
        val offers = PlaceQuestionOffers()
        val skill = GetWeatherSkill(context, client { _ -> 200 to "[]" }, suggester, offers)

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Zzyzx")))

        // #2431: no place and no close match is a fall-through, not a weather reply.
        assertEquals(
            SkillResult.Failure(
                skillName = skill.name,
                error = weatherFailureMessage(WeatherLookupFailureReason.NAMED_LOCATION_NOT_FOUND),
                fallThroughToModel = true,
                technicalDetail = "get_weather: no place matched \"Zzyzx\"",
            ),
            result,
        )
        assertNull(offers.take())
    }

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
