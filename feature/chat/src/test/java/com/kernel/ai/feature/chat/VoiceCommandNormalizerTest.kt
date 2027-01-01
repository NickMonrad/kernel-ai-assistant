package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2762: the shared voice normaliser and the Chat voice routing seam. The real router is used throughout. */
class VoiceCommandNormalizerTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    @Test
    fun `number words become digits`() {
        assertEquals("what is the square root of 21", VoiceCommandNormalizer.normalize("what is the square root of twenty one"))
    }

    @Test
    fun `list ellipsis gets its verb and list name`() {
        assertEquals("add milk to shopping list", VoiceCommandNormalizer.normalize("milk to shopping list"))
    }

    @Test
    fun `normaliser reports each change to the log callback`() {
        val logged = mutableListOf<String>()
        VoiceCommandNormalizer.normalize("what is the square root of twenty one") { logged += it }
        // The log carries lengths only, never the spoken words (#3093).
        assertEquals(listOf("normalized voice command (len=37) -> len=29"), logged)
    }

    @Test
    fun `chat voice square root routes calculate_arithmetic with sqrt`() {
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, "what is the square root of twenty one")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("calculate_arithmetic", match.intent.intentName)
        assertEquals("sqrt(21)", match.intent.params["expression"])
    }

    @Test
    fun `typed square root is unchanged and still falls through`() {
        // Typed Chat input routes the raw text with the plain router, as before #2762.
        val typed = router.route("what is the square root of twenty one")
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, typed)
    }

    @Test
    fun `chat voice SMS body keeps the spoken words`() {
        val spoken = "text Sam saying I'll be there in twenty minutes"
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, spoken)
        assertEquals(router.route(spoken), result)
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("send_sms", match.intent.intentName)
        assertEquals("I'll be there in twenty minutes", match.intent.params["message"])
    }

    @Test
    fun `chat voice list item keeps the spoken words`() {
        // Normalising would make the item "20 eggs". A list item is a dictated payload, so the raw route is used.
        val spoken = "add twenty eggs to my shopping list"
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, spoken)
        assertEquals(router.route(spoken), result)
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("add_to_list", match.intent.intentName)
        assertEquals("twenty eggs", match.intent.params["item"])
    }

    @Test
    fun `a voice fall-through with normalised text that routes nowhere stays raw`() {
        // "tell me about twenty eggs" normalises to "tell me about 20 eggs", which still falls through. The model gets the raw words.
        val spoken = "tell me about twenty eggs"
        assertEquals(router.route(spoken), VoiceCommandNormalizer.routeVoiceTranscript(router, spoken))
    }

    @Test
    fun `voice routing never returns a normalised payload from the router`() {
        val spoken = "remember that twenty dollars is my budget"
        val result = VoiceCommandNormalizer.routeVoiceTranscript(router, spoken)
        assertTrue(result == router.route(spoken)) { "payload route must equal the raw route: $result" }
    }

    /** #2762 review: a normalised route must never run a timer, alarm or DND action from a misheard or question transcript. */
    private fun assertRoutesAsRaw(spoken: String) {
        assertEquals(router.route(spoken), VoiceCommandNormalizer.routeVoiceTranscript(router, spoken), spoken)
    }

    @Test
    fun `misheard timer label keeps its words`() = assertRoutesAsRaw("sarah a timer for ten minutes called twenty one pilots")

    @Test
    fun `misheard timer label with the three bears keeps its words`() =
        assertRoutesAsRaw("sit a timer for five minutes called the three bears")

    @Test
    fun `misheard alarm phrase with a time keeps its words`() = assertRoutesAsRaw("set a twenty five minute time called two eggs")

    @Test
    fun `question about a timer does not set one`() = assertRoutesAsRaw("is a twenty minute timer enough for rice")

    @Test
    fun `how long question about a timer does not set one`() = assertRoutesAsRaw("how long is a forty five minute timer")

    @Test
    fun `why question about a timer does not set one`() = assertRoutesAsRaw("why is a forty five minute timer too long")

    @Test
    fun `misheard cancel of a song title does not cancel a timer`() = assertRoutesAsRaw("cancel the time of my life song")

    @Test
    fun `what-is question about a timer does not list timers`() = assertRoutesAsRaw("what is a forty five minute timer")

    @Test
    fun `what's-a question about a timer song does not set one`() = assertRoutesAsRaw("what's a good twenty minute timer song")

    @Test
    fun `weather place with a number word keeps its words`() = assertRoutesAsRaw("weather in one tree hill")

    @Test
    fun `place name that contains a number word keeps its words`() = assertRoutesAsRaw("what's the weather in Twentyman")

    @Test
    fun `street name with number words keeps its words`() = assertRoutesAsRaw("weather on twenty first street")

    // #2772: grocery homophones on a voice list add. Quick Actions normalises then routes; Chat routes the raw transcript.

    private fun intentOf(result: QuickIntentRouter.RouteResult): QuickIntentRouter.MatchedIntent = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent
        is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent
        else -> throw AssertionError("expected an intent, got $result")
    }

    /** Params an Actions voice command executes with: normalised text, then the homophone fix (#2772). */
    private fun quickActionsVoiceParams(spoken: String): Map<String, String> {
        val intent = intentOf(router.route(VoiceCommandNormalizer.normalize(spoken)))
        return VoiceCommandNormalizer.groceryListParams(intent.intentName, intent.params, voice = true)
    }

    /** Params a Chat voice command executes with: raw transcript routing, then the homophone fix (#2772). */
    private fun chatVoiceParams(spoken: String): Map<String, String> {
        val intent = intentOf(VoiceCommandNormalizer.routeVoiceTranscript(router, spoken))
        return VoiceCommandNormalizer.groceryListParams(intent.intentName, intent.params, voice = true)
    }

    private fun assertFlourOnBothScreens(spoken: String, expectedItem: String) {
        assertEquals(expectedItem, quickActionsVoiceParams(spoken)["item"], "Quick Actions: $spoken")
        assertEquals(expectedItem, chatVoiceParams(spoken)["item"], "Chat: $spoken")
    }

    @Test
    fun `voice flower on the shopping list stores flour`() =
        assertFlourOnBothScreens("add flower to the shopping list", "flour")

    @Test
    fun `voice plain flower on the shopping list stores plain flour`() =
        assertFlourOnBothScreens("put plain flower on my shopping list", "plain flour")

    @Test
    fun `voice self raising flower in a multi-item add fixes only the flower item`() {
        val spoken = "add self raising flower and sugar to the shopping list"
        val items = quickActionsVoiceParams(spoken)["items"] ?: quickActionsVoiceParams(spoken)["item"]
        assertTrue(items!!.contains("self raising flour")) { "Quick Actions items: $items" }
        assertTrue(items.contains("sugar")) { "Quick Actions items: $items" }
        assertFalse(items.contains("flower")) { "Quick Actions items: $items" }
        val chatItems = chatVoiceParams(spoken)["items"] ?: chatVoiceParams(spoken)["item"]
        assertTrue(chatItems!!.contains("self raising flour")) { "Chat items: $chatItems" }
    }

    @Test
    fun `voice a bag of flower stores a bag of flour`() =
        assertFlourOnBothScreens("add a bag of flower to the shopping list", "a bag of flour")

    @Test
    fun `voice flowers on the shopping list stays flowers`() =
        assertFlourOnBothScreens("add flowers to the shopping list", "flowers")

    @Test
    fun `voice flower on the garden list stays flower`() {
        assertEquals("flower", quickActionsVoiceParams("add flower to the garden list")["item"])
        assertEquals("flower", chatVoiceParams("add flower to the garden list")["item"])
    }

    @Test
    fun `typed flower is never changed`() {
        val intent = intentOf(router.route("add flower to the shopping list"))
        assertEquals("flower", VoiceCommandNormalizer.groceryListParams(intent.intentName, intent.params, voice = false)["item"])
    }

    @Test
    fun `voice salary on the shopping list stores celery`() =
        assertFlourOnBothScreens("add salary to the shopping list", "celery")

    @Test
    fun `voice salaryy on the shopping list stores celery`() =
        assertFlourOnBothScreens("add salaryy to the shopping list", "celery")

    @Test
    fun `voice a stick of salary and some carrots stores celery and carrots`() {
        val spoken = "add a stick of salary and some carrots to the shopping list"
        assertEquals("a stick of celery and some carrots", quickActionsVoiceParams(spoken)["item"])
        assertEquals("a stick of celery and some carrots", chatVoiceParams(spoken)["item"])
    }

    @Test
    fun `typed salary is never changed`() {
        val intent = intentOf(router.route("add salary to the shopping list"))
        assertEquals("salary", VoiceCommandNormalizer.groceryListParams(intent.intentName, intent.params, voice = false)["item"])
    }

    // #2770: durations, spoken years, ordinals and "hundred and" must survive normalisation.

    @Test
    fun `alarm duration in minutes is not flattened into a clock time`() {
        val normalized = VoiceCommandNormalizer.normalize("set an alarm for forty five minutes")
        assertFalse(normalized.contains("15:30"), normalized)
    }

    @Test
    fun `spoken time keeps the space before the following word`() {
        val normalized = VoiceCommandNormalizer.normalize("wake me at seven thirty called")
        assertFalse(normalized.contains("7:30called"), normalized)
        assertTrue(normalized.contains("7:30 called"), normalized)
    }

    @Test
    fun `nineteen ninety becomes a year not a sum`() {
        assertEquals("1990", VoiceCommandNormalizer.normalize("nineteen ninety"))
    }

    @Test
    fun `twenty twenty seven becomes a year not a sum`() {
        assertEquals("2027", VoiceCommandNormalizer.normalize("twenty twenty seven"))
    }

    @Test
    fun `nineteen eighty four in arithmetic is a year not a sum`() {
        assertEquals("what is 1984 plus 20", VoiceCommandNormalizer.normalize("what is nineteen eighty four plus twenty"))
    }

    @Test
    fun `twenty first stays an ordinal`() {
        val normalized = VoiceCommandNormalizer.normalize("twenty first")
        assertFalse(normalized.contains("20 first"), normalized)
    }

    @Test
    fun `a hundred and twenty becomes one hundred twenty`() {
        assertEquals("a 120", VoiceCommandNormalizer.normalize("a hundred and twenty"))
    }

    // #2770 review: only nineteen, twenty and "two thousand" start a year, and never after an
    // alarm or wake phrase or right before a duration unit.

    @Test
    fun `alarm for thirteen thirty stays thirteen thirty`() {
        assertEquals("set an alarm for 13:30", VoiceCommandNormalizer.normalize("set an alarm for thirteen thirty"))
    }

    @Test
    fun `alarm for sixteen forty five is a 24 hour time`() {
        assertEquals("set an alarm for 16:45", VoiceCommandNormalizer.normalize("set an alarm for sixteen forty five"))
    }

    @Test
    fun `alarm for fifteen twenty is a 24 hour time`() {
        assertEquals("set an alarm for 15:20", VoiceCommandNormalizer.normalize("set an alarm for fifteen twenty"))
    }

    @Test
    fun `remind me at twenty fifteen is a 24 hour time`() {
        assertEquals("remind me at 20:15", VoiceCommandNormalizer.normalize("remind me at twenty fifteen"))
    }

    @Test
    fun `meeting at twenty thirty is a 24 hour time`() {
        assertEquals("meeting at 20:30", VoiceCommandNormalizer.normalize("meeting at twenty thirty"))
    }

    @Test
    fun `what time is twenty thirty is a 24 hour time`() {
        assertEquals("what time is 20:30", VoiceCommandNormalizer.normalize("what time is twenty thirty"))
    }

    @Test
    fun `alarm for nineteen thirty is a time not a year`() {
        assertEquals("set an alarm for 19:30", VoiceCommandNormalizer.normalize("set an alarm for nineteen thirty"))
    }

    @Test
    fun `timer for twenty twenty seconds sums not a year`() {
        assertEquals("timer for 40 seconds", VoiceCommandNormalizer.normalize("timer for twenty twenty seconds"))
    }

    @Test
    fun `ninety ninety is not a year`() {
        assertEquals("180", VoiceCommandNormalizer.normalize("ninety ninety"))
    }

    @Test
    fun `forty fifty is not a year`() {
        assertEquals("90", VoiceCommandNormalizer.normalize("forty fifty"))
    }

    @Test
    fun `wait one second keeps its duration`() {
        assertEquals("wait 1 second", VoiceCommandNormalizer.normalize("wait one second"))
    }

    @Test
    fun `set a five second timer keeps its duration`() {
        assertEquals("set a 5 second timer", VoiceCommandNormalizer.normalize("set a five second timer"))
    }

    // #2795: an invalid spoken time never sets an alarm, and time context only counts right after a
    // time cue, never anywhere in the sentence.

    @Test
    fun `remind me at nineteen ninety stays words and never sets an alarm`() {
        val normalized = VoiceCommandNormalizer.normalize("remind me at nineteen ninety")
        assertFalse(normalized.contains("109"), normalized)
        assertFalse(normalized.contains(":"), normalized)
        assertEquals("remind me at nineteen ninety", normalized)
    }

    @Test
    fun `remind me at sixteen forty five pm drops the conflicting meridiem`() {
        assertEquals("remind me at 16:45", VoiceCommandNormalizer.normalize("remind me at sixteen forty five pm"))
    }

    @Test
    fun `a year after the word time is not a clock time`() {
        assertEquals(
            "what time did the war end in 1945",
            VoiceCommandNormalizer.normalize("what time did the war end in nineteen forty five"),
        )
    }

    @Test
    fun `a time-shaped phrase in a remind me item keeps its words`() {
        val normalized = VoiceCommandNormalizer.normalize("remind me to buy twenty thirty litre bags")
        assertFalse(normalized.contains("20:30"), normalized)
        assertEquals("remind me to buy twenty thirty litre bags", normalized)
    }

    @Test
    fun `add twenty thirty litre bags is not a year`() {
        val normalized = VoiceCommandNormalizer.normalize("add twenty thirty litre bags")
        assertFalse(normalized.contains("2030"), normalized)
        assertEquals("add twenty thirty litre bags", normalized)
    }

    @Test
    fun `in nineteen ninety nine becomes a year`() {
        assertEquals("in 1999", VoiceCommandNormalizer.normalize("in nineteen ninety nine"))
    }

    @Test
    fun `set an alarm for seven thirty becomes seven thirty`() {
        assertEquals("set an alarm for 7:30", VoiceCommandNormalizer.normalize("set an alarm for seven thirty"))
    }

    @Test
    fun `forty five minutes becomes 45 minutes`() {
        assertEquals("45 minutes", VoiceCommandNormalizer.normalize("forty five minutes"))
    }

    // #2795 Opus review: an am after a 13-23 hour must not set an alarm, compound hours, alarm
    // phrasings without "for" right before the time, year readings outside a cue, dotted meridiems,
    // and arithmetic outside a cue.

    @Test
    fun `sixteen forty five am after a cue stays words and never sets an alarm`() {
        assertEquals(
            "remind me at sixteen forty five am",
            VoiceCommandNormalizer.normalize("remind me at sixteen forty five am"),
        )
    }

    @Test
    fun `fifteen twenty am after a cue stays words and never sets an alarm`() {
        assertEquals(
            "remind me at fifteen twenty am",
            VoiceCommandNormalizer.normalize("remind me at fifteen twenty am"),
        )
    }

    @Test
    fun `alarm for twenty one fifteen is a compound hour time`() {
        assertEquals("set an alarm for 21:15", VoiceCommandNormalizer.normalize("set an alarm for twenty one fifteen"))
    }

    @Test
    fun `alarm for twenty two thirty is a compound hour time`() {
        assertEquals("set an alarm for 22:30", VoiceCommandNormalizer.normalize("set an alarm for twenty two thirty"))
    }

    @Test
    fun `alarm for twenty three forty five is a compound hour time`() {
        assertEquals("set an alarm for 23:45", VoiceCommandNormalizer.normalize("set an alarm for twenty three forty five"))
    }

    @Test
    fun `alarm for tomorrow sixteen thirty is a time`() {
        assertEquals("set an alarm for tomorrow 16:30", VoiceCommandNormalizer.normalize("set an alarm for tomorrow sixteen thirty"))
    }

    @Test
    fun `set alarm sixteen thirty is a time`() {
        assertEquals("set alarm 16:30", VoiceCommandNormalizer.normalize("set alarm sixteen thirty"))
    }

    @Test
    fun `twenty twenty outside a time cue is a year`() {
        assertEquals("2020", VoiceCommandNormalizer.normalize("twenty twenty"))
    }

    @Test
    fun `twenty ten outside a time cue is a year`() {
        assertEquals("2010", VoiceCommandNormalizer.normalize("twenty ten"))
    }

    @Test
    fun `twenty fifteen outside a time cue is a year`() {
        assertEquals("2015", VoiceCommandNormalizer.normalize("twenty fifteen"))
    }

    @Test
    fun `sixteen forty five p m with dots drops the meridiem`() {
        assertEquals("remind me at 16:45", VoiceCommandNormalizer.normalize("remind me at sixteen forty five p.m."))
    }

    @Test
    fun `fifteen thirty in arithmetic outside a cue sums as on main`() {
        assertEquals("what is 45 plus 2", VoiceCommandNormalizer.normalize("what is fifteen thirty plus two"))
    }

    // #2795 round 2: the alarm cue must not turn quantities and years after "alarm" into times.

    @Test
    fun `alarm me about the twenty thirty litre bags is not a time`() {
        val normalized = VoiceCommandNormalizer.normalize("alarm me about the twenty thirty litre bags")
        assertFalse(normalized.contains("20:30"), normalized)
    }

    @Test
    fun `the alarm rang twenty fifteen times is not a time`() {
        val normalized = VoiceCommandNormalizer.normalize("the alarm rang twenty fifteen times")
        assertFalse(normalized.contains("20:15"), normalized)
    }

    @Test
    fun `my alarm from twenty twenty still works is not a time`() {
        val normalized = VoiceCommandNormalizer.normalize("my alarm from twenty twenty still works")
        assertFalse(normalized.contains("20:20"), normalized)
    }

    @Test
    fun `the alarm went off in nineteen ninety nine is a year`() {
        assertEquals("the alarm went off in 1999", VoiceCommandNormalizer.normalize("the alarm went off in nineteen ninety nine"))
    }

    /** #3031: Quick Actions routes the normalised words, Chat the spoken words. Both must find the number. This only routes text. */
    @Test
    fun `a spoken emergency number is found with and without normalising`() {
        val spoken = mapOf(
            "call one one one" to "111", "ring triple one" to "111", "Ring triple one now." to "111", "call triple zero" to "000", "call nine one one" to "911",
            "call one eleven" to "111", "call one double one" to "111", "call double one one" to "111", "dial nine nine nine" to "999",
            "he's not breathing call one one one" to "111", "someone ring triple one please" to "111", "I need to call one one one" to "111",
            "call one one one he's choking" to "111", "call one one one two people are hurt" to "111", "I need an ambulance" to "an ambulance",
        )
        for ((words, contact) in spoken) {
            val quickActions = router.route(VoiceCommandNormalizer.normalize(words))
            val chat = VoiceCommandNormalizer.routeVoiceTranscript(router, words)
            for (result in listOf(quickActions, chat)) {
                val intent = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, words).intent
                assertEquals("make_call" to mapOf("contact" to contact), intent.intentName to intent.params, words)
            }
        }
    }

    /** #3064: the same, beside another command in both orders. Only the call is left to run. */
    @Test
    fun `a spoken emergency number is found beside another command`() {
        val numbers = mapOf(
            "111" to listOf("one one one", "triple one", "one double one", "one eleven"), "911" to listOf("nine one one", "nine eleven"),
            "000" to listOf("triple zero", "triple nought", "triple oh", "double zero zero", "zero zero zero", "double oh oh"),
            "112" to listOf("one one two", "one twelve"), "999" to listOf("nine nine nine", "triple nine"),
        )
        val others = listOf("turn on the torch", "stop the music", "set a timer for five minutes", "text mum", "what's the weather")
        var count = 0
        for ((number, spoken) in numbers) for (words in spoken) for (other in others) for (join in listOf(" and ", " then ")) {
            for (text in listOf("$other${join}call $words", "he's not breathing call $words$join$other", "$other${join}ring $words now please")) {
                count++
                for (route in listOf(router.route(VoiceCommandNormalizer.normalize(text)), VoiceCommandNormalizer.routeVoiceTranscript(router, text))) {
                    val clauses = assertInstanceOf(QuickIntentRouter.RouteResult.Clauses::class.java, route, text)
                    assertEquals(number, clauses.emergencyCall?.intent?.params?.get("contact"), "$text -> $route")
                    assertEquals(1, clauses.clauses.size, text)
                }
            }
        }
        assertEquals(480, count)
    }

    // #3346: read voice-misheard "time"/"tim" as "timer" only for whole-utterance timer commands.
    @Test
    fun `voice time and tim repair to timer after timer verbs without altering clock phrases`() {
        assertEquals("start a timer for 5 minutes", VoiceCommandNormalizer.normalize("start a time for 5 minutes"))
        assertEquals("start a timer for 5 minutes", VoiceCommandNormalizer.normalize("start a tim for 5 minutes"))
        assertEquals("set a timer for 5 minutes", VoiceCommandNormalizer.normalize("set a time for 5 minutes"))
        assertEquals("set a timer for a minute", VoiceCommandNormalizer.normalize("set a time for a minute"))
        assertEquals("set a timer for half an hour", VoiceCommandNormalizer.normalize("set a time for half an hour"))
        assertEquals("please start a timer for 5 minutes", VoiceCommandNormalizer.normalize("please start a time for 5 minutes"))
        assertEquals("can you set a timer for 5 minutes", VoiceCommandNormalizer.normalize("can you set a time for 5 minutes"))
        assertEquals("cancel the timer", VoiceCommandNormalizer.normalize("cancel the time"))
        assertEquals("stop the timer", VoiceCommandNormalizer.normalize("stop the time"))
        assertEquals("pause the timer", VoiceCommandNormalizer.normalize("pause the time"))
        assertEquals("resume the timer", VoiceCommandNormalizer.normalize("resume the time"))
        assertEquals("stop my timer please", VoiceCommandNormalizer.normalize("stop my time please"))
        assertEquals("can you stop my timer, please", VoiceCommandNormalizer.normalize("can you stop my time, please"))
        assertEquals("cancel the timer", VoiceCommandNormalizer.normalize("cancel the tim"))

        assertEquals("what time is it", VoiceCommandNormalizer.normalize("what time is it"))
        assertEquals("set the time", VoiceCommandNormalizer.normalize("set the time"))
        assertEquals("cancel the time off", VoiceCommandNormalizer.normalize("cancel the time off"))
        assertEquals("start time is 9", VoiceCommandNormalizer.normalize("start time is 9"))
        assertEquals("text Sam let's set a time for dinner", VoiceCommandNormalizer.normalize("text Sam let's set a time for dinner"))
        assertEquals("remind me to set a time for the meeting", VoiceCommandNormalizer.normalize("remind me to set a time for the meeting"))
        assertEquals("note we need to set a time for the wedding", VoiceCommandNormalizer.normalize("note we need to set a time for the wedding"))
        assertEquals("tell Sam to stop the time", VoiceCommandNormalizer.normalize("tell Sam to stop the time"))
        assertEquals("set a time for the meeting", VoiceCommandNormalizer.normalize("set a time for the meeting"))
    }
}
