package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2256 (review of #2279): route-level guards for fast-path labels that the classifier confuses.
 *
 * Each case goes through QuickIntentRouter.route(), so the regex stage runs first as in production. The classifier fake
 * returns the wrong label that the MiniLM measurement produced, so these guards hold whatever the phrase vectors do.
 */
class QuickIntentRouterFastPathAmbiguityTest {

    private class FixedClassifier(private val intentName: String?, private val confidence: Float) :
        QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            intentName?.let { QuickIntentRouter.IntentClassifier.Classification(it, confidence) }
    }

    private fun route(input: String, classifierIntent: String?, confidence: Float = 0.90f) =
        QuickIntentRouter(classifier = FixedClassifier(classifierIntent, confidence)).route(input)

    private fun assertRegexMatch(expected: String, result: QuickIntentRouter.RouteResult) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals(expected, match.intent.intentName)
    }

    private fun assertClassifierMatch(expected: String, needsConfirmation: Boolean, result: QuickIntentRouter.RouteResult) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.ClassifierMatch::class.java, result)
        assertEquals(expected, match.intent.intentName)
        assertEquals(needsConfirmation, match.needsConfirmation)
    }

    // ── Track direction: the classifier cannot tell "skip a track" from "skip back", so it must not run unconfirmed. ──

    @Test
    fun `skip back is previous track by regex even when the classifier says next`() {
        assertRegexMatch("previous_track", route("skip back", "next_track", 0.87f))
    }

    @Test
    fun `skip back a track is previous track by regex`() {
        assertRegexMatch("previous_track", route("skip back a track", "next_track", 0.87f))
    }

    @Test
    fun `skip backwards is previous track by regex`() {
        assertRegexMatch("previous_track", route("skip backwards", "next_track", 0.87f))
    }

    @Test
    fun `skip back one is previous track by regex`() {
        assertRegexMatch("previous_track", route("skip back one", "next_track", 0.87f))
    }

    @Test
    fun `skip a track that the classifier reads as previous asks for confirmation`() {
        assertClassifierMatch("previous_track", needsConfirmation = true, route("skip a track", "previous_track", 0.933f))
    }

    @Test
    fun `skip a track that the classifier reads as next still asks for confirmation`() {
        assertClassifierMatch("next_track", needsConfirmation = true, route("skip a track", "next_track", 0.872f))
    }

    @Test
    fun `skip forward a track that the classifier reads as previous asks for confirmation`() {
        assertClassifierMatch("previous_track", needsConfirmation = true, route("skip forward a track", "previous_track", 0.889f))
    }

    @Test
    fun `skip ahead a track that the classifier reads as previous asks for confirmation`() {
        assertClassifierMatch("previous_track", needsConfirmation = true, route("skip ahead a track", "previous_track", 0.889f))
    }

    @Test
    fun `play the next song is next track by regex even when the classifier says previous`() {
        assertRegexMatch("next_track", route("play the next song", "previous_track", 0.866f))
    }

    // ── Quiet mode on/off: "off" phrasings must never turn Do Not Disturb on. ──

    @Test
    fun `deactivate quiet mode is off by regex even when the classifier says on`() {
        assertRegexMatch("toggle_dnd_off", route("deactivate quiet mode", "toggle_dnd_on", 0.913f))
    }

    @Test
    fun `turn quiet mode off please is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn quiet mode off please", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `turn do not disturb off is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn do not disturb off", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `unmute my phone is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("unmute my phone", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `unmute notifications is off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("unmute notifications", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `turn quiet mode on is still on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn quiet mode on", "toggle_dnd_off", 0.90f))
    }

    @Test
    fun `verbless quiet mode off is off by regex even when the classifier says on`() {
        listOf("quiet mode off please", "quiet mode off now", "quiet mode off thanks", "quiet mode off for now").forEach {
            assertRegexMatch("toggle_dnd_off", route(it, "toggle_dnd_on", 0.876f))
        }
    }

    @Test
    fun `verbless quiet mode on and silent mode off are DND by regex`() {
        assertRegexMatch("toggle_dnd_on", route("quiet mode on", "toggle_dnd_off", 0.90f))
        assertRegexMatch("toggle_dnd_off", route("silent mode off", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `quiet and silent mode off with words before off stay off by regex`() {
        listOf(
            "turn quiet mode completely off",
            "turn quiet mode right off",
            "turn silent mode back off",
            "turn dnd fully off",
            "switch silent mode to off",
            "switch do not disturb to off",
        ).forEach { assertRegexMatch("toggle_dnd_off", route(it, "toggle_dnd_on", 0.90f)) }
    }

    @Test
    fun `unmute call wordings do not turn DND off, even when the classifier says so`() {
        listOf("unmute phone call", "unmute phone call please", "unmute phone call now").forEach {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, "toggle_dnd_off", 0.879f))
        }
        listOf("unmute my phone mic", "unmute my phone on this call", "unmute my phone's microphone").forEach {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, null))
        }
    }

    @Test
    fun `scheduled and question DND wordings are not DND by regex`() {
        listOf("do not disturb on weekends", "silent mode off at 7am", "quiet mode on or off", "do not disturb on?").forEach {
            val result = route(it, null)
            assertTrue(
                result !is QuickIntentRouter.RouteResult.RegexMatch ||
                    result.intent.intentName !in setOf("toggle_dnd_on", "toggle_dnd_off"),
                it,
            )
        }
    }

    @Test
    fun `turn silent mode all the way off is DND off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn silent mode all the way off", "toggle_dnd_on", 0.90f))
    }

    @Test
    fun `turn on quiet mode until I turn it off is DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn on quiet mode until I turn it off", "toggle_dnd_off", 0.90f))
    }

    @Test
    fun `compound requests that turn DND on and something else off stay DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn quiet mode on and the lights off", "toggle_dnd_off", 0.90f))
    }

    @Test
    fun `a compound request with a clause that cannot run falls through whole (Opus round 1, #2815)`() {
        // The TV clause cannot run, so DND on must not run alone: the whole turn goes to the model.
        val result = route("switch quiet mode on and switch the tv off", "toggle_dnd_off", 0.90f)
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "got $result")
    }

    @Test
    fun `self-corrections that end on off stay DND off by regex`() {
        listOf("turn quiet mode on, no wait, off", "put dnd on, actually off").forEach {
            assertRegexMatch("toggle_dnd_off", route(it, "toggle_dnd_on", 0.90f))
        }
    }

    @Test
    fun `plural call and mic wordings do not turn DND off, even when the classifier says so`() {
        listOf("unmute phone calls", "unmute my phone during calls").forEach {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, "toggle_dnd_off", 0.90f))
        }
    }

    @Test
    fun `classifier DND match asks for confirmation because its direction is a guess`() {
        assertClassifierMatch("toggle_dnd_on", needsConfirmation = true, route("get rid of quiet mode", "toggle_dnd_on", 0.899f))
        assertClassifierMatch("toggle_dnd_off", needsConfirmation = true, route("zebra quux frobnicate", "toggle_dnd_off", 0.95f))
    }

    // ── Flashlight: "light" alone is ambiguous with smart-home lights, so a classifier match must confirm. ──

    @Test
    fun `lights off now from the classifier as flashlight off asks for confirmation`() {
        assertClassifierMatch("toggle_flashlight_off", needsConfirmation = true, route("lights off now", "toggle_flashlight_off", 0.884f))
    }

    @Test
    fun `classifier flashlight match that names a torch still runs without confirmation`() {
        assertClassifierMatch("toggle_flashlight_on", needsConfirmation = false, route("zebra torch quux", "toggle_flashlight_on", 0.90f))
    }

    // ── #2292 residuals: each fix has a positive route case and a guard case. ──

    @Test
    fun `mute my phone mic does not turn DND on, mute my phone does`() {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("mute my phone mic", null))
        assertRegexMatch("toggle_dnd_on", route("mute my phone", null))
    }

    @Test
    fun `negated or scheduled DND wordings fall through even when the classifier says DND`() {
        listOf("don't turn on do not disturb", "turn on DND when I get home", "turn off DND at 7am", "turn on quiet mode tonight")
            .forEach { assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, "toggle_dnd_on", 0.90f)) }
        assertRegexMatch("toggle_dnd_on", route("turn on do not disturb", null))
    }

    @Test
    fun `focus mode is the DND toggle by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn on focus mode", null))
        assertRegexMatch("toggle_dnd_on", route("start focus mode", null))
        assertRegexMatch("toggle_dnd_off", route("turn off focus mode", null))
        assertRegexMatch("toggle_dnd_off", route("I want notifications back, turn off focus mode", null))
    }

    @Test
    fun `focus with the noun first keeps its direction`() {
        assertRegexMatch("toggle_dnd_off", route("turn focus off", null))
        assertRegexMatch("toggle_dnd_on", route("turn focus on", null))
    }

    @Test
    fun `silent or quiet without mode toggles DND`() {
        assertRegexMatch("toggle_dnd_off", route("turn off silent", null))
        assertRegexMatch("toggle_dnd_on", route("turn quiet on", null))
    }

    @Test
    fun `turn off quiet hours is DND off by regex`() {
        assertRegexMatch("toggle_dnd_off", route("turn off quiet hours", null))
    }

    @Test
    fun `turn on quiet hours is DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn on quiet hours", null))
    }

    @Test
    fun `ringer back on and quiet mode switch-it wordings toggle DND`() {
        assertRegexMatch("toggle_dnd_off", route("turn the ringer back on", null))
        assertRegexMatch("toggle_dnd_on", route("quiet mode, switch it on", null))
        assertRegexMatch("toggle_dnd_off", route("quiet mode, turn it off", null))
    }

    @Test
    fun `bare the light is the flashlight, the plural lights is a smart home device`() {
        assertRegexMatch("toggle_flashlight_on", route("turn on the light", null))
        assertRegexMatch("toggle_flashlight_off", route("turn off the light", null))
        assertRegexMatch("toggle_flashlight_on", route("switch the light on for me", null))
        assertRegexMatch("toggle_flashlight_on", route("turn the light on my phone", null))
        assertRegexMatch("toggle_flashlight_off", route("turn the light off on my phone", null))
        assertRegexMatch("toggle_flashlight_on", route("turn on my torch", null))
        assertRegexMatch("smart_home_on", route("turn on the lights", null))
        assertRegexMatch("smart_home_off", route("turn off the lights", null))
    }

    @Test
    fun `my light and a spoken lead-in still toggle the flashlight`() {
        assertRegexMatch("toggle_flashlight_on", route("What? Turn on the light", null))
        assertRegexMatch("toggle_flashlight_on", route("turn on my light", null))
        assertRegexMatch("toggle_flashlight_off", route("turn off my light", null))
    }

    @Test
    fun `flash used as a noun other than the torch does not toggle the flashlight`() {
        listOf("turn on the flash drive", "turn on flash notifications", "turn on the flashcards", "turn off the flashing lights")
            .forEach { assertNotRegexIntent(setOf("toggle_flashlight_on", "toggle_flashlight_off"), it) }
        assertRegexMatch("toggle_flashlight_on", route("turn on the flash", null))
    }

    @Test
    fun `phone light and phone torch toggle the flashlight`() {
        assertRegexMatch("toggle_flashlight_off", route("phone light off", null))
        assertRegexMatch("toggle_flashlight_on", route("turn on my phone torch", null))
        assertNotRegexIntent(setOf("toggle_flashlight_on", "toggle_flashlight_off"), "turn on my phone")
    }

    @Test
    fun `kill or shut off the music stops media, kill the lights stays a device`() {
        assertRegexMatch("stop_media", route("kill the music", null))
        assertRegexMatch("stop_media", route("shut the music off", null))
        assertRegexMatch("smart_home_off", route("kill the lights", null))
    }

    @Test
    fun `pause the timer is not pause media, pause the music is`() {
        assertNotRegexIntent(setOf("pause_media"), "pause the timer")
        assertRegexMatch("pause_media", route("pause the music", null))
    }

    @Test
    fun `following song and song before route to track changes by regex`() {
        assertRegexMatch("next_track", route("play the following song", null))
        assertRegexMatch("previous_track", route("play the song before", null))
        assertRegexMatch("previous_track", route("play the one before this", null))
        assertRegexMatch("previous_track", route("rewind to the song before", null))
    }

    @Test
    fun `rewind by seconds stays a podcast rewind, not a track change`() {
        assertRegexMatch("podcast_skip_back", route("rewind 30 seconds", null))
    }

    @Test
    fun `move my alarm back one hour is not a previous track, go back one song is`() {
        assertNotRegexIntent(setOf("previous_track"), "move my alarm back one hour")
        assertRegexMatch("previous_track", route("go back one song", null))
    }

    @Test
    fun `and the last one is a list follow-up not a previous track, play the last track is`() {
        assertNotRegexIntent(setOf("previous_track"), "And the last one?")
        assertNotRegexIntent(setOf("previous_track"), "And the last one")
        assertNotRegexIntent(setOf("previous_track"), "what was the last one")
        assertRegexMatch("previous_track", route("last song", null))
        assertRegexMatch("previous_track", route("last track", null))
        assertRegexMatch("previous_track", route("previous one", null))
        assertRegexMatch("previous_track", route("back one", null))
        assertRegexMatch("previous_track", route("play the last track", null))
    }

    @Test
    fun `next and previous question or list follow-ups fall through, plain skip commands still route (#2475)`() {
        val fallThrough = listOf(
            "and the next one?",
            "what's the next one",
            "the next one on the list",
            "next one on my list",
            "next one from the list",
            "and the previous one?",
            "what was the previous one",
            "previous one in the list",
            "back one page",
            "go back one step",
            "last song I added to the list",
            "what was the last song",
        )
        for (input in fallThrough) {
            assertNotRegexIntent(setOf("next_track", "previous_track"), input)
        }
    }

    @Test
    fun `classifier next_track guess on a question or list follow-up falls through (#2475)`() {
        for (input in listOf("what's the next one", "and the next one on my list")) {
            val result = route(input, "next_track", 0.95f)
            assertTrue(result !is QuickIntentRouter.RouteResult.ClassifierMatch, input)
        }
    }

    @Test
    fun `plain next and previous skip commands route to a track change (#2475)`() {
        val nextTrack = listOf("next song", "next song?", "skip", "skip the track", "skip the song?", "skip one")
        for (input in nextTrack) {
            assertEquals("next_track", (route(input, null) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName, input)
        }
        val previousTrack = listOf("previous one", "previous track", "go back one song", "back one", "last song", "last track")
        for (input in previousTrack) {
            assertEquals("previous_track", (route(input, null) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName, input)
        }
    }

    @Test
    fun `stop that alarm ringing is not a cancel, cancel my alarm is`() {
        assertNotRegexIntent(setOf("cancel_alarm"), "stop that alarm ringing")
        assertRegexMatch("cancel_alarm", route("cancel my alarm", null))
    }

    @Test
    fun `switch the timer off cancels the timer, the plural cancels all`() {
        assertRegexMatch("cancel_timer", route("switch the timer off", null))
        assertRegexParam("cancel_timer", "all", "true", "turn the timers off")
    }

    @Test
    fun `turn the sound off is a mute in either word order`() {
        assertRegexParam("set_volume", "direction", "down", "turn the sound off")
        assertRegexParam("set_volume", "direction", "down", "turn off the sound")
    }

    @Test
    fun `can you turn on the wifi, aeroplane mode and start the hotspot route to the toggles`() {
        assertRegexParam("toggle_wifi", "state", "on", "can you turn on the wifi")
        assertRegexParam("toggle_airplane_mode", "state", "on", "turn on aeroplane mode")
        assertRegexParam("toggle_hotspot", "state", "on", "start the hotspot")
    }

    @Test
    fun `start my playlist and start the named album are media, start Spotify is an app`() {
        assertRegexMatch("play_media_playlist", route("start my road trip playlist", null))
        assertRegexParam("play_media_album", "album", "Abbey Road", "start the Abbey Road album by The Beatles")
        assertNotRegexIntent(setOf("play_media_album"), "play that album")
        assertRegexMatch("open_app", route("start Spotify", null))
    }

    @Test
    fun `what's the date is a date query, not a time query`() {
        assertRegexParam("get_time", "query_type", "date", "what's the date")
    }

    @Test
    fun `deactivate and disable focus mode turn DND off, reactivate does not turn it on`() {
        assertRegexMatch("toggle_dnd_off", route("deactivate focus mode", null))
        assertRegexMatch("toggle_dnd_off", route("disable focus mode", null))
        assertNotRegexIntent(setOf("toggle_dnd_on"), "reactivate focus mode")
    }

    @Test
    fun `focus direction holds at the boundaries of the phrase`() {
        assertRegexMatch("toggle_dnd_on", route("turn on focus", null))
        assertRegexMatch("toggle_dnd_on", route("switch on focus mode please", null))
        assertRegexMatch("toggle_dnd_off", route("switch off focus mode", null))
        assertRegexMatch("toggle_dnd_off", route("turn off focus", null))
        assertNotRegexIntent(setOf("toggle_dnd_on"), "turn off focus mode")
        assertNotRegexIntent(setOf("toggle_dnd_off"), "turn on focus mode")
    }

    @Test
    fun `focus as a word in music, playlists, lights and gerunds is not the DND toggle`() {
        listOf("start focus music", "turn on focus music", "put on focus music", "start my focus playlist", "turn on the focus light", "start focusing", "turn off focus music")
            .forEach { assertNotRegexIntent(setOf("toggle_dnd_on", "toggle_dnd_off"), it) }
    }

    @Test
    fun `a negation that governs no verb keeps the DND route`() {
        assertRegexMatch("toggle_dnd_on", route("turn on do not disturb, I'm not driving", null))
        assertRegexMatch("toggle_dnd_on", route("mute my phone, I'm not available", null))
        val result = route("I don't want any interruptions", "toggle_dnd_on", 0.90f)
        assertEquals("toggle_dnd_on", assertInstanceOf(QuickIntentRouter.RouteResult.ClassifierMatch::class.java, result).intent.intentName)
    }

    @Test
    fun `a DND toggle with a schedule falls through, including the forms that run now`() {
        listOf("turn on dnd until morning", "turn on dnd in an hour", "turn on dnd in 2 hours", "turn on dnd till 9")
            .forEach { assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(it, null), it) }
    }

    @Test
    fun `turn on dnd when you can is DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn on dnd when you can", null))
    }

    @Test
    fun `not sure turn on dnd is DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("not sure turn on dnd", null))
    }

    @Test
    fun `turn on dnd if possible is DND on by regex`() {
        assertRegexMatch("toggle_dnd_on", route("turn on dnd if possible", null))
    }

    @Test
    fun `turn on and off the light in a room is smart home with the room as the device`() {
        assertRegexParam("smart_home_on", "device", "light in the kitchen", "turn on the light in the kitchen")
        assertRegexParam("smart_home_off", "device", "light in the kitchen", "turn off the light in the kitchen")
    }

    @Test
    fun `the light upstairs or outside is smart home, not the flashlight`() {
        assertRegexParam("smart_home_on", "device", "light upstairs", "turn on the light upstairs")
        assertRegexParam("smart_home_on", "device", "light outside", "turn on the light outside")
    }

    @Test
    fun `light on with a room keeps its route`() {
        assertNotRegexIntent(setOf("toggle_flashlight_on"), "light on in the kitchen")
    }

    @Test
    fun `the light in the morning is not smart home`() {
        assertNotRegexIntent(setOf("smart_home_on"), "turn on the light in the morning")
    }

    @Test
    fun `a kitchen light from my phone is smart home`() {
        assertRegexMatch("smart_home_on", route("turn on the light in the kitchen from my phone", null))
    }

    @Test
    fun `the light in a tent, car, dark or campsite stays the flashlight`() {
        listOf(
            "turn on the light in the tent", "turn on the light in the car", "turn on the light in the dark",
            "turn on the light at the campsite", "turn on the light inside the tent",
            "turn on the light in the middle of the night",
        ).forEach { assertRegexMatch("toggle_flashlight_on", route(it, null)) }
    }

    @Test
    fun `quiet hours on my phone is DND on and off`() {
        assertRegexMatch("toggle_dnd_on", route("turn on quiet hours on my phone", null))
        assertRegexMatch("toggle_dnd_off", route("turn off quiet hours on my phone", null))
    }

    @Test
    fun `polite when you can forms are not schedules`() {
        assertRegexMatch("toggle_dnd_on", route("turn on dnd when you can, please", null))
        assertRegexMatch("toggle_dnd_on", route("turn on dnd when you can thanks", null))
    }

    @Test
    fun `play the White Album with a comma before please keeps the title`() {
        assertRegexParam("play_media_album", "album", "White Album", "play the White Album, please")
        assertRegexParam("play_media_album", "artist", "The Beatles", "play the White Album by The Beatles, please")
    }

    @Test
    fun `skip the intro falls through and is not a 30 second podcast skip`() {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("skip the intro", null))
    }

    @Test
    fun `torch or flashlight with a place stays the flashlight`() {
        assertRegexMatch("toggle_flashlight_on", route("turn the torch on in the tent", null))
        assertRegexMatch("toggle_flashlight_on", route("turn the flashlight on at the campsite", null))
        assertRegexMatch("toggle_flashlight_off", route("turn the torch off in the tent", null))
    }

    @Test
    fun `the light in my phone stays the flashlight, not a smart home device`() {
        assertRegexMatch("toggle_flashlight_on", route("turn on the light in my phone", null))
        assertRegexMatch("toggle_flashlight_on", route("turn on the light at the back of my phone", null))
        assertRegexMatch("toggle_flashlight_off", route("turn off the light in my phone", null))
        assertRegexMatch("toggle_flashlight_on", route("light on in my phone", null))
    }

    @Test
    fun `when you can with more words is a schedule, not a plain DND toggle`() {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("turn on dnd when you can't reach me", null))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("turn on dnd when you can see I'm driving", null))
        assertRegexMatch("toggle_dnd_on", route("turn on dnd when you can please", null))
    }

    @Test
    fun `quiet hours scoped to an app or a period is not system DND`() {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("turn on quiet hours on whatsapp", null))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("turn off quiet hours in slack", null))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("turn on quiet hours for the weekend", null))
    }

    @Test
    fun `play the White Album captures the full title`() {
        assertRegexParam("play_media_album", "album", "White Album", "play the White Album")
    }

    @Test
    fun `play the White Album by an artist keeps the artist`() {
        assertRegexParam("play_media_album", "artist", "The Beatles", "play the White Album by The Beatles")
    }

    @Test
    fun `play the White Album please keeps the album title`() {
        assertRegexParam("play_media_album", "album", "White Album", "play the White Album please")
        assertRegexParam("play_media_album", "artist", "The Beatles", "play the White Album by The Beatles please")
    }

    @Test
    fun `playlist and album captures reject articles, modifiers and song words`() {
        listOf("start my playlist", "start the playlist", "start a playlist").forEach { assertNotRegexIntent(setOf("play_media_playlist"), it) }
        listOf("play the new album", "play the latest album", "play the same album", "play the whole album", "play the first song on the album")
            .forEach { assertNotRegexIntent(setOf("play_media_album"), it) }
    }

    @Test
    fun `sound bar is a device, the screen door light is a device, the phone and the screen as objects are not`() {
        assertRegexParam("smart_home_off", "device", "sound bar", "turn off the sound bar")
        assertRegexParam("smart_home_on", "device", "screen door light", "turn on the screen door light")
        assertRegexParam("smart_home_on", "device", "phone charger", "turn on the phone charger")
        assertNotRegexIntent(setOf("smart_home_on"), "turn on the screen")
    }

    @Test
    fun `ordinary chat about focus is not a DND toggle`() {
        listOf(
            "how do I switch focus",
            "I find it hard to switch focus",
            "I need to switch focus",
            "time to switch focus",
            "switch focus",
            "turn focus",
            "let's start focus",
            "I can't start focus",
            "it is hard to start focus",
            "I want to start focus",
        ).forEach { assertNotRegexIntent(setOf("toggle_dnd_on", "toggle_dnd_off"), it) }
    }

    @Test
    fun `explicit focus on and off phrases still toggle DND`() {
        assertRegexIntentIs("toggle_dnd_on", "turn on focus")
        assertRegexIntentIs("toggle_dnd_on", "activate focus")
        assertRegexIntentIs("toggle_dnd_on", "enable focus")
        assertRegexIntentIs("toggle_dnd_on", "turn on focus mode")
        assertRegexIntentIs("toggle_dnd_on", "start focus mode")
        assertRegexIntentIs("toggle_dnd_on", "enable focus mode")
        assertRegexIntentIs("toggle_dnd_on", "activate focus mode")
        assertRegexIntentIs("toggle_dnd_on", "put on focus mode")
        assertRegexIntentIs("toggle_dnd_off", "turn off focus")
        assertRegexIntentIs("toggle_dnd_off", "turn focus off")
        assertRegexIntentIs("toggle_dnd_off", "switch focus mode off")
        assertRegexIntentIs("toggle_dnd_off", "switch off focus mode")
        assertRegexIntentIs("toggle_dnd_off", "disable focus")
        assertRegexIntentIs("toggle_dnd_off", "disable focus mode")
        assertRegexIntentIs("toggle_dnd_off", "deactivate focus mode")
        assertRegexIntentIs("toggle_dnd_off", "I want notifications back, turn off focus mode")
    }

    @Test
    fun `start playlist phrases without a name are not playlist launches`() {
        listOf(
            "start a new playlist",
            "start making a playlist",
            "start building a playlist",
            "start creating a new playlist",
            "start my new playlist",
        ).forEach { assertNotRegexIntent(setOf("play_media_playlist"), it) }
    }

    @Test
    fun `start a workout playlist captures the name`() {
        assertRegexParam("play_media_playlist", "playlist", "workout", "start a workout playlist")
    }

    @Test
    fun `album phrases with a modifier, rest-of or photo or wedding are not album searches`() {
        listOf(
            "play Hozier's new album",
            "play Adele's latest album",
            "play Taylor Swift's new album",
            "play the rest of the album",
            "start the photo album",
            "start the wedding album",
        ).forEach { assertNotRegexIntent(setOf("play_media_album"), it) }
    }

    @Test
    fun `possessive album names split into artist and album`() {
        assertRegexParam("play_media_album", "album", "Folklore", "play Taylor Swift's Folklore album")
        assertRegexParam("play_media_album", "artist", "Taylor Swift", "play Taylor Swift's Folklore album")
    }

    @Test
    fun `do not disturb as the DND name is not a negation`() {
        assertRegexIntentIs("toggle_dnd_on", "turn on do not disturb and mute my phone")
        assertRegexIntentIs("toggle_dnd_on", "turn on do not disturb and silence notifications")
        assertRegexIntentIs("toggle_dnd_on", "enable do not disturb and silence everything")
        assertClassifierMatch("toggle_dnd_on", true, route("do not disturb and mute", "toggle_dnd_on"))
    }

    @Test
    fun `negated DND commands still fall through`() {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("don't turn on do not disturb", null))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("never mind, do not turn on dnd", null))
    }

    @Test
    fun `never mind before a DND command is not a negation`() {
        assertRegexIntentIs("toggle_dnd_on", "never mind, turn on dnd")
    }

    private fun assertRegexIntentIs(expectedIntent: String, input: String) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, route(input, null))
        assertEquals(expectedIntent, match.intent.intentName, input)
    }

    private fun assertNotRegexIntent(forbidden: Set<String>, input: String) {
        val result = route(input, null)
        assertTrue(result !is QuickIntentRouter.RouteResult.RegexMatch || result.intent.intentName !in forbidden, input)
    }

    private fun assertRegexParam(expectedIntent: String, key: String, value: String, input: String) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, route(input, null))
        assertEquals(expectedIntent, match.intent.intentName, input)
        assertEquals(value, match.intent.params[key], input)
    }
}
