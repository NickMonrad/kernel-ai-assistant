package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3326, #3199: how people ask for an alarm to move. The clock is Friday 1 January 2027, 09:00. */
class AlarmChangeRouterTest {

    private val now = LocalDateTime.of(2027, 1, 1, 9, 0)
    private val router = QuickIntentRouter(clock = { now })

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> result.intent.intentName + result.intent.params.toSortedMap().takeIf { it.isNotEmpty() && result.intent.intentName == "change_alarm" }?.let { " $it" }.orEmpty()
        is RouteResult.NeedsSlot -> "ask ${result.intent.intentName}"
        is RouteResult.Clauses -> result.clauses.joinToString(" + ") { show(it.result) }
        else -> "model"
    }

    private fun outcome(phrase: String) = show(router.route(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "change that alarm to eleven|{last=true, new_bare_time=11:00}",
            "change the half past ten alarm to eleven|{new_bare_time=11:00, old_time=10:30, old_time_ambiguous=true}",
            "move my 6am alarm to 8|{new_bare_time=08:00, old_time=6:00}",
            "Hey Jandal, move my 6am alarm to 8 please|{new_bare_time=08:00, old_time=6:00}",
            "can you please change my 6 a. m. alarm to 7 30|{new_bare_time=07:30, old_time=6:00}",
            "make my 6am alarm 8|{new_bare_time=08:00, old_time=6:00}",
            "make my alarm 7:30 instead|{new_bare_time=07:30}",
            "make my alarm go off at 7am|{time=7:00}",
            "push my alarm back to 8|{new_bare_time=08:00}",
            "push back my alarm to 8|{new_bare_time=08:00}",
            "bring my 7am alarm forward to 6:30|{new_bare_time=06:30, old_time=7:00}",
            "change my gym alarm to 7am|{label=gym, time=7:00}",
            "change my alarm called gym to 7am|{label=gym, time=7:00}",
            "shift my wake up alarm to 6:45|{label=wake up, new_bare_time=06:45}",
            "change my alarm from 6 to 7|{new_bare_time=07:00, old_time=06:00, old_time_ambiguous=true}",
            "change my alarm from quarter to 8 to 9|{new_bare_time=09:00, old_time=07:45, old_time_ambiguous=true}",
            "set my 6am alarm to 7am|{old_time=6:00, time=7:00}",
            "set that alarm to 8am|{last=true, time=8:00}",
            "I need to change my alarm to 7am|{time=7:00}",
            "change my alarm to noon|{time=12:00}",
            "move tomorrow's alarm to 9|{new_bare_time=09:00, old_day=tomorrow}",
            "move my alarm to saturday|{day=saturday}",
            "move my alarm to 8am tomorrow|{day=tomorrow, time=8:00}",
            "move my alarm to 8am on the 5th of january|{day=2027-01-05, time=8:00}",
            "move my alarm to the 5th of january|{day=2027-01-05}",
            "move my alarm to 8am the day after tomorrow|{day=sunday, time=8:00}",
            "change my next alarm to 8am|{next=true, time=8:00}",
            "change my 6am alarm|{old_time=6:00}",
        ],
    )
    fun `an alarm moves to the time that was said`(phrase: String, expected: String) = assertEquals("change_alarm $expected", outcome(phrase))

    @ParameterizedTest
    @ValueSource(strings = ["change my alarm", "push my alarm back half an hour", "push my alarm back by 30 minutes", "make my alarm earlier", "delay my alarm by an hour"])
    fun `without a new time it is asked`(phrase: String) = assertEquals("change_alarm", outcome(phrase))

    /** "Back 15" is 15 minutes, not 3 pm: it is asked, as "back 15 minutes" is. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "push my alarm back 15", "push my alarm back 10", "push back my alarm 15", "delay my alarm by 10", "delay my alarm by fifteen", "bring my alarm forward 15",
            "move my alarm up 10", "shift my alarm 15", "push my alarm 20", "bump my alarm 5", "postpone my alarm 30", "push my alarm back twenty five",
            "push my alarm back by 15", "move my alarm 15", "push my alarm back 15 minutes",
        ],
    )
    fun `a bare amount is no clock time`(phrase: String) = assertEquals("change_alarm", outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "push my alarm back to 8|{new_bare_time=08:00}", "push my alarm back till 9|{new_bare_time=09:00}", "delay my alarm until 8|{new_bare_time=08:00}",
            "push my alarm back 8:15|{new_bare_time=08:15}", "push my alarm back 8am|{time=8:00}", "shift my alarm to 15|{time=15:00}",
            "push my 7am alarm back ten|{old_time=7:00}", "push my alarm back 15 tomorrow|{old_day=tomorrow}", "set my 7am alarm for 8am|{old_time=7:00, time=8:00}",
            "put alarm back to 7|{new_bare_time=07:00}",
        ],
    )
    fun `a time after to, or a whole time, is a time`(phrase: String, expected: String) = assertEquals("change_alarm $expected", outcome(phrase))

    @ParameterizedTest
    @ValueSource(strings = ["set my 7am alarm for 7am tomorrow", "set 7 am alarm for monday at 7am", "set my 7am alarm for 7am"])
    fun `these set an alarm, as before`(phrase: String) = assertTrue("set_alarm" in outcome(phrase), outcome(phrase))

    @ParameterizedTest
    @ValueSource(strings = ["push it back 15", "push that 10", "move it up 15", "push it back by 15", "push it back 15 minutes"])
    fun `a bare amount right after an alarm was set asks for the time`(phrase: String) = assertEquals(mapOf("last" to "true"), AlarmChange.readFollowUp(phrase, now))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "cancel my 6am alarm and set one for 8|{new_bare_time=08:00, old_time=6:00, replace=true}",
            "Cancel my 6am alarm. Set one for 8am.|{old_time=6:00, replace=true, time=8:00}",
            "cancel my 6am alarm, set one for 8am|{old_time=6:00, replace=true, time=8:00}",
            "turn off my 6am alarm and then set a new one for 8am|{old_time=6:00, replace=true, time=8:00}",
            "delete my 6am alarm and make it 8|{new_bare_time=08:00, old_time=6:00, replace=true}",
            "cancel my alarm for 6am and set another one for 8am|{old_time=6:00, replace=true, time=8:00}",
            "cancel my gym alarm and set one for 8am|{label=gym, replace=true, time=8:00}",
        ],
    )
    fun `cancel it and set one is one change`(phrase: String, expected: String) = assertEquals("change_alarm $expected", outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "move my alarm to 8am and turn on the torch|change_alarm {time=8:00} + toggle_flashlight_on",
            "turn on the torch and move my alarm to 8am|toggle_flashlight_on + change_alarm {time=8:00}",
            "move my alarm to 8am, turn on the torch|change_alarm {time=8:00} + toggle_flashlight_on",
            "cancel my 6am alarm and set one for 8am and turn on the torch|change_alarm {old_time=6:00, replace=true, time=8:00} + toggle_flashlight_on",
            "cancel my 6am alarm and set an alarm for 8am|cancel_alarm + set_alarm",
            "cancel my 6am alarm and set a timer for 5 minutes|cancel_alarm + set_timer",
        ],
    )
    fun `beside another request`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set an alarm for 8|ask set_alarm", "set another alarm for 8|ask set_alarm", "set an alarm for 8 too|ask set_alarm", "set one more alarm for 8am|set_alarm",
            "set my alarm for 8|ask set_alarm", "make my alarm for 8|ask set_alarm", "make another alarm for 7pm|set_alarm", "set my gym alarm for 6am|set_alarm", "set that alarm for 8am|set_alarm",
            "set my alarm to 7am|model", "make alarm 7am|model", "make alarm 7:30|model", "wake me at 8 instead|set_alarm", "cancel my 6am alarm|cancel_alarm", "cancel all my alarms|cancel_alarm",
            "change my alarm sound|model", "change the alarm tone to birds|model", "make my alarm louder|model", "change my alarm to weekdays|model", "change my alarm name to gym|model",
            "change all my alarms to 8|model", "move my alarm clock to the bedroom|model", "change the alarm code to 4417|model", "change my smoke alarm to 7|model",
            "don't change my alarm to 7am|model", "should i change my alarm to 7am|model", "how do i change my alarm to 7am|model", "i changed my alarm to 7am|model",
            "move my alarm to 8am if it rains|model", "if it rains move my alarm to 8am|model", "change my alarm to 7am every day|model",
            "remind me to change my alarm to 7am|ask add_reminder", "set an alarm for 8am to move the car|set_alarm", "text Aroha move the alarm to 8|model",
            "change my timer to 10 minutes|model", "move my meeting to 8am|model", "make that 8 instead|model", "change it to 8|model",
        ],
    )
    fun `other requests stay as they were`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @Test
    fun `a change that is taken back does nothing`() {
        assertEquals("", outcome("move my alarm to 8am. no, don't"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["make that 8 instead", "make it 8", "no, change it to 8", "actually make that 8", "Move it to 8 please"])
    fun `right after an alarm was set, that is the alarm`(phrase: String) =
        assertEquals(mapOf("last" to "true", "new_bare_time" to "08:00"), AlarmChange.readFollowUp(phrase, now))

    @ParameterizedTest
    @ValueSource(strings = ["make it louder", "make it 5 minutes", "make that a habit", "change it", "set an alarm for 8", "what about 8", "make it weekdays"])
    fun `other words after an alarm was set are no change`(phrase: String) = assertNull(AlarmChange.readFollowUp(phrase, now))

    @Test
    fun `only the app's own confirmation counts as an alarm that was set`() {
        assertTrue(AlarmChange.saysAlarmIsSet("Alarm set for Sat 2 Jan at 7:00 am."))
        assertTrue(AlarmChange.saysAlarmIsSet("Moved your 6:00 am alarm to 8:00 am."))
        assertTrue(AlarmChange.saysAlarmIsSet("You have no alarms on, so there was nothing to cancel. Alarm set for Sat 2 Jan at 7:00 am."))
        assertFalse(AlarmChange.saysAlarmIsSet("Is your alarm set for 7?"))
        assertFalse(AlarmChange.saysAlarmIsSet("Timer set for 5 minutes."))
    }

    @Test
    fun `a message in other words still asks for a change, so the model may not add or cancel one`() {
        assertTrue(AlarmChange.asksForChange("Could you maybe shift the alarm a touch, say 8am?"))
        for (other in listOf("set an alarm for 8", "move my meeting and set another alarm for 8", "don't move my alarm", "change my alarm sound", "if it rains change my alarm", "cancel my alarm", null)) {
            assertFalse(AlarmChange.asksForChange(other), other)
        }
        assertEquals(
            mapOf("old_time" to "6:00", "time" to "08:00"),
            AlarmChange.fromModelCall("Could you maybe shift my 6am alarm a touch, say 8am?", "set_alarm", mapOf("intent_name" to "set_alarm", "time" to "08:00", "label" to "x"), now),
        )
        assertEquals(
            mapOf("old_time" to "06:00"),
            AlarmChange.fromModelCall("Could you maybe shift my alarm a touch?", "cancel_alarm", mapOf("time" to "06:00"), now),
        )
    }

    @Test
    fun `a model may move an alarm only when an alarm was spoken of and nothing says not to`() {
        assertTrue(AlarmChange.mayModelChange("nudge the alarm over to 8am", null))
        assertTrue(AlarmChange.mayModelChange("make it a bit later, say 8am", "Alarm set for Sat 2 Jan at 7:00 am."))
        assertFalse(AlarmChange.mayModelChange("make it a bit later, say 8am", "Your meeting is at 7."))
        for (no in listOf("don't change my alarm to 7am", "should i change my alarm to 7am", "move my alarm to 8am if it rains")) assertFalse(AlarmChange.mayModelChange(no, null), no)
    }
}
