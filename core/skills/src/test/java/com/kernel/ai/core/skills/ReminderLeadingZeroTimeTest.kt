package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/**
 * Leading-zero times ("06:00", "0600", "oh six hundred", "six hundred hours") are explicit clock times in a reminder,
 * never a bare hour that asks morning or evening. Each form must read the same time as the spoken "6am" form.
 */
class ReminderLeadingZeroTimeTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 11, 27, 9, 0) })

    private fun reminderParams(input: String): Map<String, String> {
        val result = router.route(input)
        val matched = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            result,
            "Expected a direct reminder for '$input', got $result",
        ).intent
        assertEquals("add_reminder", matched.intentName, "Wrong intent for '$input'")
        return matched.params
    }

    @ParameterizedTest
    @CsvSource(
        "remind me to take the bins out at oh six hundred, remind me to take the bins out at 6am",
        "remind me to take the bins out at oh seven oh five, remind me to take the bins out at 7:05am",
        "remind me to take the bins out at oh six thirty, remind me to take the bins out at 6:30am",
        "remind me to take the bins out at six hundred hours, remind me to take the bins out at 6am",
        "remind me to take the bins out at 06:00, remind me to take the bins out at 6am",
        "remind me to take the bins out at 0600, remind me to take the bins out at 6am",
        "remind me tomorrow at oh six hundred to take the bins out, remind me tomorrow at 6am to take the bins out",
    )
    fun `leading zero and hundred hour forms read as the explicit clock`(input: String, explicit: String) {
        val expected = reminderParams(explicit)
        val actual = reminderParams(input)
        assertEquals(expected["time"], actual["time"], "Wrong time for '$input'")
        assertEquals(expected["day"], actual["day"], "Wrong day for '$input'")
    }
}
