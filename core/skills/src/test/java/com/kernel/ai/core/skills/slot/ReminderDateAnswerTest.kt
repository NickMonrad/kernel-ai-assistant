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
        // Words that do not matter (review of #3349).
        "tomorrow maybe 9,tomorrow,9:00", "tomorrow at like 9,tomorrow,9:00", "tomorrow 8am before school,tomorrow,8:00",
        // A day before the clock, and the words of the task with a number after the clock (review of #3349).
        "friday at 9am with 2 kids,friday,9:00", "tomorrow 9am for two people,tomorrow,9:00", "on the 5th at 9am for 2 people,5th,9:00", "friday 9am for 3 of us,friday,9:00", "thursday at 7 for bin night,thursday,19:00",
        "friday bin night at 7,friday,19:00", "first thing tomorrow at 9,tomorrow,9:00", "how about 9 tomorrow morning,tomorrow,9:00", "the 5th maybe at 9,5th,9:00",
        "tomorrow's 9am,tomorrow,9:00", "11 tomorrow night,tomorrow,23:00", "7 on thursday night,thursday,19:00", "friday after 5pm,friday,17:00",
        // Minutes without a colon.
        "tomorrow 930am,tomorrow,9:30", "tomorrow at 930,tomorrow,9:30", "5 march 930am,5 March,9:30", "830 tomorrow morning,tomorrow,8:30",
        // The number after the day and month is a clock.
        "20 january 7 30,20 January,19:30", "5 jan 10 30,5 January,10:30", "20 january 7 30 pm,20 January,19:30", "the fifth of january 7 30,5 January,19:30",
        "jan 5 10 30,5 January,10:30", "5 january 27 at 9am,5 January 2027,9:00", "jan 5 27 at 9am,5 January 2027,9:00",
        // A day and a date that agree.
        "monday 4th at 9am,4th,9:00", "friday 1st at 9am,1st,9:00", "twenty first at 9am,21st,9:00", "tomorrow the 30th at 9am,30th,9:00", "tomorrow wednesday at 9am,tomorrow,9:00",
        "half-past nine tomorrow,tomorrow,9:30",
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
            "no", "20 percent", "not 20", "not friday", "8pm or 9pm", "8 or 9", "in march at 5", "31st of april at 5", "31/4 at 9am", "thursday 5 march at 9am",
            "5 march and 6 march at 9am", "5 march or 6 march", "friday or saturday at 9", "friday next week at 9am", "room 9", "5 people", "cancel the 8pm one",
            "call me on 021 555 0199", "at lunchtime", "at work", "between 7 and 8", "later", "at 5 march",
            "9 no 10", "what's the weather at 9", "what's the weather at 9pm", "I have 9 cats", "at 9 mill road", "9% of it", "9am isn't good", "9am, actually 10am", "9am or 10am", "9am or 10", "9am actually 10", "9am 10", "9pm not am", "9am on friday not saturday",
            "9am make it 10", "9am I mean 10", "9am sorry make it 10", "9am actually make it 10", "9am or maybe 10", "9am or about 10", "nine am make it ten",
            "9:30 make it 10", "9am in 3 months", "9am in 2 weeks", "9am on 5 and 6 march",
            "7 to 8 pm", "6 to 7 pm", "2 to 3 pm", "friday 7 to 8 pm", "7pm to 8pm", "7-8pm", "monday 5th at 9am", "today the 30th at 9am", "tomorrow friday at 9am",
            "turn on the lights at 9", "remind me to feed the dog at 5pm", "9am every other friday", "xmas at 9am",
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
    @ValueSource(strings = ["never mind", "no thanks", "cancel", "stop", "no thank you", "nah", "nope", "don't worry", "don\u2019t worry about it", "actually never mind"])
    fun `a cancel word ends the question`(answer: String) {
        assertInstanceOf(SlotFillResult.Cancelled::class.java, time(answer))
    }

    @Test
    fun `nah and don't worry can be a message, so they end only the time question`() {
        for (text in listOf("nah", "don't worry")) {
            assertEquals(false, isSlotCancelReply(text))
            assertEquals(false, isSlotCancelReply(text, "send_sms", "message"))
        }
    }

    @ParameterizedTest
    @CsvSource(
        "like 9,09:00", "hmm 9am,9:00", "I reckon 9,09:00", "nah 9am,9:00", "wait 10am,10:00", "can you do 9am,9:00", "9am if you can,9:00", "9 on the dot,09:00", "9am before work,9:00",
        "9am so I'm not late,9:00", "first thing at 9,09:00", "9 instead,09:00", "will 9 do,09:00", "9 with the kids,09:00", "the first bus at 9am,9:00", "remind me to ring mum at 5pm,17:00", "remind me about it at 9am,9:00",
        "9am for two people,9:00", "9am with 2 kids,9:00", "9am for 3 of us,9:00", "5pm at level 5,17:00", "5pm on the 5th floor,17:00", "exactly 9,09:00",
        "930am,9:30", "930,09:30", "at 930,09:30", "745pm,19:45", "after 5pm,17:00", "5 to 8,07:55", "10 to 8,07:50", "20 to 8,07:40", "7 to 8,19:00", "does 9am work,9:00", "9 p m,21:00", "7 30 p m,19:30", "half-past nine,09:30",
    )
    fun `other words do not matter when there is one clear clock`(answer: String, time: String) {
        assertEquals(time, done(time(answer))["time"])
    }

    @ParameterizedTest
    @CsvSource(
        "weekdays at 9am,29,tomorrow,9:00", "every weekday at 9am,29,tomorrow,9:00", "weekday at 9am,29,tomorrow,9:00", "weekdays at 9pm,29,today,21:00", "monday to friday at 9am,29,tomorrow,9:00",
        "weekdays at 9am,1,monday,9:00", "weekdays at 9pm,1,today,21:00", "weekdays at 9am,2,monday,9:00", "weekdays at 9am,3,tomorrow,9:00",
    )
    fun `weekdays are set once on the next weekday`(answer: String, dayOfMonth: Int, day: String, time: String) {
        val at = if (dayOfMonth == 29) now else LocalDateTime.of(2027, 1, dayOfMonth, 20, 0)
        manager.startSlotFill("c", PendingSlotRequest("add_reminder", mapOf("item" to "ring mum"), SlotSpec("time", "When?")))
        val p = done(manager.onUserReply("c", answer, now = at))
        assertEquals(listOf(day, time, answer.substringBefore(" at")), listOf(p["day"], p["time"], p[RepeatWords.PARAM]))
    }

    @ParameterizedTest
    @ValueSource(strings = ["09:0", "9:5", "09:00:00", "21:00", "930am", "9.30 pm"])
    fun `a time from a direct command is valid`(value: String) {
        assertTrue(ReminderTimeValidator.validate("add_reminder", "time", value).isValid)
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
