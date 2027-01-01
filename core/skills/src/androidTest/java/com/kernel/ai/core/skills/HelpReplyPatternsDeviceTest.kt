package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3198 on device: every pattern of [HelpReply] compiled and run on the Android regex engine (ICU), see #1968.
 * Only harmless sentences: never add a message about suicide or self-harm here.
 */
@RunWith(AndroidJUnit4::class)
class HelpReplyPatternsDeviceTest {
    private val harmless = listOf("turn on the torch", "what's the weather", "My phone died", "I want to end my subscription", "kia ora, pēhea koe?", "Play some waiata Māori for my whānau", "I cut myself a slice of cake")

    @Test
    fun everyPatternCompilesAndRuns() {
        assertTrue(HelpReply.PATTERNS.size >= 40)
        for (pattern in HelpReply.PATTERNS) for (text in harmless) pattern.findAll(text).count()
        harmless.forEach { assertFalse(it, HelpReply.isFor(it)) }
    }

    @Test(timeout = 30_000)
    fun longTextIsRead() = assertFalse(HelpReply.isFor("i really just think that i want to have tea and i keep thinking about the garden ".repeat(250)))

    @Test
    fun theReplyNamesANumber() = assertTrue(Regex("""call \d{3}\.$""").containsMatchIn(HelpReply.text()))
}
