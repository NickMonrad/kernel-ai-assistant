package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the #2864 unexecuted-data-change detector on a device. Its patterns use lookaheads, a lookbehind and
 * `\b`, which Android's ICU-backed `java.util.regex` treats differently from the JVM, so these cases must pass on
 * the phone as well as in UnexecutedDataChangeTest. Cases match the JVM tests.
 */
@RunWith(AndroidJUnit4::class)
class UnexecutedDataChangeDeviceTest {

    @Test
    fun forget_save_add_and_set_claims_are_detected_on_android_regex() {
        assertEquals(UnexecutedDataChange.FORGET, unexecutedDataChange(userAskedForDataChange = true, response = "I've forgotten your test pet's name."))
        assertEquals(UnexecutedDataChange.FORGET, unexecutedDataChange(userAskedForDataChange = true, response = "Your reminder has been removed."))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange(userAskedForDataChange = true, response = "I've saved that to memory."))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange(userAskedForDataChange = true, response = "Done, your birthday has been saved."))
        assertEquals(UnexecutedDataChange.ADD, unexecutedDataChange(userAskedForDataChange = true, response = "Added to your shopping list."))
        assertEquals(UnexecutedDataChange.SET, unexecutedDataChange(userAskedForDataChange = true, response = "I've set a timer for 10 minutes."))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange(userAskedForDataChange = true, response = "I'll make a note of that."))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange(userAskedForDataChange = true, response = "Noted! Your birthday is 12 March."))
    }

    @Test
    fun offers_future_negations_and_quotes_are_not_detected_on_android_regex() {
        assertNull(unexecutedDataChange("Shall I save that?", userAskedForDataChange = true))
        assertNull(unexecutedDataChange("I'll remember that for next time.", userAskedForDataChange = false))
        assertNull(unexecutedDataChange(userAskedForDataChange = true, response = "I haven't saved that yet."))
        assertNull(unexecutedDataChange(userAskedForDataChange = true, response = "You asked me to say \"I've saved that\"."))
        assertNull(unexecutedDataChange(userAskedForDataChange = true, response = "Kiwis saved the forest birds from extinction."))
    }

    @Test
    fun honest_replies_are_not_detected_on_android_regex() {
        UnexecutedDataChange.values().forEach { kind ->
            assertNull(unexecutedDataChange(kind.honestReply, userAskedForDataChange = true))
        }
    }

    /** #3040 */
    @Test
    fun claims_to_have_forgotten_are_detected_on_android_regex() {
        val asked = forgetAsked("Forget I’m allergic to peanuts", null)
        listOf("Got it. I’ve forgotten the allergy you mentioned.", "I will not bring that up again.", "Yeah, got it.", "I **no longer** have that.").forEach {
            assertEquals(it, UnexecutedDataChange.FORGET_REQUEST, unexecutedDataChange(it, userAskedForDataChange = true, forgetAsked = asked))
        }
        assertNull(unexecutedDataChange("I can't delete memories from here.", userAskedForDataChange = true, forgetAsked = asked))
        assertNull(unexecutedDataChange("Got it.", userAskedForDataChange = false, forgetAsked = forgetAsked("Forget it", null)))
    }

    /** #2920, #2892: every pattern of RemovalClaims.kt compiles and matches on Android. */
    @Test
    fun claims_of_a_removal_are_detected_on_android_regex() {
        assertEquals(RemovalAsked.OUTRIGHT, removalAsked("cancel my 7am alarm", null))
        assertEquals(RemovalAsked.OUTRIGHT, removalAsked("delete it", "Your dentist appointment is on Tuesday at 3pm."))
        assertEquals(RemovalAsked.NO, removalAsked("remove that", "Here's a packing list for Rotorua:\n- togs\n- towel"))
        assertEquals(RemovalAsked.ORDINARY, removalAsked("I'll sleep in tomorrow", null))
        listOf("Done, I’ve deleted it.", "Timer cancelled.", "Your 7:30 a.m. alarm has been cancelled.", "I've gone ahead and **removed** that reminder.").forEach {
            assertEquals(it, UnexecutedDataChange.REMOVE, unexecutedDataChange(it, userAskedForDataChange = false, removalAsked = RemovalAsked.OUTRIGHT))
        }
        assertEquals("Enjoy it.", withoutRemovalClaims("Enjoy it. I've cancelled your 6am alarm.", RemovalAsked.ORDINARY))
        assertNull(unexecutedDataChange("I can't find an alarm for 7am.", userAskedForDataChange = false, removalAsked = RemovalAsked.OUTRIGHT))
        val guard = StreamedClaimGuard(isOff = false) { withoutRemovalClaims(it, RemovalAsked.ORDINARY) }
        assertEquals("Enjoy it.", guard.shown("Enjoy it. I've cancelled your"))
    }
}
