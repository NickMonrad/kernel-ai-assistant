package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2292 on device: the regex layer of [QuickIntentRouter] for the residual phrases changed by the fix, run on the
 * Android regex engine (ICU), which the JVM unit tests do not exercise. A null classifier means every RegexMatch comes
 * from a pattern; a fall-through is asserted where the phrase must not route.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterResidualsDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertRegexRoute(input: String, expectedIntent: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(input, expectedIntent, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    private fun assertRegexParam(input: String, expectedIntent: String, key: String, value: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(input, expectedIntent, intent.intentName)
        assertEquals(input, value, intent.params[key])
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue("\"$input\" should fall through but routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    private fun assertNotRegexIntent(input: String, forbidden: String) {
        val result = router.route(input)
        assertTrue(
            "\"$input\" must not route to $forbidden: $result",
            result !is QuickIntentRouter.RouteResult.RegexMatch || result.intent.intentName != forbidden,
        )
    }

    @Test
    fun focusModeOnAndOffFollowTheVerb() {
        assertRegexRoute("deactivate focus mode", "toggle_dnd_off")
        assertRegexRoute("disable focus mode", "toggle_dnd_off")
        assertRegexRoute("turn on focus mode", "toggle_dnd_on")
        assertRegexRoute("turn off focus mode", "toggle_dnd_off")
    }

    @Test
    fun focusAsAMusicOrLightWordDoesNotToggleDnd() {
        assertNotRegexIntent("start focus music", "toggle_dnd_on")
        assertNotRegexIntent("turn on the focus light", "toggle_dnd_on")
        assertNotRegexIntent("start my focus playlist", "toggle_dnd_on")
        assertNotRegexIntent("start focusing", "toggle_dnd_on")
    }

    @Test
    fun theLightIsTheFlashlightAndThePluralLightsIsSmartHome() {
        assertRegexRoute("turn on the light", "toggle_flashlight_on")
        assertRegexRoute("turn off the light", "toggle_flashlight_off")
        assertRegexRoute("switch the light on for me", "toggle_flashlight_on")
        assertRegexRoute("turn the light on my phone", "toggle_flashlight_on")
        assertRegexRoute("turn the light off on my phone", "toggle_flashlight_off")
        assertRegexRoute("turn on the lights", "smart_home_on")
        assertRegexRoute("turn off the lights", "smart_home_off")
    }

    @Test
    fun flashNounsThatAreNotTheTorchDoNotToggleTheFlashlight() {
        assertNotRegexIntent("turn on the flash drive", "toggle_flashlight_on")
        assertNotRegexIntent("turn on flash notifications", "toggle_flashlight_on")
        assertNotRegexIntent("turn on the flashcards", "toggle_flashlight_on")
        assertNotRegexIntent("turn off the flashing lights", "toggle_flashlight_off")
    }

    @Test
    fun dndNegationAndScheduleFallThroughButPlainAndIncidentalNotWordsRoute() {
        assertFallsThrough("turn on dnd until morning")
        assertFallsThrough("turn on dnd in an hour")
        assertFallsThrough("don't turn on do not disturb")
        assertRegexRoute("turn on do not disturb, I'm not driving", "toggle_dnd_on")
        assertRegexRoute("mute my phone, I'm not available", "toggle_dnd_on")
    }

    @Test
    fun playlistAndAlbumCapturesRejectArticlesAndModifiers() {
        assertRegexRoute("start my road trip playlist", "play_media_playlist")
        assertRegexParam("start the Abbey Road album by The Beatles", "play_media_album", "album", "Abbey Road")
        assertNotRegexIntent("play the new album", "play_media_album")
        assertNotRegexIntent("start my playlist", "play_media_playlist")
    }

    @Test
    fun soundBarIsADeviceAndTheScreenDoorLightIsADevice() {
        assertRegexRoute("turn off the sound bar", "smart_home_off")
        assertRegexRoute("turn on the screen door light", "smart_home_on")
        assertRegexRoute("turn on the phone charger", "smart_home_on")
        assertRegexRoute("turn the sound off", "set_volume")
    }

    @Test
    fun switchTheTimerOffCancelsTheTimer() {
        assertRegexRoute("switch the timer off", "cancel_timer")
        assertRegexRoute("turn the timers off", "cancel_timer")
    }

    @Test
    fun stopThatAlarmRingingIsNotACancelAndCancelMyAlarmIs() {
        assertRegexRoute("cancel my alarm", "cancel_alarm")
        assertNotRegexIntent("stop that alarm ringing", "cancel_alarm")
    }

    @Test
    fun focusOrdinaryChatDoesNotToggleDnd() {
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
        ).forEach {
            assertNotRegexIntent(it, "toggle_dnd_on")
            assertNotRegexIntent(it, "toggle_dnd_off")
        }
    }

    @Test
    fun doNotDisturbAsTheDndNameIsNotANegation() {
        assertRegexRoute("turn on do not disturb and mute my phone", "toggle_dnd_on")
        assertRegexRoute("turn on do not disturb and silence notifications", "toggle_dnd_on")
        assertRegexRoute("enable do not disturb and silence everything", "toggle_dnd_on")
        assertFallsThrough("don't turn on do not disturb")
    }

    @Test
    fun theLightInARoomIsSmartHomeNotTheFlashlight() {
        assertRegexRoute("turn on the light in the kitchen", "smart_home_on")
        assertRegexRoute("turn off the light in the kitchen", "smart_home_off")
        assertNotRegexIntent("turn on the light in the kitchen", "toggle_flashlight_on")
        assertNotRegexIntent("turn off the light in the kitchen", "toggle_flashlight_off")
    }

    @Test
    fun skipTheIntroDoesNotSkipThirtySecondsOfPodcast() {
        assertNotRegexIntent("skip the intro", "podcast_skip_forward")
        assertFallsThrough("skip the intro")
    }

    @Test
    fun quietHoursOnAndOffAreDnd() {
        assertRegexRoute("turn off quiet hours", "toggle_dnd_off")
        assertRegexRoute("turn on quiet hours", "toggle_dnd_on")
        assertRegexRoute("turn on quiet hours please", "toggle_dnd_on")
    }

    @Test
    fun whenYouCanAndIfPossibleAndNotSureAreNotSchedules() {
        assertRegexRoute("turn on dnd when you can", "toggle_dnd_on")
        assertRegexRoute("not sure turn on dnd", "toggle_dnd_on")
        assertRegexRoute("turn on dnd if possible", "toggle_dnd_on")
        assertFallsThrough("turn on dnd when I get home")
    }

    @Test
    fun ringerBackOnIsDndOff() {
        assertRegexRoute("turn the ringer back on", "toggle_dnd_off")
    }

    @Test
    fun playTheWhiteAlbumKeepsTheFullTitle() {
        assertRegexParam("play the White Album", "play_media_album", "album", "White Album")
        assertRegexParam("play the White Album by The Beatles", "play_media_album", "artist", "The Beatles")
    }

    @Test
    fun torchOrFlashlightWithAPlaceStaysTheFlashlight() {
        assertRegexRoute("turn the torch on in the tent", "toggle_flashlight_on")
        assertRegexRoute("turn the flashlight on at the campsite", "toggle_flashlight_on")
        assertRegexRoute("turn the torch off in the tent", "toggle_flashlight_off")
    }

    @Test
    fun theLightInMyPhoneStaysTheFlashlight() {
        assertRegexRoute("turn on the light in my phone", "toggle_flashlight_on")
        assertRegexRoute("turn off the light at the back of my phone", "toggle_flashlight_off")
    }

    @Test
    fun theLightUpstairsIsSmartHome() {
        assertRegexParam("turn on the light upstairs", "smart_home_on", "device", "light upstairs")
        assertNotRegexIntent("light on in the kitchen", "toggle_flashlight_on")
    }

    @Test
    fun theLightInTheMorningIsNotSmartHome() {
        assertNotRegexIntent("turn on the light in the morning", "smart_home_on")
    }

    @Test
    fun whenYouCantOrCanSeeIsAScheduleNotPlainDnd() {
        assertFallsThrough("turn on dnd when you can't reach me")
        assertFallsThrough("turn on dnd when you can see I'm driving")
        assertRegexRoute("turn on dnd when you can please", "toggle_dnd_on")
    }

    @Test
    fun quietHoursScopedToAppOrPeriodFallsThrough() {
        assertFallsThrough("turn on quiet hours on whatsapp")
        assertFallsThrough("turn on quiet hours for the weekend")
    }

    @Test
    fun playTheWhiteAlbumPleaseKeepsTheTitle() {
        assertRegexParam("play the White Album please", "play_media_album", "album", "White Album")
    }

    // #2488 / #2511 on device: dictated lists route to add_to_list on the ICU engine, and never to save_memory.
    @Test
    fun dictatedListWithoutNameAsksWhichList() {
        val result = router.route("Here is my list: apples, bread, cheese, dates, eggs.")
        assertTrue("dictated list did not reach a slot question: $result", result is QuickIntentRouter.RouteResult.NeedsSlot)
        val needs = result as QuickIntentRouter.RouteResult.NeedsSlot
        assertEquals("add_to_list", needs.intent.intentName)
        assertEquals("list_name", needs.missingSlot.name)
    }

    @Test
    fun dictatedListWithNameAddsToIt() {
        assertRegexParam("here's my shopping list: milk and eggs", "add_to_list", "list_name", "shopping list")
    }

    @Test
    fun dictatedListIsNeverSavedAsMemory() {
        for (input in listOf("here is my list of reasons why I love the sea", "my list is what my dad is doing")) {
            val result = router.route(input)
            val intent = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
                ?: (result as? QuickIntentRouter.RouteResult.NeedsSlot)?.intent?.intentName
            assertTrue("\"$input\" must not call save_memory: $result", intent != "save_memory")
        }
    }

    @Test
    fun dictatedIsFormWithNameAddsToIt() {
        assertRegexParam("my shopping list is milk, eggs", "add_to_list", "list_name", "shopping list")
    }

    @Test
    fun dictatedListWithLeadInAndNoNameAsksWhichList() {
        val result = router.route("ok, so here is my list: milk, eggs")
        assertTrue("lead-in dictated list did not reach a slot question: $result", result is QuickIntentRouter.RouteResult.NeedsSlot)
        assertEquals("list_name", (result as QuickIntentRouter.RouteResult.NeedsSlot).missingSlot.name)
    }

    @Test
    fun addAppleAndEggsToListKeepsTheItemText() {
        assertRegexParam("add apples and eggs to the shopping list", "add_to_list", "item", "apples and eggs")
    }

    // #2543 on device: "remember" is a save_memory with or without "Jandal," in front; a named dictated list adds without
    // asking which list; an unnamed one asks.
    @Test
    fun rememberListSentenceIsSaveMemoryWithOrWithoutWakeWord() {
        assertRegexParam(
            "remember my packing list is passport, charger, adapter",
            "save_memory",
            "content",
            "my packing list is passport, charger, adapter",
        )
        assertRegexParam(
            "Jandal, remember my packing list is passport, charger, adapter",
            "save_memory",
            "content",
            "my packing list is passport, charger, adapter",
        )
    }

    @Test
    fun namedDictatedListWithWakeWordAddsWithoutAsking() {
        assertRegexParam("Jandal, my packing list is passport, charger, adapter", "add_to_list", "list_name", "packing list")
        assertRegexParam("my packing list is passport, charger, adapter", "add_to_list", "list_name", "packing list")
    }

    @Test
    fun unnamedDictatedListWithWakeWordStillAsksWhichList() {
        val result = router.route("Jandal, here is my list: passport, charger, adapter")
        assertTrue("unnamed dictated list did not reach a slot question: $result", result is QuickIntentRouter.RouteResult.NeedsSlot)
        assertEquals("list_name", (result as QuickIntentRouter.RouteResult.NeedsSlot).missingSlot.name)
    }

    // #2543 on device: "Hey, Jandal," is a wake lead too, and the possessive lead does not backtrack on the ICU engine.
    @Test
    fun heyCommaJandalCommaRememberIsSaveMemory() {
        assertRegexParam(
            "Hey, Jandal, remember my packing list is passport, charger, adapter",
            "save_memory",
            "content",
            "my packing list is passport, charger, adapter",
        )
        assertTrue(QuickIntentRouter.isRememberCommand("Hey, Jandal, remember x"))
    }

    // #2551 on device: the app-name lead is stripped once before every pattern, on the ICU engine. Each leaded command
    // must route to the same regex intent as the bare command, and a Jandal inside a list name must not be stripped.
    private fun regexIntentOrNull(input: String): String? =
        (router.route(input) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName

    @Test
    fun leadedCommandsRouteAsTheBareCommandDoes() {
        val commands = listOf(
            "remind me to call mum at 5pm",
            "add milk to my shopping list",
            "set a timer for 10 minutes",
            "remember my passport is in the drawer",
        )
        val leads = listOf("Jandal, ", "jandal ", "Hey Jandal, ", "Hey, Jandal, ")
        for (command in commands) {
            val bare = regexIntentOrNull(command)
            assertTrue("\"$command\" did not match a regex on device", bare != null)
            for (lead in leads) {
                assertEquals("$lead$command", bare, regexIntentOrNull("$lead$command"))
            }
        }
    }

    @Test
    fun jandalInsideAListNameIsNotStripped() {
        val result = router.route("add milk to my Jandal list")
        assertTrue("list add with Jandal in the name did not route: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertTrue(
            "Jandal was stripped from the list name: ${(result as QuickIntentRouter.RouteResult.RegexMatch).intent.params}",
            result.intent.params.values.any { it.contains("Jandal") },
        )
    }
}
