package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * pattern:slot_boundary (#2657): a trailing sign-off is not part of a named slot value (device, label, time, day ...).
 * The router is built as the app builds it (SkillsModule), so the contract registry is injected. Dictated text and the
 * phrasings without the pattern keep the user's words and route as they do on origin/main.
 */
class QuickIntentRouterSlotBoundaryTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun matched(input: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(input)
        assertNull(result as? QuickIntentRouter.RouteResult.FallThrough, "expected a route for: $input")
        val intent = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent
            ?: (result as? QuickIntentRouter.RouteResult.NeedsSlot)?.intent
        return intent ?: error("expected an intent for: $input, got $result")
    }

    @Test
    fun `a trailing sign-off is dropped from the device on`() {
        val intent = matched("turn on the garage lights cheers")
        assertEquals("smart_home_on", intent.intentName)
        assertEquals("garage lights", intent.params["device"])
    }

    @Test
    fun `a trailing sign-off is dropped from the device off`() {
        val intent = matched("turn off the heater ta")
        assertEquals("smart_home_off", intent.intentName)
        assertEquals("heater", intent.params["device"])
    }

    @Test
    fun `a trailing sign-off after a tag ending is dropped from the device`() {
        val intent = matched("turn off the porch light thanks heaps")
        assertEquals("smart_home_off", intent.intentName)
        assertEquals("porch light", intent.params["device"])
    }

    @Test
    fun `a trailing sign-off is dropped from a weather location`() {
        val intent = matched("what's the weather in Wellington cheers")
        assertEquals("Wellington", intent.params["location"])
    }

    @Test
    fun `a sign-off that is bound by a preposition stays in the value`() {
        val intent = matched("turn on the lamp for my mate")
        assertEquals("smart_home_on", intent.intentName)
        assertEquals("lamp for my mate", intent.params["device"])
    }

    @Test
    fun `an album named with a sign-off word keeps its value`() {
        val intent = matched("play the album Sorry")
        assertEquals("Sorry", intent.params["album"])
    }

    @Test
    fun `a message body keeps its trailing sign-off`() {
        val intent = matched("text mum saying see you soon cheers")
        assertEquals("send_sms", intent.intentName)
        assertTrue(intent.params.values.any { it.endsWith("see you soon cheers") }, intent.params.toString())
    }
}
