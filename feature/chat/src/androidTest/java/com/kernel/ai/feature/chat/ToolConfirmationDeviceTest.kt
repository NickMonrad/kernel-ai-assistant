package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** #3139 on device: the pattern for an offer, compiled and run on the Android regex engine (ICU), see #1968. */
@RunWith(AndroidJUnit4::class)
class ToolConfirmationDeviceTest {

    @Test
    fun everyPatternRuns() {
        listOf(
            "If you'd like me to set an alarm, just let me know.", "Shall I also set an alarm?", "I\u2019d be happy to put it on your calendar.",
            "You might want to set an alarm.", "Don't forget to set an alarm.",
        ).forEach { assertFalse(it, looksLikeToolConfirmation(it)) }
        listOf(
            "I\u2019ve added it to your calendar. Want me to set an alarm?", "I was able to set an alarm.", "You said I can set an alarm.", "The reminder 'you should set an alarm' is in.",
            "I did remember to set an alarm.", "Set an alarm called 'if you can, stretch'.",
        ).forEach { assertTrue(it, looksLikeToolConfirmation(it)) }
    }
}
