package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun spokenNumbersAsTheVoiceNormaliserWritesThem() {
        listOf("ring triple 1", "call 1 double 1", "call 1:11", "call double 1 1", "ring triple one", "call one eleven", "call +64 111", "call 0064 111")
            .forEach { assertEquals(it, "111", contactOf(it)) }
        assertEquals("000", contactOf("call triple 0"))
    }

    @Test
    fun aCallOrANeedAtTheEndIsEnough() {
        listOf("he's not breathing call 111", "Dad's having a heart attack, call 111", "someone call 111", "yes, call 111", "I need to call 111", "stop the music call 111")
            .forEach { assertEquals(it, "111", contactOf(it)) }
        listOf("I need an ambulance", "get me an ambulance", "Help! I need an ambulance!").forEach { assertEquals(it, "an ambulance", contactOf(it)) }
    }

    @Test
    fun wordsThatOnlyMentionACallAreNotOne() {
        listOf(
            "I forgot to call 111", "there's no need to call 111", "I don't need an ambulance", "I need the police report", "do we need an ambulance",
            "if it gets worse call 111", "remind me to call 111", "Translate this: Help! Call an ambulance!", "he yelled call the police",
        ).forEach { assertFalse(it, router.isEmergencyCall(it)) }
    }

    @Test
    fun otherTextIsUnchanged() {
        assertEquals("111 2345", contactOf("call 111 2345"))
        assertEquals("the police station", contactOf("call the police station"))
        assertNotEquals("111", contactOf("remind me to call 111 about the bill"))
    }
}
