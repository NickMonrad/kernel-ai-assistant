package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * #2248 — the classifier gate (0.85) is the only confidence gate for fast-path intents.
 * A fast-path intent below the gate falls through to E4B; there is no separate lower floor.
 */
class QuickIntentRouterFastPathGateTest {

    private class FixedClassifier(private val intentName: String, private val confidence: Float) :
        QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, confidence)
    }

    // Matches no regex pattern, so the route reaches the classifier stage.
    private val input = "zebra quux frobnicate"

    @Test
    fun `fast-path intent at 80 percent confidence falls through to E4B with its best guess`() {
        val result = QuickIntentRouter(classifier = FixedClassifier("get_time", 0.80f)).route(input)

        val fallThrough = assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result)
        assertEquals("get_time", fallThrough.bestGuess?.intentName)
        assertEquals(0.80f, fallThrough.bestConfidence)
    }

    @Test
    fun `fast-path intent at the classifier gate executes without confirmation`() {
        val result = QuickIntentRouter(classifier = FixedClassifier("get_time", 0.85f)).route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.ClassifierMatch::class.java, result)
        assertEquals("get_time", match.intent.intentName)
        assertFalse(match.needsConfirmation)
    }
}
