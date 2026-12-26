package com.kernel.ai.core.skills.slot

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2979 round 4 on device: the place-reply shape rule and the destination cleaning run on the Android regex engine (ICU),
 * which treats \s and \b differently from the JVM (#1968). The same expectations as PlaceSlotReplyTest.
 */
@RunWith(AndroidJUnit4::class)
class PlaceReplyDeviceTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun runsOther(reply: String): Boolean =
        placeReplyRunsOtherCommandWithoutLookup(reply, router.route(reply), "navigate_to", "destination")

    @Test
    fun placeNamesStayPlaces() {
        for (name in listOf("Ring Road", "Open Bay Islands", "Road to Nowhere Cafe", "Turn Off Tap Bar", "Remember Me at Takapuna Beach")) {
            assertFalse(name, runsOther(name))
        }
    }

    @Test
    fun shapedCommandsRun() {
        for (reply in listOf("call home", "ring the hospital", "lights off", "turn on the heater at home", "set a timer for 5 minutes")) {
            assertTrue(reply, runsOther(reply))
        }
    }

    @Test
    fun destinationCleaningRuns() {
        assertTrue(normalizeDestinationReply("navigate to").isEmpty())
        assertTrue(normalizeDestinationReply("I'd like to go to Taupo") == "Taupo")
    }
}
