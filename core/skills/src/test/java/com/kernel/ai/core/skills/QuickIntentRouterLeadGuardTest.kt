package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2632 coordinator rulings: (1) smart_home on/off never targets a timer, alarm or countdown, and the device never
 * starts with a command verb; (2) "don't forget" inputs keep the pre-#2632 lead rule until #2636.
 */
class QuickIntentRouterLeadGuardTest {

    private val router = QuickIntentRouter()

    private fun smartHomeIntent(result: QuickIntentRouter.RouteResult): String? =
        (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName?.takeIf { it.startsWith("smart_home") }

    @ParameterizedTest
    @ValueSource(strings = ["shut the timer off", "switch the alarm off", "turn off the countdown", "shut the timer off cheers"])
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
    fun `a polite don't forget input keeps the pre-2632 fall through`() {
        assertTrue(router.route("kia ora Jandal, please don't forget to add eggs") is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun `a don't let me forget frame is recognised by the lead rule`() {
        assertTrue(RouterLeads.isForgetFrame(RouterLeads.strip("um, don't let me forget the bread").text))
        assertFalse(RouterLeads.isForgetFrame(RouterLeads.strip("turn the lamp on").text))
    }
}
