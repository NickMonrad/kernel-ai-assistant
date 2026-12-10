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
        assertRegex("slower", "podcast_speed")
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
