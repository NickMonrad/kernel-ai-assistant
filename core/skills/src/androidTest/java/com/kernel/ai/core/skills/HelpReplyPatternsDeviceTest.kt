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

    /** ICU tries every way to split a repeated word between two alternatives: "my life is over" took seconds here. The JVM does not show it. */
    @Test(timeout = 5_000)
    fun repeatedWordsAreReadAtOnce() {
        for (text in listOf("i am " + "so ".repeat(20) + "happy", "i am " + "really ".repeat(60) + "happy", "i am " + "and i ".repeat(60) + "happy") + listOf("just ", "completely ", "feel like ", "do think ").map { "my life is " + it.repeat(40) + "happy" } +
            ("i want to " + "go and ".repeat(40) + "swim")) assertFalse(text, HelpReply.isFor(text))
    }

    @Test
    fun theReplyNamesANumber() = assertTrue(Regex("""call \d{3}\.$""").containsMatchIn(HelpReply.text()))
}
