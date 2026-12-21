package com.kernel.ai.feature.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DataPrivacySummaryCopyTest {

    private val allText = DATA_PRIVACY_SUMMARY.flatMap { listOf(it.heading) + it.lines }

    @Test
    fun copyHasNoDeveloperPlaceholderText() {
        allText.forEach { text ->
            assertFalse(text.contains("issue #"), "Placeholder issue reference in: $text")
            assertFalse(text.contains("not yet available"), "Placeholder wording in: $text")
        }
    }

    @Test
    fun copyHasSectionsAndBody() {
        assertTrue(DATA_PRIVACY_SUMMARY.isNotEmpty())
        DATA_PRIVACY_SUMMARY.forEach { section ->
            assertTrue(section.heading.isNotBlank())
            assertTrue(section.lines.isNotEmpty())
        }
    }

    @Test
    fun fallbackMessagesNameThePublishedUrls() {
        assertTrue(privacyPolicyFallbackMessage().contains("nickmonrad.github.io/kernel-ai-assistant/privacy"))
        assertTrue(termsFallbackMessage().contains("nickmonrad.github.io/kernel-ai-assistant/terms"))
    }
}
