package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** #3139 on device: the patterns for false claims, compiled and run on the Android regex engine (ICU), see #1968. */
@RunWith(AndroidJUnit4::class)
class ToolConfirmationDeviceTest {

    @Test
    fun everyPatternRuns() {
        listOf(
            "If you'd like me to set an alarm, just let me know.", "Shall I set an alarm?", "I can save it, or have it added to your calendar.",
            "Once I\u2019ve added it to your calendar, you'll get a reminder.", "Is the hotspot turned on?", "Tell me and I'll remember it.",
            "Sure thing! Would you like a reminder?",
        ).forEach { assertFalse(it, looksLikeToolConfirmation(it)) }
        listOf(
            "I\u2019ve added it to your calendar. Want me to set an alarm?", "I looked at your day and set an alarm.", "Okay, set an alarm for 7 AM.",
            "The lights have been turned off.", "I'll remember that.", "Sure thing!",
        ).forEach { assertTrue(it, looksLikeToolConfirmation(it)) }
    }
}
