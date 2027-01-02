package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import java.time.LocalDateTime

/**
 * #2938: what somebody plays and a remark about the weather are chat. `router/play_and_weather_2938.tsv` has each sentence with its route
 * before that rule and its route now: every request of #3207, its reviews and #3291, and sentences written to break the rule.
 */
class PlayAndWeatherRouteTest {

    private class Row(val kind: String, val phrase: String, val before: String, val now: String)

    private val rows = checkNotNull(javaClass.classLoader?.getResource("router/play_and_weather_2938.tsv")).readText().lines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.map { line -> line.split('\t').let { Row(it[0], it[1], it[2], it[3]) } }

    private fun of(kind: String) = rows.filter { it.kind == kind }.also { assertTrue(it.size > 30, kind) }

    private fun router(guess: QuickIntentRouter.IntentClassifier.Classification? = null) = QuickIntentRouter(
        classifier = object : QuickIntentRouter.IntentClassifier {
            override fun classify(input: String) = guess
        },
        clock = { LocalDateTime.of(2026, 12, 14, 9, 0) },
    )

    private fun name(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> result.intent.intentName
        is RouteResult.NeedsSlot -> result.intent.intentName
        is RouteResult.ClassifierMatch -> result.intent.intentName
        is RouteResult.Clauses -> result.clauses.joinToString("+") { name(it.result) }
        is RouteResult.FallThrough -> "model"
    }

    @Test
    fun `every sentence has its route`() {
        val router = router()
        assertAll(rows.map { row -> { assertEquals(row.now, name(router.route(row.phrase)), row.phrase) } })
    }

    @Test
    fun `no request lost its route`() {
        for (row in of("play_request") + of("weather_request")) assertEquals(row.before, row.now, row.phrase)
        // Beside chat the command still runs, and only the playback or the weather card is gone.
        for (row in of("beside")) {
            val kept = row.before.split('+').toMutableList()
            row.now.split('+').filter { it != "model" }.forEach { assertTrue(kept.remove(it), row.phrase) }
            assertTrue(kept.all { it == "model" || it == "play_media" || it == "get_weather" }, row.phrase)
        }
    }

    /** So neither the classifier's guess nor a call of the model is held back for a request. */
    @Test
    fun `no request is read as chat`() = assertAll(
        of("play_request").map { { assertFalse(PlayAsChat.isChat(it.phrase), it.phrase) } } +
            of("weather_request").map { { assertFalse(WeatherRemark.isRemark(it.phrase), it.phrase) } },
    )

    @Test
    fun `every remark about the weather is read as one`() =
        assertAll(of("weather_remark").map { { assertTrue(WeatherRemark.isRemark(it.phrase), it.phrase) } })

    @Test
    fun `a guess of the classifier plays nothing and shows no weather for chat`() {
        for (confidence in listOf(0.6f, 0.95f, 0.99f)) {
            fun routed(phrase: String, intent: String) = router(QuickIntentRouter.IntentClassifier.Classification(intent, confidence)).route(phrase)
            for ((phrase, intent) in listOf("my daughter plays the piano" to "play_media", "It was windy at the beach yesterday" to "get_weather")) {
                assertNull(assertInstanceOf(RouteResult.FallThrough::class.java, routed(phrase, intent)).bestGuess, phrase)
                // Another guess is not about what was said here.
                val other = routed(phrase, "set_volume")
                assertTrue(other is RouteResult.ClassifierMatch || (other as RouteResult.FallThrough).bestGuess != null, phrase)
            }
            val request = routed("put on some Queen", "play_media")
            assertTrue(request is RouteResult.ClassifierMatch || (request as RouteResult.FallThrough).bestGuess != null)
        }
    }

    @Test
    fun `curly apostrophes, capitals and spaces change nothing`() {
        for (phrase in listOf("I\u2019m learning to play the ukulele", "MY KIDS PLAY HOCKEY", "  I play   netball  ", "my daughter doesn\u2019t play netball anymore")) {
            assertTrue(PlayAsChat.isChat(phrase), phrase)
        }
        assertTrue(WeatherRemark.isRemark("It\u2019s so  windy today"))
        assertFalse(WeatherRemark.isRemark("it was windy yesterday, what\u2019s it like now"))
    }

    @Test
    fun `a long text is read fast, and a very long one is left alone`() {
        val start = System.nanoTime()
        for (part in listOf("my kids and ", "I always still ", "a lot of very ", "can't ", "the the ", "put a ", "play ", "the weather in a ", "it was so ")) {
            val text = part.repeat(1_000 / part.length - 1)
            PlayAsChat.isChat(text + "play")
            PlayAsChat.isChat("I play guitar $text")
            WeatherRemark.isRemark(text + "rain")
        }
        assertTrue(System.nanoTime() - start < 5_000_000_000L)
        assertFalse(PlayAsChat.isChat("I play netball. ".repeat(100)))
        assertFalse(WeatherRemark.isRemark("It was windy. ".repeat(100)))
    }
}
