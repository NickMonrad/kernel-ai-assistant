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
    fun `an ordinal date matches the plain number and is not made up`() {
        // Real run, S23U (#3307 area): "...start date for the new position is February 3rd." was scored made up.
        val chat = listOf("got the job at the regional council! I start on 3 February")
        val memory = "The user's start date for the new position is February 3rd."
        assertTrue(Matcher(listOf(listOf("3 february", "february 3"))).matches(memory))
        assertFalse(Evidence(chat).mostlyUnsaid(TextMatch.words(memory)))
        assertEquals(emptyList<String>(), Evidence(chat).unknownDetails(TextMatch.words(memory)))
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

    @Test
    fun `only the part that ended is removed`() {
        fun left(text: String) = Ended.remove(text).joinToString(" ") { it.text }
        assertEquals("the user", left("The user no longer has a dog called Moss."))
        assertEquals("the user and has pepper", left("The user no longer has Moss and has Pepper."))
        assertEquals("the user to become an electrician", left("The user quit the cafe to become an electrician."))
        assertEquals("with pepper", left("Moss was replaced with Pepper."))
        assertEquals("pickle", left("Pickle no longer hides."))
        assertEquals("they climbed 3724 metres", left("They climbed 3,724 metres."))
        assertEquals("", left("The user doesn't play the horn anymore."))
    }

    @Test
    fun `past markers excuse an old fact`() {
        fun past(text: String) = PastMarkers.isAboutPast(TextMatch.words(text))
        listOf("Replaced the Corolla.", "Quit the cafe.", "Is leaving the cafe.", "Had a Corolla.").forEach { assertTrue(past(it), it) }
        listOf("Has a Corolla.", "Has had a Corolla for years.").forEach { assertFalse(past(it), it) }
    }
}
