package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * pattern:slot_boundary (#2657): a trailing sign-off is not part of a named slot value: device, location and label.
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

    @Test
    fun `a time adjunct after a label is not part of the label`() {
        val intent = matched("set an alarm for 7:30 tomorrow called school run")
        assertEquals("set_alarm", intent.intentName)
        assertEquals("school run", intent.params["label"])
        assertEquals("tomorrow", intent.params["day"])
        assertEquals("07:30", intent.params["bare_time"])
    }

    @Test
    fun `a time adjunct before a label keeps the time and the label`() {
        val intent = matched("wake me at half six for footy")
        assertEquals("set_alarm", intent.intentName)
        assertEquals("footy", intent.params["label"])
        assertEquals("6:30", intent.params["time"])
    }

    @Test
    fun `a sign-off after a message recipient stays in the message body`() {
        val intent = matched("text Sam thanks mate")
        assertEquals("send_sms", intent.intentName)
        assertEquals("thanks mate", intent.params["message"])
    }

    @Test
    fun `a sign-off in an email body stays in the body`() {
        val intent = matched("email Sam saying thanks mate")
        assertEquals("send_email", intent.intentName)
        assertEquals("thanks mate", intent.params["body"])
    }

    @Test
    fun `a trailing sign-off is dropped from a weather place after its time word`() {
        val intent = matched("what's the weather in Auckland tomorrow cheers")
        assertEquals("get_weather", intent.intentName)
        assertEquals("Auckland", intent.params["location"])
    }

    @Test
    fun `a trailing sign-off is dropped from a weather place after a week phrase`() {
        val intent = matched("weather in Napier this week cheers")
        assertEquals("get_weather", intent.intentName)
        assertEquals("Napier", intent.params["location"])
    }

    @Test
    fun `a list add ends the list name at the list shape and keeps the item`() {
        val intent = matched("add milk to the shopping list cheers")
        assertEquals("add_to_list", intent.intentName)
        assertEquals("milk", intent.params["item"])
        assertEquals("shopping list", intent.params["list_name"])
    }

    @Test
    fun `a trailing sign-off is dropped from a timer label`() {
        val intent = matched("set a timer for 5 minutes called pasta cheers")
        assertEquals("set_timer", intent.intentName)
        assertEquals("pasta", intent.params["label"])
    }

    @Test
    fun `a trailing sign-off is dropped from an alarm label`() {
        val intent = matched("set an alarm for 7 called brekkie cheers")
        assertEquals("set_alarm", intent.intentName)
        assertEquals("brekkie", intent.params["label"])
    }

    @Test
    fun `a label that would be empty after stripping is kept`() {
        val intent = matched("set a timer for 5 minutes called cheers")
        assertEquals("set_timer", intent.intentName)
        assertEquals("cheers", intent.params["label"])
    }

    @Test
    fun `a sign-off word in the middle of a timer label is kept`() {
        val intent = matched("set a timer for 5 minutes called thanks bowl")
        assertEquals("set_timer", intent.intentName)
        assertEquals("thanks bowl", intent.params["label"])
    }

    @Test
    fun `a sign-off word in the middle of an alarm label is kept`() {
        val intent = matched("set an alarm for 7 called ta bowl")
        assertEquals("set_alarm", intent.intentName)
        assertEquals("ta bowl", intent.params["label"])
    }

    @Test
    fun `a trailing sign-off is dropped from an important-date label on remove`() {
        val intent = matched("remove Sam's birthday please")
        assertEquals("remove_important_date", intent.intentName)
        assertEquals("Sam's birthday", intent.params["label"])
    }

    @Test
    fun `a trailing sign-off is dropped from an important-date label on save`() {
        val intent = matched("remember Sam's birthday is 5 May cheers")
        assertEquals("save_important_date", intent.intentName)
        assertEquals("Sam's birthday is 5 May", intent.params["label"])
    }

    @Test
    fun `a sign-off word in the middle of an important-date label is kept`() {
        val intent = matched("remember Ta Moko's birthday is 5 May")
        assertEquals("save_important_date", intent.intentName)
        assertTrue(intent.params["label"]?.startsWith("Ta Moko") == true, intent.params.toString())
    }

    @Test
    fun `a label that ends in bro loses it, bro is a catalogue sign-off for a slot value (#2652 round 3)`() {
        val intent = matched("set an alarm for 7 called pick up bro")
        assertEquals("set_alarm", intent.intentName)
        assertEquals("pick up", intent.params["label"])
    }
}
