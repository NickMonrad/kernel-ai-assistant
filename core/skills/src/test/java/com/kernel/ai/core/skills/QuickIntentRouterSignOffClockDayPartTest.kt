package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * #2652 (pattern:signoff), #2654 (pattern:clock_idiom) and #2653 (pattern:daypart). Fresh phrasings from the pattern
 * catalogue, never hold-out rows.
 */
class QuickIntentRouterSignOffClockDayPartTest {

    private val router = QuickIntentRouter(
        intentContractRegistry = IntentContractRegistry(),
        clock = { LocalDateTime.of(2026, 12, 20, 9, 0) },
    )

    private fun params(input: String): Pair<String, Map<String, String>> {
        return when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName to result.intent.params
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName to result.intent.params
            else -> error("No intent for '$input': $result")
        }
    }

    // pattern:signoff: a trailing sign-off never ends up in a slot value.

    @Test
    fun `a reminder item drops a trailing sign-off after a non-verb`() {
        val (intent, p) = params("remind me to buy milk cheers")
        assertEquals("add_reminder", intent)
        assertEquals("buy milk", p["item"])
    }

    @Test
    fun `a reminder item drops a trailing ta`() {
        assertEquals("buy milk", params("remind me to buy milk ta").second["item"])
    }

    @Test
    fun `call and ring are not speech verbs, so their sign-off is dropped`() {
        assertEquals("call mum", params("remind me to call mum cheers").second["item"])
        assertEquals("ring Dave", params("remind me to ring Dave tomorrow cheers").second["item"])
    }

    @Test
    fun `a speech verb keeps the sign-off in the item`() {
        assertEquals("text mum thank you", params("remind me to text mum thank you").second["item"])
        assertEquals("tell Sam thanks", params("remind me to tell Sam thanks").second["item"])
    }

    @Test
    fun `a memory content keeps its words`() {
        val (intent, p) = params("save a memory that I like jazz mate")
        assertEquals("save_memory", intent)
        assertEquals("I like jazz mate", p["content"])
        assertEquals("I'm so sorry", params("note I'm so sorry").second["content"])
    }

    @Test
    fun `a sign-off that is the only object of a verb is kept`() {
        assertEquals("visit mate", params("remind me to visit mate").second["item"])
        assertEquals("visit my mate", params("remind me to visit my mate").second["item"])
    }

    @Test
    fun `an afternoon hour that cannot be placed asks rather than running`() {
        assertEquals("09:00", params("set an alarm for 9 this afternoon").second["bare_time"])
        assertEquals("11:00", params("set an alarm for 11 this arvo").second["bare_time"])
    }

    @Test
    fun `arvo maps in a wake phrase too, and the last day part after a correction wins`() {
        assertEquals("15:00", params("wake me at 3 this arvo").second["time"])
        assertEquals("6:30", params("wake me at half six this arvo no sorry morning").second["time"])
    }

    @Test
    fun `a sign-off word bound to a name is content`() {
        assertEquals("thank mate Tom", params("remind me to thank mate Tom").second["item"])
    }

    // pattern:clock_idiom: an idiomatic clock time with a day.

    @Test
    fun `quarter to six tomorrow in a reminder is 17 45 and keeps the day`() {
        val (intent, p) = params("remind me tomorrow at quarter to six to call mum")
        assertEquals("add_reminder", intent)
        assertEquals("call mum", p["item"])
        assertEquals("17:45", p["time"])
        assertEquals("tomorrow", p["day"])
    }

    @Test
    fun `quarter to six with the digit still reads the same`() {
        val p = params("remind me tomorrow at quarter to 6 to call mum").second
        assertEquals("17:45", p["time"])
        assertEquals("call mum", p["item"])
    }

    // pattern:daypart: arvo, first thing and this morning resolve to a time of day for an alarm.

    @Test
    fun `a bare hour this arvo is the afternoon`() {
        val (intent, p) = params("set an alarm for 3 this arvo")
        assertEquals("set_alarm", intent)
        assertEquals("15:00", p["time"])
    }

    @Test
    fun `a half hour word this arvo keeps the hour and is pm`() {
        assertEquals("15:30", params("set an alarm for half three this arvo").second["time"])
    }

    @Test
    fun `quarter to six this arvo is 17 45`() {
        assertEquals("17:45", params("set an alarm for quarter to 6 this arvo").second["time"])
    }

    @Test
    fun `first thing with an hour is the morning`() {
        assertEquals("7:00", params("set an alarm for 7 first thing").second["time"])
    }

    @Test
    fun `this morning at 7 is 7 00 with no label`() {
        val p = params("set an alarm for this morning at 7").second
        assertEquals("7:00", p["time"])
        assertFalse(p.containsKey("label"), "A day part is not a label: $p")
    }

    @Test
    fun `a bare hour with no day part still asks am or pm`() {
        val result = router.route("set an alarm for 5")
        assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
    }
}
