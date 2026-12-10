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
 * #2431: a named place with no real place match falls through to the model (no weather reply), unless it has a close
 * NZ match, which keeps the "Did you mean" offer. Geocoder bodies are Nominatim-shaped (real `class` and `type`), since
 * the live service answers fictional names with real buildings, schools and districts. Offline or failed lookups keep
 * today's reply. OkHttp is mocked, so no request leaves the test.
 */
class GetWeatherNonPlaceFallthroughTest {
    private val context = mockk<Context>(relaxed = true)
    private val urls = CopyOnWriteArrayList<String>()
    private var now = 1_000_000_000_000L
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
        weatherClockMillis = { now }
    }

    @AfterEach
    fun tearDown() {
        weatherClockMillis = System::currentTimeMillis
        unmockkStatic(Log::class)
    }

    /** Real Nominatim shape for a Belfast building named after the series. */
    private val gameOfThronesBuilding = """[{"place_id":1,"osm_type":"way","osm_id":1,"lat":"54.5967","lon":"-5.9296",
        "class":"building","type":"yes","addresstype":"building","name":"Game of Thrones",
        "display_name":"Game of Thrones, Belfast, Northern Ireland, United Kingdom",
        "address":{"building":"Game of Thrones","city":"Belfast","country_code":"gb"}}]"""

    /** Real Nominatim shape for a Ukrainian school. */
    private val hogwartsSchool = """[{"place_id":2,"osm_type":"way","osm_id":2,"lat":"49.8397","lon":"24.0297",
        "class":"amenity","type":"school","addresstype":"amenity","name":"Hogwarts",
        "display_name":"Hogwarts, Lviv, Ukraine","address":{"amenity":"Hogwarts","city":"Lviv","country_code":"ua"}}]"""

    /** Real Nominatim shape for the Warsaw district the Mordor name resolves to. */
    private val mordorDistrict = """[{"place_id":3,"osm_type":"relation","osm_id":3,"lat":"52.1754","lon":"20.9943",
        "class":"boundary","type":"administrative","addresstype":"suburb","name":"Mordor",
        "display_name":"Mordor, Służewiec, Mokotów, Warszawa, Polska","address":{"suburb":"Mordor","city":"Warszawa","country_code":"pl"}}]"""

    private val aucklandCity = """[{"place_id":4,"osm_type":"relation","osm_id":4,"lat":"-36.8484597","lon":"174.7633315",
        "class":"boundary","type":"administrative","addresstype":"city","name":"Auckland",
        "display_name":"Auckland, New Zealand","address":{"city":"Auckland","country_code":"nz"}}]"""

    private val whakataneTown = """[{"place_id":5,"osm_type":"node","osm_id":5,"lat":"-37.9878","lon":"176.9934",
        "class":"place","type":"town","addresstype":"town","name":"Whakatāne",
        "display_name":"Whakatāne, Bay of Plenty, New Zealand","address":{"town":"Whakatāne","country_code":"nz"}}]"""

    private val parisCity = """[{"place_id":6,"osm_type":"relation","osm_id":6,"lat":"48.8588897","lon":"2.3200410",
        "class":"boundary","type":"administrative","addresstype":"city","name":"Paris",
        "display_name":"Paris, Île-de-France, France","address":{"city":"Paris","country_code":"fr"}}]"""

    /** Real Nominatim shape for Lake Taupō: lakes are class "water". */
    private val lakeTaupo = """[{"place_id":8,"osm_type":"relation","osm_id":8,"lat":"-38.8",
        "lon":"175.9","class":"water","type":"lake","addresstype":"water","name":"Taupō",
        "display_name":"Taupō, Waikato, New Zealand","address":{"water":"Taupō","country_code":"nz"}}]"""

    /** Real Nominatim shape for the Whanganui River: rivers are class "waterway". */
    private val whanganuiRiver = """[{"place_id":9,"osm_type":"relation","osm_id":9,"lat":"-39.93",
        "lon":"175.05","class":"waterway","type":"river","addresstype":"river","name":"Whanganui River",
        "display_name":"Whanganui River, New Zealand","address":{"river":"Whanganui River","country_code":"nz"}}]"""

    private val ruapehuPeak = """[{"place_id":7,"osm_type":"node","osm_id":7,"lat":"-39.2616","lon":"175.5643",
        "class":"natural","type":"peak","addresstype":"peak","name":"Ruapehu",
        "display_name":"Ruapehu, Manawatu-Wanganui, New Zealand","address":{"peak":"Ruapehu","country_code":"nz"}}]"""

    @Test
    fun `buildings and schools named like fiction fall through to the model with the place named`() = runTest {
        for ((place, body) in listOf("Game of Thrones" to gameOfThronesBuilding, "Hogwarts" to hogwartsSchool)) {
            urls.clear()
            val offers = PlaceQuestionOffers()
            val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (200 to body) else (503 to "") }, suggester, offers)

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
    fun `a Warsaw district named Mordor is a boundary and still resolves`() = runTest {
        val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (200 to mordorDistrict) else (503 to "") }, suggester, PlaceQuestionOffers())

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Mordor")))

        assertTrue(result !is SkillResult.Failure, "result=$result")
        assertTrue(urls.any { it.contains("api.open-meteo.com") })
    }

    @Test
    fun `real places keep resolving to a forecast lookup`() = runTest {
        val places = mapOf(
            "Auckland" to aucklandCity,
            "Whakatāne" to whakataneTown,
            "Paris" to parisCity,
            "Ruapehu" to ruapehuPeak,
        )
        for ((place, body) in places) {
            urls.clear()
            val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (200 to body) else (503 to "") }, suggester, PlaceQuestionOffers())

            val result = skill.execute(SkillCall(skill.name, mapOf("location" to place)))

            assertTrue(urls.any { isGeocode(it) }, "place=$place")
            assertTrue(urls.any { it.contains("api.open-meteo.com") }, "place=$place")
            assertTrue(result !is SkillResult.Failure, "place=$place result=$result")
        }
    }

    @Test
    fun `a lake and a river are real places and still get a forecast`() = runTest {
        for ((place, body) in listOf("Lake Taupō" to lakeTaupo, "Whanganui River" to whanganuiRiver)) {
            urls.clear()
            val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (200 to body) else (503 to "") }, suggester, PlaceQuestionOffers())

            val result = skill.execute(SkillCall(skill.name, mapOf("location" to place)))

            assertTrue(urls.any { it.contains("api.open-meteo.com") }, "place=$place")
            assertTrue(result !is SkillResult.Failure, "place=$place result=$result")
        }
    }

    @Test
    fun `a misspelt overseas place with no match falls through and gets no NZ offer`() = runTest {
        val offers = PlaceQuestionOffers()
        val skill = GetWeatherSkill(context, client { _ -> 200 to "[]" }, suggester, offers)

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Brisbne")))

        assertTrue(result is SkillResult.Failure && result.fallThroughToModel, "result=$result")
        assertEquals(null, offers.take())
    }

    @Test
    fun `a near miss of a real NZ place still offers did you mean`() = runTest {
        val skill = GetWeatherSkill(context, client { _ -> 200 to "[]" }, suggester, PlaceQuestionOffers())

        val result = skill.execute(SkillCall(skill.name, mapOf("location" to "Rupeo")))

        assertEquals(SkillResult.DirectReply("Did you mean Ruapehu?"), result)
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

    @Test
    fun `offline geocode gives the outage reply, is not memoised, and a later online lookup geocodes again`() = runTest {
        // #2431 offline path (unit test only; the device airplane-mode case was not run).
        var online = false
        val offlineClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                urls.add(url)
                if (!online && isGeocode(url)) throw java.io.IOException("offline")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("test")
                    .body((if (isGeocode(url)) gameOfThronesBuilding else "[]").toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val skill = GetWeatherSkill(context, offlineClient, suggester, PlaceQuestionOffers())

        val offline = skill.execute(SkillCall(skill.name, mapOf("location" to "Game of Thrones")))

        assertEquals(
            SkillResult.DirectReply(weatherFailureMessage(WeatherLookupFailureReason.GEOCODE_UNAVAILABLE)),
            offline,
        )
        val geocodesAfterOutage = urls.count { isGeocode(it) }
        online = true
        val later = skill.execute(SkillCall(skill.name, mapOf("location" to "Game of Thrones")))

        assertTrue(later is SkillResult.Failure && later.fallThroughToModel, "later=$later")
        assertTrue(urls.count { isGeocode(it) } > geocodesAfterOutage, "an outage must not be memoised as a no-match")
    }

    @Test
    fun `a repeat of a no-match place inside the window makes no second geocode`() = runTest {
        // Quick Actions or the widget runs the request, then chat runs it again: the second run must not geocode.
        val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (200 to gameOfThronesBuilding) else (503 to "") }, suggester, PlaceQuestionOffers())

        val first = skill.execute(SkillCall(skill.name, mapOf("location" to "Game of Thrones")))
        now += NOT_FOUND_REUSE_MS - 1
        val second = skill.execute(SkillCall(skill.name, mapOf("location" to "game of thrones")))

        assertEquals(1, urls.count { isGeocode(it) })
        assertTrue(first is SkillResult.Failure && first.fallThroughToModel)
        assertTrue(second is SkillResult.Failure && second.fallThroughToModel, "second=$second")
        assertEquals((first as SkillResult.Failure).error, (second as SkillResult.Failure).error)
    }

    @Test
    fun `a no-match place is geocoded again once the window has passed`() = runTest {
        val skill = GetWeatherSkill(context, client { url -> if (isGeocode(url)) (200 to "[]") else (503 to "") }, suggester, PlaceQuestionOffers())

        skill.execute(SkillCall(skill.name, mapOf("location" to "Zzyzx")))
        now += NOT_FOUND_REUSE_MS + 1
        skill.execute(SkillCall(skill.name, mapOf("location" to "Zzyzx")))

        assertEquals(2, urls.count { isGeocode(it) })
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
