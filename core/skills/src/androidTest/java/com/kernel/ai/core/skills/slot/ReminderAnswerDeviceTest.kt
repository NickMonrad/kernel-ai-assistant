package com.kernel.ai.core.skills.slot

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.RepeatWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** #2996: the patterns of [ReminderAnswer] and [RepeatWords] on Android ICU (see #1968). Mirrors rows of ReminderDateAnswerTest. */
@RunWith(AndroidJUnit4::class)
class ReminderAnswerDeviceTest {

    /** Tuesday 29 December 2026, 20:00. */
    private val now = LocalDateTime.of(2026, 12, 29, 20, 0)

    private fun read(answer: String): String {
        val schedule = parseReminderSlotReply(answer, "time", mapOf("item" to "ring mum"), now).schedule
        return listOfNotNull(schedule["day"], schedule["time"]?.removePrefix("0"), schedule[RepeatWords.PARAM]).joinToString(" ")
    }

    @Test
    fun answersWithOneClearClock() {
        val expected = mapOf(
            "5 march at 9am" to "5 March 9:00", "the 5th at 9" to "5th 9:00", "on 1/3 at 9am" to "1 March 9:00", "monday 4th at 9am" to "4th 9:00", "twenty first at 9am" to "21st 9:00",
            "tomorrow the 30th at 9am" to "30th 9:00", "20 january 7 30" to "20 January 19:30", "5 jan 10 30" to "5 January 10:30", "5 march at noon" to "5 March 12:00",
            "tomorrow at like 9" to "tomorrow 9:00", "thursday at 7 for bin night" to "thursday 19:00", "11 tomorrow night" to "tomorrow 23:00", "9am so I\u2019m not late" to "9:00",
            "930am" to "9:30", "tomorrow at 930" to "tomorrow 9:30", "9 p m" to "21:00", "7 30 p m" to "19:30", "half-past nine tomorrow" to "tomorrow 9:30", "10 to 8 pm" to "19:50",
            "the first bus at 9am" to "9:00", "remind me to ring mum at 5pm" to "17:00",
            "weekdays at 9am" to "tomorrow 9:00 weekdays", "every friday at 9" to "friday 9:00 every friday", "every day at 9am" to "9:00 every day", "fridays at 9am" to "friday 9:00 fridays",
        )
        assertEquals(expected, expected.mapValues { read(it.key) })
    }

    @Test
    fun unclearAnswersSetNothing() {
        val unclear = listOf(
            "20 percent", "room 9", "not 20", "cancel the 8pm one", "9 no 10", "what's the weather at 9", "I have 9 cats", "7 to 8 pm", "8pm or 9pm", "friday or saturday at 9",
            "friday next week at 9am", "monday 5th at 9am", "31/4 at 9am", "in march at 5",
        )
        assertEquals(unclear.associateWith { "" }, unclear.associateWith { read(it) })
        for (value in unclear) assertFalse(value, ReminderTimeValidator.validate("add_reminder", "time", value).isValid)
    }

    @Test
    fun repeatsInTheTask() {
        val reply = parseReminderSlotReply("water the ferns on tuesdays at 6pm", "item", emptyMap(), now)
        assertEquals(listOf("water the ferns", "tuesday", "on tuesdays"), listOf(reply.value, reply.schedule["day"], reply.schedule[RepeatWords.PARAM]))
    }

    @Test
    fun wordsThatEndTheTimeQuestion() {
        for (text in listOf("nah", "don't worry", "don\u2019t worry about it", "no thank you", "actually never mind")) assertTrue(text, isSlotCancelReply(text, "add_reminder", "time"))
        for (text in listOf("no", "nah 9am", "cancel the 5pm one")) assertFalse(text, isSlotCancelReply(text, "add_reminder", "time"))
        assertFalse(isSlotCancelReply("nah", "send_sms", "message"))
    }
}
