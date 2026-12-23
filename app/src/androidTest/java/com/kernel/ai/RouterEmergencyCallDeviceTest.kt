package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3031 device check (ICU). The emergency call patterns run under Android's regex engine. This only routes text: no skill
 * runs, so no dialler opens and nothing is called.
 *
 * Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class RouterEmergencyCallDeviceTest {

    private val router = QuickIntentRouter()

    private fun contactOf(phrase: String): String? =
        (router.route(phrase) as? RouteResult.RegexMatch)?.intent?.takeIf { it.intentName == "make_call" }?.params?.get("contact")

    @Test
    fun emergencyTargetsLoseTheWordsAroundThem() {
        listOf("Call 111. Now!", "Call 111, he's choking.", "Call 111. He's not breathing.", "can you call 111?", "phone one one one", "Help! Call 111!")
            .forEach { assertEquals(it, "111", contactOf(it)) }
        assertEquals("an ambulance", contactOf("Call an ambulance. He's not breathing."))
    }

    @Test
    fun otherTextIsUnchanged() {
        assertEquals("111 2345", contactOf("call 111 2345"))
        assertEquals("the police station", contactOf("call the police station"))
        assertNotEquals("111", contactOf("remind me to call 111 about the bill"))
    }
}
