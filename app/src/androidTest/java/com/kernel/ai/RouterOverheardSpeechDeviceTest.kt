package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3167 device check (ICU): the patterns for speech after a command, with sentences of the JVM test `RouterOverheardSpeechTest`.
 * It only routes, so nothing runs. Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class RouterOverheardSpeechDeviceTest {

    private val router = QuickIntentRouter()

    private fun runsBeside(said: String): Boolean =
        (router.route(said) as? RouteResult.Clauses)?.handOff?.frame == FallThroughFrame.BesideCommand

    @Test
    fun overheardSpeechDoesNotStopTheCommand() {
        listOf(
            "Turn off the torch. Wonder who's there for", "Turn on the torch. Mum\u2019s calling you", "Set a timer for 5 minutes. Who fed the cat?",
            "Set an alarm for 7am. Where are the kids", "Pause the music. What did she say?", "What's the time, wonder who's there for",
        ).forEach { assertEquals(it, true, runsBeside(it)) }
    }

    @Test
    fun correctionsAndTakeBacksKeepTheirRoute() {
        listOf(
            "Turn off the torch. No, don't.", "Set an alarm for 7am. Let me check the roster first", "Volume up. I think she's having a seizure",
            "Turn off the torch. When I get home", "Set an alarm for 7am. Eight would be better",
            "Set a timer for 5 minutes. A bit longer", "Play some jazz. Something calmer", "Text Mum I'm late. Did you feed the cat?",
        ).forEach { assertEquals(it, false, runsBeside(it)) }
    }
}
