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
}
