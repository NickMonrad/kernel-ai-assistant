package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2999: "half N" (digits or words) in the time position of a reminder or alarm sentence reads as "N:30", so each
 * sentence gives the same result as the same sentence with "5:30". Time position: after at / by / until / around, right
 * after a day, or before "tonight", "this evening" or "tomorrow morning". Messages, list items, amounts, and sentences
 * that are not reminders or alarms keep what was said. Where the "5:30" form does not give a reminder with its time, the
 * "half" form keeps its result from before this change (no sentence gets worse).
 */
class HalfTimeClauseSentenceTest {

    private fun describe(sentence: String, clock: String): String {
        val (h, m) = clock.split(":").map { it.toInt() }
        val at = LocalDate.of(2026, 11, 27).atTime(h, m)
        return when (val r = QuickIntentRouter(clock = { at }).route(sentence)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> "RegexMatch ${r.intent.intentName} ${r.intent.params.toSortedMap()}"
            is QuickIntentRouter.RouteResult.NeedsSlot ->
                "NeedsSlot ${r.intent.intentName} ${r.intent.params.toSortedMap()} missing=${r.missingSlot.name}"
            is QuickIntentRouter.RouteResult.FallThrough -> "FallThrough"
            else -> r::class.simpleName ?: "other"
        }
    }

    /** Frames where the "5:30" form gives a reminder or alarm with its time. */
    private val timedFrames = listOf(
        "remind me at {X} to feed the cat",
        "remind me tomorrow at {X} to feed the cat",
        "remind me to feed the cat at {X}",
        "set an alarm at {X}",
        "wake me at {X} tomorrow",
        "remind me by {X} to pay the bill",
        "set alarm at {X} tonight",
    )

    /** Each "half" sentence gives the same result as the "5:30" sentence, at 14:00 and 23:30. */
    @Test
    fun `half 5 and half five in a time position give the same result as 5 30`() {
        val mismatches = mutableListOf<String>()
        for (frame in timedFrames) for (clock in listOf("14:00", "23:30")) {
            val want = describe(frame.replace("{X}", "5:30"), clock)
            for (half in listOf("half 5", "half five")) {
                val got = describe(frame.replace("{X}", half), clock)
                if (got != want) mismatches += "'${frame.replace("{X}", half)}' at $clock: got $got, want $want"
            }
        }
        assertEquals(emptyList<String>(), mismatches)
    }

    /**
     * The gap forms: the "5:30" sentence does not give a timed reminder (#2999 follow-up issue), so the "half" sentence
     * keeps its result from before this change, at 14:00 and 23:30.
     */
    @Test
    fun `half 5 in a gap form keeps its result from before this change`() {
        val before = mapOf(
            "remind me on friday half 5 to call mum" to "NeedsSlot add_reminder {day=friday, item=call mum} missing=time",
            "remind me on friday half five to call mum" to "FallThrough",
            "remind me until half 5 to pay the bill" to "FallThrough",
            "remind me until half five to pay the bill" to "FallThrough",
            "remind me around half 5 to pay the bill" to "NeedsSlot add_reminder {item=pay the bill} missing=time",
            "remind me around half five to pay the bill" to "FallThrough",
            "remind me tomorrow half 5 to feed the cat" to "NeedsSlot add_reminder {day=tomorrow, item=feed the cat} missing=time",
            "remind me tomorrow half five to feed the cat" to "FallThrough",
            "remind me to call mum half 5 tonight" to "NeedsSlot add_reminder {item=call mum half 5 tonight} missing=time",
            "remind me to call mum half five tonight" to
                "NeedsSlot add_reminder {day=tonight, item=call mum half five} missing=time",
            "remind me to call mum half 5 this evening" to
                "NeedsSlot add_reminder {item=call mum half 5 this evening} missing=time",
            "remind me to call mum half five this evening" to
                "NeedsSlot add_reminder {day=tonight, item=call mum half five this evening} missing=time",
            "remind me to call mum half 5 tomorrow morning" to
                "NeedsSlot add_reminder {item=call mum half 5 tomorrow morning} missing=time",
            "remind me to call mum half five tomorrow morning" to
                "NeedsSlot add_reminder {day=tomorrow, day_part=morning, item=call mum half five} missing=time",
        )
        val changed = before.filter { (sentence, want) -> describe(sentence, "14:00") != want || describe(sentence, "23:30") != want }
        assertEquals(emptyMap<String, String>(), changed)
    }

    /** A fall-through keeps the user's words for the model, not the rewritten clock form. */
    @Test
    fun `a fall-through keeps the words the user said`() {
        val at = LocalDate.of(2026, 11, 27).atTime(14, 0)
        val result = QuickIntentRouter(clock = { at }).route("remind me until half 5 to pay the bill")
        assertEquals(QuickIntentRouter.RouteResult.FallThrough::class, result::class)
        assertEquals("remind me until half 5 to pay the bill", (result as QuickIntentRouter.RouteResult.FallThrough).input)
    }

    /** Sentences that are not a time position keep what was said, as before (measured on dev and this branch). */
    @Test
    fun `sentences where half 5 is not a time keep what was said`() {
        assertEquals(
            "RegexMatch send_sms {contact=Mary, message=I'll be there about half 5}",
            describe("text Mary I'll be there about half 5", "14:00"),
        )
        assertEquals(
            "RegexMatch add_to_list {item=half 5 cups of flour, list_name=shopping list, list_name_for_creation=shopping}",
            describe("add half 5 cups of flour to my shopping list", "14:00"),
        )
        assertEquals(
            "NeedsSlot add_reminder {item=buy half 5 kilo bags} missing=time",
            describe("remind me to buy half 5 kilo bags", "14:00"),
        )
        assertEquals(
            "NeedsSlot add_reminder {item=cut the pills in half 5 times} missing=time",
            describe("remind me to cut the pills in half 5 times", "14:00"),
        )
        assertEquals(
            "RegexMatch add_reminder {item=eat half, time=17:00}",
            describe("remind me to eat half at 5", "14:00"),
        )
        assertEquals(
            "NeedsSlot add_reminder {item=the half 5 train} missing=time",
            describe("remind me about the half 5 train", "14:00"),
        )
    }
}
