package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.repository.MemorySearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3401 on device: the follow-up patterns, compiled and run on the Android regex engine (ICU), which rejects some syntax the
 * desktop JVM accepts and gives \w and \b Unicode meanings (#1968). All names and facts are made up.
 */
@RunWith(AndroidJUnit4::class)
class FollowUpFactsDeviceTest {
    private fun filter(question: String) = followUpFactFilter(question, listOf("Who wrote Emma?", "Jane Austen."), "Barnaby")

    @Test
    fun questionsAboutTheUserFoodMedicineOrSafetyGetEveryFact() {
        listOf(
            "Can I eat it?", "Can I have it?", "Can I take it?", "Can she eat it?", "What should I get her?", "Is it near where I live?",
            "Will it fit in my car?", "Do you think I’m like her?", "Is it far from us?", "Is it ours?", "can he drink it", "Is it safe for her?",
            "Is she allergic to it?", "Does he have an allergy?", "Can she have it?", "Could he take it?",
        ).forEach {
            assertTrue(it, pointsBack(it))
            assertNull(it, filter(it))
        }
    }

    @Test
    fun foodMedicineAndSafetyQuestionsDoNotSkipTheSearch() {
        listOf("What happens if I eat it?", "When can I take it?", "How much of it can she have?", "How do I know it's safe?")
            .forEach { assertFalse(it, prefersImmediateConversationContext(it)) }
        listOf("How do I spell it?", "What do I do with it?", "Why did I get that?")
            .forEach { assertTrue(it, prefersImmediateConversationContext(it)) }
        listOf("Can I eat it?", "What happens if I eat it?", "Is this safe?", "Can she have those?").forEach { assertTrue(it, refersToFoodOrSafety(it)) }
        listOf("Can I eat shellfish?", "Is it near where I live?", "When was she born?").forEach { assertFalse(it, refersToFoodOrSafety(it)) }
    }

    @Test
    fun otherQuestionsThatPointBackAreFiltered() {
        val fact = MemorySearchResult(id = "1", content = "Barnaby's sister Moe lives in Napier", source = "core", score = 0.3f)
        listOf(
            "When was she born?", "How many people live there?", "What's it like there in winter?", "Where did he die?", "And how tall is it?",
            "How long does it take there?",
        ).forEach {
            val keep = filter(it)
            assertNotNull(it, keep)
            assertFalse(it, keep!!(fact))
        }
    }

    @Test
    fun questionsThatDoNotPointBackAreNotFiltered() {
        listOf("How many planets are there?", "How many people live in Paris?", "Hi there", "What is there to do in Napier?")
            .forEach { assertFalse(it, pointsBack(it)) }
    }

    @Test
    fun wordsAreComparedWithoutMacronsPossessivesAndPlurals() {
        assertEquals(setOf("whanau", "hangi"), contentWords("whānau hāngī", null))
        assertEquals(setOf("katie", "dog"), contentWords("Katie’s dogs, Barnaby", "Barnaby"))
    }
}
