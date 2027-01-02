package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** #3208: the patterns for leaked notes and calls under Android's ICU regex engine, also on long texts. */
@RunWith(AndroidJUnit4::class)
class LeakedNotesDeviceTest {

    @Test
    fun aNoteAndACallAreRemoved() {
        for (leak in listOf("[System: I need to load the skill first.]", "[System: Alarms have been set.]", "(System: Alarms have been set.)", "System: Alarms have been set.", "[System: saveMemory \u2014 User paints.]", "**System:** saveMemory \u2014 User paints.", "System saveMemory \u2014 User paints.")) assertEquals("Hi. Bye.", withoutLeakedNotes("Hi. $leak Bye."))
        assertEquals("Hi. Bye.", withoutLeakedCalls("Hi. runIntent(intentName = \"set_alarm\") Bye."))
        assertEquals("Hi.", withoutStreamedLeaks("Hi. [System: sav"))
        assertEquals("[System::Attribute]", withoutLeakedNotes("[System::Attribute]"))
    }

    @Test(timeout = 10_000)
    fun aLongTextIsFastAndDoesNotOverflow() {
        for (part in listOf("[", "*_", "System ", "[System: ", "save_memory(", "a", "well, ")) {
            val text = part.repeat(20_000)
            withoutLeakedNotes(text)
            withoutLeakedCalls(text)
            withoutStreamedLeaks(text)
        }
    }

    @Test
    fun theStartOfAReplyIsReadOnTheDevice() {
        for (text in listOf("Morena,", "Morena, Sam.", "Kia ora! Once", "M\u0101rena")) assertEquals(text, true, saysNothingYet(text))
        for (text in listOf("Morena, Sam. Once upon a time", "Yes.")) assertEquals(text, false, saysNothingYet(text))
    }
}
