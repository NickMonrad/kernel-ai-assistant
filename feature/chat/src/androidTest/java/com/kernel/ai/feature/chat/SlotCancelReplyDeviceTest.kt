package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.slot.ReminderTimeValidator
import com.kernel.ai.core.skills.slot.isSlotCancelReply
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #2413 on a device: the cancel-word pattern in `isSlotCancelReply` runs on Android's ICU-backed `java.util.regex`,
 * while the JVM unit tests use the JDK engine. A construct that behaves differently only on ICU passes the JVM
 * tests and fails here. One input per rule: a whole-message cancel, a cancel with a trailing courtesy, and the
 * partial phrases that must keep the question open.
 */
class SlotCancelReplyDeviceTest {

    @Test
    fun whole_message_cancel_words_cancel_on_android_regex() {
        assertTrue(isSlotCancelReply("stop"))
        assertTrue(isSlotCancelReply("Never mind"))
        assertTrue(isSlotCancelReply("no, cancel please"))
        assertTrue(isSlotCancelReply("forget it!"))
    }

    @Test
    fun partial_phrases_do_not_cancel_on_android_regex() {
        assertFalse(isSlotCancelReply("cancel the 5pm one"))
        assertFalse(isSlotCancelReply("stop at the bakery"))
        assertFalse(isSlotCancelReply("stopwatch"))
        assertFalse(isSlotCancelReply("no"))
    }

    @Test
    fun reminder_time_validator_accepts_spoken_clock_forms_on_android_regex() {
        assertTrue(ReminderTimeValidator.validate("add_reminder", "time", "9:30am").isValid)
        assertTrue(ReminderTimeValidator.validate("add_reminder", "time", "9.30 pm").isValid)
        assertTrue(ReminderTimeValidator.validate("add_reminder", "time", "930am").isValid)
        assertTrue(ReminderTimeValidator.validate("add_reminder", "time", "12am").isValid)
        assertFalse(ReminderTimeValidator.validate("add_reminder", "time", "banana").isValid)
    }
}
