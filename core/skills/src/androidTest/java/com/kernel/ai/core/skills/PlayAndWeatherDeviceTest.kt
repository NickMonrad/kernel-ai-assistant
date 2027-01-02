package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** #2938 on device: every pattern of [PlayAsChat] and [WeatherRemark] compiled and run on the Android regex engine (ICU), see #1968. */
@RunWith(AndroidJUnit4::class)
class PlayAndWeatherDeviceTest {

    private val chat = listOf(
        "I play netball on Tuesdays", "my daughter plays the piano", "we used to play chess", "my kids play the drums", "my wife and I play tennis",
        "my wh\u0101nau play cards every Christmas", "Sarah will play netball on Saturday", "Tom and Ella play netball", "do you play chess", "I want to play golf tomorrow",
        "I\u2019m learning to play the ukulele", "I've been playing guitar for ten years", "can my son play rugby with a sore knee", "I play the guitar\u2026",
        "Is it worth learning a second instrument if you already play the guitar well, or would it be better to go deeper with the first one.",
    )
    private val remarks = listOf(
        "The hills were green after the rain", "It was windy at the beach yesterday", "we had great weather in Nelson", "it was 30\u00b0 yesterday", "it\u2019s so windy today",
        "the weather in \u014ctaki was freezing last week", "lovely weather today", "my knee hurts when it rains", "It was windy. We went home early and had soup.",
        "the storm knocked out our power",
    )
    private val requests = mapOf(
        "dinner's ready play something chill" to "play_media", "I want to play some jazz" to "play_media", "can we play Crowded House" to "play_media",
        "I play this every morning, play Dave Dobbyn" to "play_media", "play the piano playlist" to "play_media_playlist", "play guitar music" to "play_media",
        "play a game of trivia" to "play_media", "I miss my kids play the piano" to "play_media", "can you play piano for me" to "play_media",
        "can we play Touch" to "play_media", "my wife wants to play Piano in the Dark" to "play_media", "my dad wants to play Games Without Frontiers by Peter Gabriel" to "play_media",
        "what's the weather" to "get_weather", "it rained yesterday weather for Sunday" to "get_weather", "weather in Nelson" to "get_weather",
    )

    @Test
    fun everyPatternCompilesAndRuns() {
        // Reading the lists initialises the objects, which compile them all.
        val patterns = PlayAsChat.PATTERNS + WeatherRemark.PATTERNS
        assertTrue(patterns.size >= 16)
        for (pattern in patterns) for (text in chat + remarks + requests.keys) pattern.findAll(text).count()
    }

    @Test
    fun chatGoesToTheModel() {
        val router = QuickIntentRouter()
        for (text in chat) assertTrue(text, PlayAsChat.isChat(text))
        for (text in remarks) assertTrue(text, WeatherRemark.isRemark(text))
        for (text in chat + remarks) assertTrue(text, router.route(text) is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun aRemarkWithMoreInItIsNoRemark() {
        for (text in listOf(
            "it's been raining all week any chance of sun on Saturday", "it's so windy today is Saturday any better", "it's raining in Nelson is Blenheim dry", "it's freezing here, Saturday in Queenstown",
            "the weather was wrong I said Napier", "it's raining, and Nelson", "it\u2019s raining, we\u2019re going to Taup\u014d on Friday",
        )) assertFalse(text, WeatherRemark.isRemark(text))
    }

    @Test
    fun requestsKeepTheirRoute() {
        val router = QuickIntentRouter()
        for ((text, intent) in requests) {
            assertFalse(text, PlayAsChat.isChat(text) || WeatherRemark.isRemark(text))
            assertEquals(text, intent, (router.route(text) as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
        }
    }
}
