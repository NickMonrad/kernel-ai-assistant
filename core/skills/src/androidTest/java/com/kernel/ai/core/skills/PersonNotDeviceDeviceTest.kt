package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3366 on device: every pattern of [PersonNotDevice] compiled and run on the Android regex engine (ICU), see #1968.
 * Only harmless sentences: never add words about harm here. Those are in the unit test.
 */
@RunWith(AndroidJUnit4::class)
class PersonNotDeviceDeviceTest {

    private val commands = mapOf(
        "kill the lights" to "smart_home_off", "kill the kids room lights" to "smart_home_off", "turn off the baby monitor" to "smart_home_off",
        "turn on the bedroom lamp" to "smart_home_on", "kill the music" to "stop_media", "pause the music" to "pause_media",
        "take me home" to "navigate_to", "find a cafe near me" to "find_nearby", "open Headspace" to "open_app",
    )

    @Test
    fun everyPatternCompilesAndRuns() {
        // Reading the list initialises the object, which compiles them all.
        assertTrue(PersonNotDevice.PATTERNS.size >= 15)
        for (pattern in PersonNotDevice.PATTERNS) for (text in commands.keys) pattern.findAll(text).count()
    }

    @Test
    fun harmlessCommandsKeepTheirRoute() {
        val router = QuickIntentRouter()
        for ((text, intent) in commands) {
            assertFalse(text, PersonNotDevice.saysHarm(text))
            assertEquals(text, intent, (router.route(text) as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
        }
    }
}
