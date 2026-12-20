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
        assertEquals(UnexecutedDataChange.FORGET, unexecutedDataChange("I've forgotten your test pet's name."))
        assertEquals(UnexecutedDataChange.FORGET, unexecutedDataChange("Your reminder has been removed."))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange("I've saved that to memory."))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange("Your date of birth has been saved."))
        assertEquals(UnexecutedDataChange.ADD, unexecutedDataChange("Added to your shopping list."))
        assertEquals(UnexecutedDataChange.SET, unexecutedDataChange("I've set a timer for 10 minutes."))
    }

    @Test
    fun offers_future_negations_and_quotes_are_not_detected_on_android_regex() {
        assertNull(unexecutedDataChange("Shall I save that?"))
        assertNull(unexecutedDataChange("I'll remember that for next time."))
        assertNull(unexecutedDataChange("I haven't saved that yet."))
        assertNull(unexecutedDataChange("You asked me to say \"I've saved that\"."))
        assertNull(unexecutedDataChange("Kiwis saved the forest birds from extinction."))
    }

    @Test
    fun honest_replies_are_not_detected_on_android_regex() {
        UnexecutedDataChange.values().forEach { kind ->
            assertNull(unexecutedDataChange(kind.honestReply))
        }
    }
}
