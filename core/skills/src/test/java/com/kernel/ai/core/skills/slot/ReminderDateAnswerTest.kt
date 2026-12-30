package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.RepeatWords
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** The answers to "What time should I remind you …?" and "What would you like me to remind you about?" (#2996, #3012). The clock is Tuesday 29 December 2026, 20:00. */
class ReminderDateAnswerTest {

    private val now = LocalDateTime.of(2026, 12, 29, 20, 0)
    private val manager = SlotFillerManager(IntentContractRegistry())

    private fun answer(slot: String, answer: String, params: Map<String, String> = emptyMap()): SlotFillResult {
        manager.startSlotFill("c", PendingSlotRequest("add_reminder", params, SlotSpec(slot, "When?")))
        return manager.onUserReply("c", answer, now = now)
    }

    private fun time(answer: String, vararg params: Pair<String, String>) = answer("time", answer, mapOf("item" to "ring mum") + params)

    private fun done(result: SlotFillResult) = assertInstanceOf(SlotFillResult.Completed::class.java, result).params

    private fun asked(result: SlotFillResult) = assertInstanceOf(SlotFillResult.NeedsMore::class.java, result).request

    @ParameterizedTest
    @CsvSource(
        "5 march at 9am,5 March,9:00",
        "the 5th at 9,5th,9:00",
        "on the 5th at 8am,5th,8:00",
        "on the fifth at eight,5th,8:00",
        "9 on the 5th,5th,9:00",
        "5th at 9,5th,9:00",
        "20 march at 5,20 March,17:00",
        "2nd of march at 5,2 March,17:00",
        "second of march at 5,2 March,17:00",
        "um the fifth of march at nine please,5 March,9:00",
        "on 1/3 at 9am,1 March,9:00",
        "the 20th at 9am,20th,9:00",
        "Sept 20 at 9am,20 September,9:00",
        "march 5 at half past 9,5 March,9:30",
        "5 march 9,5 March,9:00",
        "9am. 5 march.,5 March,9:00",
        "5 march @ 9am,5 March,9:00",
        "5 march at 1730,5 March,17:30",
        "5 march at noon,5 March,12:00",
        "5 march in the morning at 9,5 March,9:00",
        "friday 5 march at 9am,5 March,9:00",
        "5 march 2027 at 9,5 March 2027,9:00",
        "5 march at 12 at night,2027-03-06,0:00",
        "29 february at 9am,29 February,9:00",
        "friday 9am,friday,9:00",
        "9 on friday,friday,9:00",
        "weds at 5pm,wednesday,17:00",
        "tmrw at 9,tomorrow,9:00",
        "remind me tomorrow at 9,tomorrow,9:00",
        "tomorrow at 9 in the morning,tomorrow,9:00",
    )
    fun `an answer with a day and a clock sets both`(answer: String, day: String, time: String) {
        val p = done(time(answer))
        assertEquals(listOf(day, time, "ring mum"), listOf(p["day"], p["time"]?.removePrefix("0")?.let { if (it.startsWith(":")) "0$it" else it }, p["item"]))
    }

    @ParameterizedTest
    @CsvSource("march 5,5 March,", "1 March,1 March,", "5/3,5 March,", "20th,20th,", "the 5th please,5th,", "5 march in the morning,5 March,morning", "tomorrow morning,tomorrow,morning", "in the morning,,morning", "friday,friday,", "tomorrow at lunchtime,tomorrow,")
    fun `an answer without a clock keeps the day and asks the time`(answer: String, day: String?, part: String?) {
        val asked = asked(time(answer))
        assertEquals("time", asked.missingSlot.name)
        assertEquals(listOf(day, null, part), listOf(asked.existingParams["day"], asked.existingParams["time"], asked.existingParams["day_part"]))
        val p = done(manager.onUserReply("c", "9am", now = now))
        assertEquals(listOf(day, "9:00"), listOf(p["day"], p["time"]))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "no", "nah", "20 percent", "not 20", "not friday", "8pm or 9pm", "8 or 9", "in march at 5", "31st of april at 5", "31/4 at 9am", "thursday 5 march at 9am",
            "5 march and 6 march at 9am", "5 march or 6 march", "friday or saturday at 9", "friday next week at 9am", "room 9", "5 people", "cancel the 8pm one",
            "call me on 021 555 0199", "at lunchtime", "at work", "every weekday at 9am", "between 7 and 8", "later", "at 5 march",
        ],
    )
    fun `an answer that is not a day or a clock sets nothing and is asked again`(answer: String) {
        for (params in listOf(emptyMap(), mapOf("day" to "5 March"))) {
            val again = assertInstanceOf(SlotFillResult.InvalidSlot::class.java, answer("time", answer, mapOf("item" to "ring mum") + params)).request
            assertEquals(mapOf("item" to "ring mum") + params, again.existingParams, answer)
        }
    }

    @Test
    fun `an answer with an unread date is asked for the day too`() {
        val again = assertInstanceOf(SlotFillResult.InvalidSlot::class.java, time("in march at 5")).request
        assertTrue(again.missingSlot.promptTemplate.contains("Which day and what time"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["never mind", "no thanks", "cancel", "stop"])
    fun `a cancel word ends the question`(answer: String) {
        assertInstanceOf(SlotFillResult.Cancelled::class.java, time(answer))
    }

    @ParameterizedTest
    @CsvSource(
        "9am,9:00", "at 9am,9:00", "make it 9am,9:00", "yeah 9am thanks,9:00", "9am would be good,9:00", "9am for work,9:00", "'no, 9am',9:00", "9 a.m.,9:00", "0930,9:30", "20,20:00",
        "10 to 8 pm,19:50", "seven twenty one pm,19:21", "noon,12:00", "9 pm sharp,21:00", "set a reminder for 9am,9:00", "in 20 minutes,20:20",
    )
    fun `a clock alone is read as before`(answer: String, time: String) {
        assertEquals(time, done(time(answer))["time"])
    }

    @Test
    fun `a day given before stays, and a new day replaces it`() {
        assertEquals("5 March", done(time("9", "day" to "5 March"))["day"])
        assertEquals("friday", done(time("friday at 9am", "day" to "5 March"))["day"])
        assertEquals("2027-01-21", done(time("12", "day" to "20th", "day_part" to "night"))["day"])
    }

    @Test
    fun `an answer that repeats is set once and says so`() {
        val p = done(time("every friday at 9"))
        assertEquals(listOf("friday", "09:00", "every friday"), listOf(p["day"], p["time"], p[RepeatWords.PARAM]))
        assertEquals("every day", done(time("every day at 9am"))[RepeatWords.PARAM])
        val task = done(answer("item", "water the ferns on tuesdays at 6pm"))
        assertEquals(listOf("water the ferns", "tuesday", "18:00", "on tuesdays"), listOf(task["item"], task["day"], task["time"], task[RepeatWords.PARAM]))
    }

    @ParameterizedTest
    @CsvSource(
        "ring mum on 5 March at 9am,ring mum,5 March",
        "ring mum on friday 5 march at 9am,ring mum,5 March",
        "ring mum at 9am on 5 march,ring mum,5 March",
        "ring mum on the 20th at 9am,ring mum,20th",
        "pay the bill by 5 march at 9am,pay the bill,5 March",
        "book flights for 1 march tomorrow at 9am,book flights for 1 march,tomorrow",
        "check the 5 march booking at 9am,check the 5 march booking,",
        "take 1/2 a tablet at 9am,take 1/2 a tablet,",
        "change training to tuesdays at 9am,change training to tuesdays,",
    )
    fun `the task answer with a date and a clock`(answer: String, item: String, day: String?) {
        val p = done(answer("item", answer))
        assertEquals(listOf(item, day, "9:00"), listOf(p["item"], p["day"], p["time"]))
    }

    @ParameterizedTest
    @CsvSource(
        "ring mum on 1/3,ring mum,1 March",
        "ring mum on 5 march at lunchtime,ring mum on 5 march at lunchtime,5 March",
        "book flights for 1 March,book flights for 1 March,",
        "book flights for 1 March at 9am,book flights for 1 March,",
        "pay board from 5 march at 5pm,pay board from 5 march,",
        "pay the rego due on 5 march at 9am,pay the rego due on 5 march,",
        "tell mum I'm back on 5 march,tell mum I'm back on 5 march,",
        "call 3 people,call 3 people,",
        "email may,email may,",
    )
    fun `the task answer that leaves the time to ask`(answer: String, item: String, day: String?) {
        val asked = asked(answer("item", answer))
        assertEquals("time", asked.missingSlot.name)
        assertEquals(listOf(item, day, null), listOf(asked.existingParams["item"], asked.existingParams["day"], asked.existingParams["time"]))
    }

    @Test
    fun `a day or a time given before the task is not changed by its date`() {
        val tomorrow = mapOf("day" to "tomorrow", "time" to "9:00")
        assertEquals(tomorrow + ("item" to "book flights for 1 March"), done(answer("item", "book flights for 1 March", tomorrow)))
    }

    @Test
    fun `a date that does not exist is asked again`() {
        for (answer in listOf("ring mum on 31 april at 9am", "ring mum on thursday 5 march at 9am")) {
            val asked = asked(answer("item", answer))
            assertEquals("item" to emptyMap<String, String>(), asked.missingSlot.name to asked.existingParams, answer)
        }
    }

    @ParameterizedTest
    @CsvSource("5 March,true", "the 5th,true", "2 March 2027,true", "31 April,false", "5 percent,false")
    fun `the alarm day question takes a date without a year`(value: String, isValid: Boolean) {
        assertEquals(isValid, AlarmDayValidator.validate("set_alarm", "day", value).isValid)
    }
}
