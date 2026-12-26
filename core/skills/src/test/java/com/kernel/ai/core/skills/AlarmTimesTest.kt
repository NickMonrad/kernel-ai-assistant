package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

/** #2726: two or three plain times in one alarm request. The routes are in the golden table (`alarms.*`). */
class AlarmTimesTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set an alarm at 7 a.m. and 8 p.m.|7 a.m.;8 p.m.",
            "Set an alarm for 6:45 AM and 7:15 AM.|6:45 AM;7:15 AM",
            "set an alarm for 7 and 8 pm|7 pm;8 pm",
            "set an alarm for 7 and 8am and 9pm|7 am;8 am;9 pm",
            "set an alarm for 12 and 1 am|12 am;1 am",
            "set an alarm for 7 and 8|7;8",
            "set an alarm for six thirty and seven am|six thirty am;seven am",
            "set an alarm for half six and seven|half six;seven",
            "set an alarm for 7am & 8pm|7 am;8 pm",
            "set an alarm for monday at 7am and 8am|7 am monday;8 am monday",
            "set an alarm for 7 tonight and 8 tomorrow morning|7 tonight;8 tomorrow morning",
            "i need to set alarms for 7am and for 8am please|7 am;8 am",
        ],
    )
    fun `each plain time is one alarm`(text: String, times: String) =
        assertEquals(times.split(";").map { "set an alarm for $it" }, AlarmTimes.split(text))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set an alarm for 7am", "set an alarm for 7am and 8 p.m. is dinner", "set an alarm for 7am and 8pm for dinner",
            "set an alarm for 7am and 8am every day", "set an alarm for 11 and 1 pm", "set an alarm for 7am and 7am",
            "set an alarm for 6am tomorrow and 7am", "set an alarm for 7am, 8am", "set an alarm for 7am or 8am",
            "set three alarms for 6am and 7am", "set an alarm for 5am, 6am, 7am and 8am", "set an alarm for 6 thirty and 7 am",
            "set an alarm for 7am on monday and tuesday", "set an alarm for 7 and 30", "set an alarm for 6 and a half hours",
            "set a timer for 5 and 10 minutes", "remind me at 7am and 8pm to take my pills", "cancel the alarm for 7am and 8pm",
        ],
    )
    fun `any other shape is left alone`(text: String) = assertNull(AlarmTimes.split(text))

    @Test
    fun `long input stays fast`() {
        val inputs = listOf("7 and ", "7am, ", "7am tomorrow and ", "seven ").map { "set an alarm for " + it.repeat(5_000) }
        assertTimeoutPreemptively(Duration.ofSeconds(2)) { inputs.forEach { assertNull(AlarmTimes.split(it)) } }
    }
}
