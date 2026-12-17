package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2632 coordinator rulings: smart_home on/off never targets a timer, alarm or countdown, and the device never
 * starts with a command verb. The "don't forget" frame is not guarded here: it is #2636's.
 */
class QuickIntentRouterLeadGuardTest {

    private val router = QuickIntentRouter()

    private fun smartHomeIntent(result: QuickIntentRouter.RouteResult): String? =
        (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName?.takeIf { it.startsWith("smart_home") }

    @ParameterizedTest
    @ValueSource(strings = ["shut the timer off", "switch the alarm off", "turn off the countdown", "please switch off the timer"])
    fun `a smart home off never targets a timer, alarm or countdown`(input: String) {
        assertFalse(smartHomeIntent(router.route(input)) == "smart_home_off", input)
    }

    @Test
    fun `a smart home off for a real device still routes`() {
        assertEquals("smart_home_off", smartHomeIntent(router.route("turn off the heater")))
    }

    @Test
    fun `a sign-off after a timer command is stripped and the timer command is not a smart home match`() {
        val result = router.route("set a timer for 5 minutes cheers")
        assertTrue(result is QuickIntentRouter.RouteResult.RegexMatch || result is QuickIntentRouter.RouteResult.NeedsSlot)
        assertFalse(smartHomeIntent(result) != null)
    }

    @Test
    fun `a polite don't forget input is stripped by the lead step and goes to the shopping list`() {
        // ADR 0023 frame 7 rule 5 (owner D2): a grocery item with no list named goes to the shopping list.
        val result = router.route("kia ora Jandal, please don't forget to add eggs")
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("add_to_list", intent.intentName)
        assertEquals("shopping list", intent.params["list_name"])
    }
}
