package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2455 — a long pasted text that mentions "faster" or "slower" must not route to podcast_speed, and the podcast_speed
 * patterns only match a command shape. Long inputs keep their legitimately long commands (reminder, SMS, list add).
 */
class QuickIntentRouterLongInputTest {

    private class FixedClassifier(private val intentName: String, private val confidence: Float) :
        QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, confidence)
    }

    private val regexOnly = QuickIntentRouter()

    // The #2455 repro: prose with "faster" and "slower", then the request.
    private val pastedProse = (
        "The quarterly review found that the new process was faster than expected, " +
            "but the approval queue stayed slower than the team wanted. "
        ).repeat(18)
    private val longPaste = pastedProse + "summarise this"

    private fun assertRegex(input: String, intent: String, router: QuickIntentRouter = regexOnly) {
        val result = router.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "\"$input\" -> $result")
        assertEquals(intent, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName, input)
    }

    private fun assertNoRoute(input: String, router: QuickIntentRouter = regexOnly) {
        val result = router.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\" -> $result")
    }

    @Test
    fun `the 400 word paste with faster and slower and summarise this goes to the LLM`() {
        assertTrue(longPaste.split(" ").size >= 300, "repro must be long")
        assertNoRoute(longPaste)
    }

    @Test
    fun `a long paste is not claimed by the classifier either`() {
        val router = QuickIntentRouter(classifier = FixedClassifier("podcast_speed", 0.99f))
        assertNoRoute(longPaste, router)
    }

    @Test
    fun `a short prose sentence with faster is not podcast_speed`() {
        assertNoRoute("The train was faster than the bus so I summarise this")
        assertNoRoute("Would it be faster to walk there")
    }

    @Test
    fun `podcast speed commands still route`() {
        assertRegex("play faster", "podcast_speed")
        assertRegex("play faster please", "podcast_speed")
        assertRegex("speed up the podcast", "podcast_speed")
        assertRegex("slow down the podcast", "podcast_speed")
        assertRegex("normal speed", "podcast_speed")
        assertRegex("back to normal speed", "podcast_speed")
        assertRegex("play at 1.5x", "podcast_speed")
        assertRegex("set speed to 2x", "podcast_speed")
    }

    @Test
    fun `podcast speed rate follows the word`() {
        val faster = regexOnly.route("play faster") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("1.5", faster.intent.params["rate"])
        val slower = regexOnly.route("play slower") as QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("0.75", slower.intent.params["rate"])
    }

    // Review follow-up (#2455): forms that the first fix dropped or left to play_media.

    private fun assertRate(input: String, rate: String) {
        val result = regexOnly.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "\"$input\" -> $result")
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("podcast_speed", intent.intentName, input)
        assertEquals(rate, intent.params["rate"], input)
    }

    @Test
    fun `play at normal speed routes to podcast_speed not play_media`() {
        assertRate("play at normal speed", "1.0")
        assertRate("play at normal speed please", "1.0")
        assertRate("play it at regular speed", "1.0")
    }

    @Test
    fun `set playback to normal speed with the podcast and playback words routes`() {
        assertRate("set podcast playback to normal speed", "1.0")
        assertRate("set playback to normal speed", "1.0")
        assertRate("set the playback speed to 2x", "2.0")
        assertRate("set it to normal speed", "1.0")
    }

    @Test
    fun `trailing please and thanks work on the podcast_speed patterns`() {
        assertRate("speed up the podcast please", "1.5")
        assertRate("slow down the audio please", "0.75")
        assertRate("set speed to 1.5x please", "1.5")
        assertRate("play at 1.5x please", "1.5")
        assertRate("play faster thanks", "1.5")
    }

    @Test
    fun `common speed phrasings route to podcast_speed`() {
        assertRate("speed it up", "1.5")
        assertRate("slow it down", "0.75")
        assertRate("make it faster", "1.5")
        assertRate("make it slower", "0.75")
        assertRate("make it faster please", "1.5")
        assertRate("can you play this a bit faster", "1.5")
        assertRate("double speed", "2.0")
        assertRate("half speed", "0.5")
        assertRate("play at 1.25x", "1.25")
        assertRate("play at 1.5 x", "1.5")
    }

    @Test
    fun `bare speed up and slow down stay out of podcast_speed`() {
        for (bare in listOf("speed up", "slow down")) {
            val result = regexOnly.route(bare)
            assertTrue(
                result !is QuickIntentRouter.RouteResult.RegexMatch ||
                    result.intent.intentName != "podcast_speed",
                "\"$bare\" must not route to podcast_speed: $result",
            )
        }
    }

    // Round 2 (#2455): bare conversational forms, the rate range, "set it to" and the request tail of a long paste.

    private fun assertNotPodcast(input: String) {
        val result = regexOnly.route(input)
        assertTrue(
            result !is QuickIntentRouter.RouteResult.RegexMatch || result.intent.intentName != "podcast_speed",
            "\"$input\" must not route to podcast_speed: $result",
        )
    }

    @Test
    fun `bare conversational speed words fall through`() {
        assertNoRoute("Much faster.")
        assertNoRoute("a bit slower")
        assertNoRoute("a lot faster")
        assertNoRoute("faster")
        assertNoRoute("slower")
    }

    @Test
    fun `a podcast rate outside 0_5x to 3_0x is no match, not a clamp`() {
        assertNotPodcast("set speed to 0")
        assertNotPodcast("set the speed to 100")
        assertNotPodcast("set it to 50")
        assertNotPodcast("play at 0x")
        assertNotPodcast("play at 50x")
        assertNotPodcast("play at 3.5x")
    }

    @Test
    fun `a podcast rate inside 0_5x to 3_0x still routes with its rate`() {
        assertRate("set speed to 3", "3.0")
        assertRate("set speed to 0.5", "0.5")
        assertRate("set it to 2x", "2.0")
    }

    private val reviewBody = "the team agreed that the new process is quicker than the old one but the approval " +
        "queue is still slow and the budget review needs more detail from finance before the end of the quarter. "

    @Test
    fun `a long paste that ends in a request to the assistant goes to the LLM whatever it starts with`() {
        assertNoRoute("Remember that " + reviewBody.repeat(3) + "summarise this")
        assertNoRoute("Note that " + reviewBody.repeat(3) + "summarise this")
        assertNoRoute("Text from the meeting: " + reviewBody.repeat(3) + "summarise this")
        assertNoRoute("Invite feedback to the draft: " + reviewBody.repeat(3) + "summarise this")
        assertNoRoute(reviewBody.repeat(3) + "please explain this")
        assertNoRoute(reviewBody.repeat(3) + "tl;dr")
        assertNoRoute(reviewBody.repeat(3) + "what do you think?")
    }

    @Test
    fun `an out of range play-at rate is not a play_media query`() {
        assertNoRoute("play at 4x")
        assertNoRoute("play at 0.25x")
        assertNoRoute("play at .x")
    }

    @Test
    fun `a long paste ending in a widened request form goes to the LLM`() {
        val lead = reviewBody.repeat(3)
        assertNoRoute(lead + "summarise this for me please")
        assertNoRoute(lead + "translate this into French")
        assertNoRoute(lead + "summarise in three bullet points")
        assertNoRoute(lead + "sum this up")
        assertNoRoute(lead + "give me the key points")
        assertNoRoute(lead + "summarize this, thank you")
        assertNoRoute(lead + "summarise this \uD83D\uDE4F")
        assertNoRoute(lead + "What are the action items")
    }

    @Test
    fun `the original 400 word repro goes to the LLM`() {
        assertNoRoute(longPaste)
    }

    @Test
    fun `long input whitelist keeps navigation with the LLM and a timer claim needs the whole input`() {
        val navigate = "navigate to the nearest pharmacy and then the train station " +
            "and avoid the motorway because the bridge is closed and I need to be there before noon " +
            "so please work out the fastest route and tell me how long it will take to get there"
        assertTrue(navigate.length > 200, "navigate input must be long")
        assertNoRoute(navigate)
        val timerProse = "set a timer for 5 minutes " + "while I read the long report about the budget. ".repeat(12)
        assertNoRoute(timerProse)
    }

    @Test
    fun `a long reminder still routes`() {
        val reminder = "remind me to pick up the dry cleaning and the groceries for the weekend and call my brother " +
            "about the birthday party for my niece and bring the signed forms from the school office and the " +
            "spare key for the back gate at 5pm"
        assertTrue(reminder.length > 200, "reminder must be long")
        assertRegex(reminder, "add_reminder")
    }

    @Test
    fun `a long text message still routes`() {
        val body = "Hi, I am running about fifteen minutes late because the bridge is closed and I took the long way " +
            "round by the coast road, so please start without me and I will meet you at the usual table by the window, " +
            "and bring the folder with the house plans because we need to go through the quotes together tonight"
        val sms = "text 021 555 1234 saying $body"
        assertTrue(sms.length > 200, "sms must be long")
        assertRegex(sms, "send_sms")
    }

    @Test
    fun `a long list add still routes`() {
        val items = "eggs, milk, bread, butter, cheese, apples, bananas, oranges, rice, pasta, tomatoes, onions, " +
            "garlic, potatoes, carrots, celery, lemons, limes, coffee, tea, yoghurt, honey, oats, flour, sugar"
        val add = "add $items to my shopping list"
        assertTrue(add.length > 200, "list add must be long")
        assertRegex(add, "add_to_list")
    }
}
