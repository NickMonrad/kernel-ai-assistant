package com.kernel.ai.core.skills.natives

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2954 on device: the forget matchers' patterns, compiled and run on the Android regex engine (ICU), which rejects some
 * syntax the desktop JVM accepts and gives \s and \b Unicode meanings (#1968).
 */
@RunWith(AndroidJUnit4::class)
class ForgetTextDeviceTest {

    @Test
    fun wordsSplitAndLoseTheirPossessives() {
        assertEquals(listOf("nick", "fish", "called", "bubble"), ForgetText("Nick's fish is called Bubbles.").tokens)
        assertEquals(ForgetText("Nick's fish").tokens, ForgetText("Nick’s fish").tokens)
        assertEquals(listOf("mārama", "cat"), ForgetText("Mārama’s cat").tokens)
    }

    @Test
    fun aNegationIsReadByItsClause() {
        fun negated(text: String) = ForgetText(text).negates(emptySet()) { it == "nut" }
        assertTrue(negated("Nick is allergic to nuts no longer"))
        assertTrue(negated("I'm not allergic to nuts"))
        assertFalse(negated("Nick is allergic to nuts, not shellfish"))
        assertFalse(negated("I'm allergic to nuts – no satay"))
    }

    @Test
    fun aRequestAboutTheUsersNameIsRecognised() {
        listOf("my name", "my name is Nick", "My name’s Nick", "I’m called Nick").forEach { assertTrue(it, ForgetText(it).isAboutMyName(emptySet())) }
        assertFalse(ForgetText("my name badge is blue").isAboutMyName(emptySet()))
    }

    @Test
    fun theNounAfterMyIsNotATrace() {
        assertFalse(
            ForgetSummaryMatcher.states("my mum is in hospital", "The user's mum loves gardening.", listOf("My mum is in hospital."), listOf("She loves gardening.")),
        )
    }

    @Test
    fun aProfileClauseIsReadByItsSubject() {
        val fact = ForgetText("I live in Dunedin")
        assertTrue(ForgetText("Hi I’m Nick and I live in Dunedin").statesAsProfile(fact, setOf("nick")))
        assertFalse(ForgetText("My mum lives in Dunedin").statesAsProfile(fact, setOf("nick")))
    }

    @Test
    fun onlyAProfileClauseWithNothingInBetweenCounts() {
        val nick = setOf("nick")
        assertFalse(ForgetText("I used to live in Dunedin").statesAsProfile(ForgetText("I live in Dunedin"), nick))
        assertTrue(ForgetText("I like tea, and cake").statesAsProfile(ForgetText("I like tea"), nick))
        assertFalse(ForgetText("I like tea towels").statesAsProfile(ForgetText("I like tea"), nick))
    }

    @Test
    fun aNameIsGivenOrOnlyUsed() {
        val hana = setOf("hana")
        listOf("I’m Hana", "I am Hana", "This is Hana", "Call me Hana").forEach { assertTrue(it, ForgetText(it).introduces(hana)) }
        listOf("Thanks, Hana", "Call Hana").forEach { assertFalse(it, ForgetText(it).introduces(hana)) }
    }

    @Test
    fun theReplyPatternsRunOnTheDevice() {
        val wren = setOf("wren")
        listOf("I’m named Wren", "I am now called Wren", "Everyone calls me Wren", "call me Wren").forEach { assertTrue(it, ForgetText(it).isAboutMyName(emptySet())) }
        listOf("Wren is my name", "Okay, I’ll call you Wren").forEach { assertTrue(it, ForgetText(it).givesUserName(wren, wren)) }
        assertTrue(ForgetText("Got it, you’re Wren").introduces(wren, byUser = false))
        assertTrue(ForgetText("Kia ora! How’s Mārama today?").usesName(setOf("mārama")))
        assertFalse(ForgetText("A Kiwi classic for the weekend").usesName(setOf("kiwi")))
        val fact = ForgetText("I'm allergic to peanuts")
        assertTrue(ForgetText("Also, given that you have a peanut allergy, we’ll keep it safe").says(fact, byUser = false, userName = emptySet(), covered = false))
        assertFalse(ForgetText("If you’re allergic to peanuts, use sunflower seeds").says(fact, byUser = false, userName = emptySet(), covered = true))
        // Plain statements, and the search for the first letters that comes before the split into words.
        val home = ForgetText("I live in Ōkārito")
        assertTrue(ForgetText("We’ve lived in Ōkārito for six years").says(home, byUser = true, userName = emptySet(), covered = false))
        assertFalse(ForgetText("House prices in Ōkārito went up").says(home, byUser = false, userName = emptySet(), covered = false))
        val beginnings = home.bare.flatMap { ForgetText.beginnings(it) }
        assertTrue(ForgetText.mayHave("Back home in ŌKĀRITO", beginnings))
        assertFalse(ForgetText.mayHave("It’s raining", beginnings))
    }

    @Test
    fun aSurnameIsLeftOutOnlyAfterTheFirstName() {
        assertEquals("Mārama's bird", ForgetUserName("Mārama Bird").shorten("Mārama Bird's bird"))
        assertEquals("my bird", ForgetUserName("Mārama Bird").shorten("my bird"))
    }

    /** #2958 */
    @Test
    fun aBirthdayIsReadByWhoseItIs() {
        val nick = setOf("nick")
        fun finds(query: String, memory: String): Boolean {
            val asked = ForgetDateRequest.read(query, nick) as ForgetDateRequest.Reading.Asked
            return asked.request.mentionsIn(memory, ForgetDateRequest.Voice.MEMORY, nick).isNotEmpty()
        }
        assertTrue(finds("my birthday", "Nick’s birthday is 5 May"))
        assertTrue(finds("my birthday", "The user was born on 5 May 1990."))
        assertFalse(finds("my birthday", "Mum’s birthday is 3 June"))
        assertTrue(finds("mum’s birthday", "Nick’s mum’s birthday is 3 June"))
        assertFalse(finds("Dave Smith’s birthday", "Sarah Smith’s birthday is 3 June"))
        assertFalse(finds("my mother in law’s birthday", "Nick’s father-in-law’s birthday is 3 June"))
        assertTrue(ForgetDateRequest.read("her birthday") is ForgetDateRequest.Reading.Unclear)
        assertEquals("Mum's birthday", ForgetDateRequest.label("3 June is Mum's birthday"))
    }

    /** #3006: the patterns for a second statement run on Android's regex engine. */
    @Test
    fun aRequestIsSplitFromItsNewStatement() {
        assertEquals(listOf("he's called Max"), ForgetMemoryMatcher.newStatements("my dog is called Biscuit, he's called Max"))
        assertEquals(listOf("he's called max"), ForgetMemoryMatcher.newStatements("my dog is called biscuit he's called max"))
        assertEquals(listOf("actually I live in Napier"), ForgetMemoryMatcher.newStatements("I live in Taupo, actually I live in Napier"))
        assertEquals(emptyList<String>(), ForgetMemoryMatcher.newStatements("my dog is called Biscuit. It's not true"))
        assertEquals("my dog is called Biscuit", ForgetMemoryMatcher.withoutReason("my dog is called Biscuit, because that's wrong"))
    }
}
