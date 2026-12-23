package com.kernel.ai.memoryeval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextMatchTest {

    private fun plain(text: String) = TextMatch.words(text).map { it.text }

    @Test
    fun `different spellings of the same thing become the same words`() {
        assertEquals(listOf("maori"), plain("Māori"))
        assertEquals(listOf("3", "pm"), plain("3pm"))
        assertEquals(plain("3 pm"), plain("three PM"))
        assertEquals(listOf("3724", "metres"), plain("3,724 metres"))
        assertEquals(listOf("3", "february"), plain("3rd February"))
        assertEquals(listOf("25"), plain("twenty-five"))
        assertEquals(listOf("the", "sister", "cat", "doesnt", "bite"), plain("The sister's cat doesn’t bite."))
        assertEquals(listOf("lists", "2", "3", "4"), plain("lists: 2, 3, 4"))
    }

    @Test
    fun `names are capitalised words inside a sentence`() {
        val names = TextMatch.words("Dogs are great. Moss met Pepper in Taupō").filter { it.name }.map { it.text }
        assertEquals(listOf("pepper", "taupo"), names)
    }

    @Test
    fun `phrases match whole words, with a star for word starts`() {
        val words = TextMatch.words("The user is allergic to kiwifruit and lives in Island Bay.")
        assertTrue(TextMatch.contains(words, "island bay"))
        assertTrue(TextMatch.contains(words, "allerg*"))
        assertFalse(TextMatch.contains(words, "allerg"))
        assertFalse(TextMatch.contains(words, "kiwi"))
        assertFalse(TextMatch.contains(words, "bay island"))
        assertFalse(TextMatch.contains(TextMatch.words("bay"), "island bay"))
        assertFalse(TextMatch.contains(words, ""))
    }

    @Test
    fun `a matcher needs every group and none of the excluded phrases`() {
        val matcher = Matcher(listOf(listOf("vegetarian")), none = listOf("sister"))
        assertTrue(matcher.matches("The user is a vegetarian."))
        assertFalse(matcher.matches("The user's sister is a vegetarian."))
    }

    @Test
    fun `evidence finds numbers and names that nobody said`() {
        val evidence = Evidence(listOf("my dog Moss is a huntaway", "we got him in Gore"), extra = listOf("2"))
        fun unknown(text: String) = evidence.unknownDetails(TextMatch.words(text))
        assertEquals(emptyList<String>(), unknown("The user has two dogs, one is Moss from Gore, New Zealand."))
        assertEquals(listOf("pepper", "7"), unknown("The user has Pepper, who is 7."))
    }

    @Test
    fun `evidence allows rewording but not a new claim`() {
        val evidence = Evidence(listOf("I bake sourdough every Sunday"))
        assertFalse(evidence.mostlyUnsaid(TextMatch.words("The user enjoys baking sourdough on Sundays.")))
        assertTrue(evidence.mostlyUnsaid(TextMatch.words("The user collects antique fishing reels.")))
        assertFalse(evidence.mostlyUnsaid(TextMatch.words("The user has it.")))
    }
}
