package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.router.RouterGolden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * pattern:self_correction (#2659): the last value wins for a time slot. A value-only correction after "no sorry", "I mean"
 * or "actually" replaces the time before the marker. Payloads and every other intent keep the user's words.
 */
class RouterCorrectionsTest {

    /** The router as the app builds it (SkillsModule): the contract registry turns a bare hour into a NeedsSlot. */
    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    /** The clock time an alarm or timer result holds: a complete match's time, or a bare hour's pending bare_time. */
    private fun clockOf(result: RouteResult): String? = when (result) {
        is RouteResult.RegexMatch -> result.intent.params["time"] ?: result.intent.params["bare_time"]
        is RouteResult.NeedsSlot -> result.intent.params["bare_time"]
        else -> null
    }

    /** [input] routes the same as [expected] said alone. */
    private fun assertRoutesLike(expected: String, input: String) {
        assertEquals(
            RouterGolden.describe(router.route(expected)),
            RouterGolden.describe(router.route(input)),
            "\"$input\" should route as \"$expected\"",
        )
    }

    /**
     * [input] routes exactly as it does on the plain (uncorrected) route. With [checkResolve], the resolver leaves it as typed
     * too; a payload may be resolved (its text is never used, because only a time intent accepts a correction).
     */
    private fun assertUnchanged(input: String, checkResolve: Boolean = true) {
        if (checkResolve) assertEquals(input.trim(), RouterCorrections.resolve(input))
        assertEquals(
            RouterGolden.describe(router.routeSingleUncorrected(input)),
            RouterGolden.describe(router.route(input)),
            "\"$input\" must route as typed",
        )
    }

    // ── time slots are corrected ────────────────────────────────────────────

    @Test
    fun `no sorry replaces the alarm time with the value after it`() {
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6 no sorry 7"))
        assertRoutesLike("set an alarm for 7", "set an alarm for 6 no sorry 7")
    }

    @Test
    fun `actually with make it replaces a spoken timer duration and keeps its unit`() {
        assertEquals("set a timer for 15 minutes", RouterCorrections.resolve("set a timer for ten minutes actually make it fifteen"))
        assertRoutesLike("set a timer for 15 minutes", "set a timer for ten minutes actually make it fifteen")
    }

    @Test
    fun `I mean replaces a digit duration with a duration that has its own unit`() {
        assertEquals("set a timer for 10 minutes", RouterCorrections.resolve("set a timer for 5 minutes, I mean 10 minutes"))
    }

    @Test
    fun `I mean with a comma before the value replaces the duration`() {
        assertRoutesLike("set a timer for 10 minutes", "set a timer for 5 minutes, I mean, 10")
    }

    @Test
    fun `i mean in lower case replaces a reminder time`() {
        assertRoutesLike("remind me to buy eggs at 7", "remind me to buy eggs at 6 i mean 7")
    }

    @Test
    fun `the whole clock value is replaced, not its fraction`() {
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6.30 actually 7"))
        assertRoutesLike("set an alarm for 7", "set an alarm for 6.30 actually 7")
    }

    @Test
    fun `the meridiem of the replaced value is kept when the correction has none`() {
        assertEquals("set an alarm for 8am", RouterCorrections.resolve("set an alarm for 7:30am actually 8"))
        assertRoutesLike("set an alarm for 8am", "set an alarm for 7:30am actually 8")
    }

    @Test
    fun `the meridiem of the correction is used when it has one`() {
        assertEquals("set an alarm for 7pm", RouterCorrections.resolve("set an alarm for 6 no sorry 7pm"))
        assertRoutesLike("set an alarm for 7pm", "set an alarm for 6 no sorry 7pm")
    }

    @Test
    fun `a correction keeps the meridiem of the value it replaces`() {
        assertEquals("set an alarm for 8am", RouterCorrections.resolve("set an alarm for 7am no sorry 8"))
        assertRoutesLike("set an alarm for 8am", "set an alarm for 7am no sorry 8")
    }

    @Test
    fun `the last marker wins when two corrections are said`() {
        assertEquals("set an alarm for 8", RouterCorrections.resolve("set an alarm for 6 no sorry 7 actually 8"))
    }

    @Test
    fun `a correction inside a joined request replaces only its own clause time`() {
        val result = router.route("add milk to my shopping list and set a timer for 10 minutes actually 15")
        val clauses = assertInstanceOf(RouteResult.Clauses::class.java, result)
        assertEquals(
            RouterGolden.describe(router.route("set a timer for 15 minutes")),
            RouterGolden.describe(clauses.clauses.last().result),
        )
    }

    // ── non-time payloads and ambiguous shapes stay as typed ────────────────

    @Test
    fun `a text body keeps the words the user said`() {
        assertUnchanged("text Sam I'll be there at 6 I mean 7", checkResolve = false)
    }

    @Test
    fun `an email body keeps the words the user said`() {
        assertUnchanged("email Jo the meeting is at 3 I mean 4", checkResolve = false)
    }

    @Test
    fun `a memory keeps the words the user said`() {
        assertUnchanged("remember my pin is 4 actually 5", checkResolve = false)
    }

    @Test
    fun `a note keeps the words the user said`() {
        assertUnchanged("note that the score was 3 no sorry 4", checkResolve = false)
    }

    @Test
    fun `a media query keeps the words the user said`() {
        assertUnchanged("play track 3 no sorry 4", checkResolve = false)
    }

    @Test
    fun `a call keeps the number the user said`() {
        assertUnchanged("call 021 555 12 actually 13", checkResolve = false)
    }

    @Test
    fun `a label with no before the value is not a time slot`() {
        assertUnchanged("set an alarm for 7 for no one actually 8")
    }

    @Test
    fun `a label that ends in one is not a time slot`() {
        assertUnchanged("set a timer for 5 minutes for the big one actually 10")
    }

    @Test
    fun `one inside a list item is not a value`() {
        assertUnchanged("add one apple to my shopping list actually two")
    }

    @Test
    fun `a calculation keeps its words`() {
        assertUnchanged("what's 5 times 6 actually 7")
    }

    @Test
    fun `a reminder whose value is not at the end before the marker is ambiguous and stays as typed`() {
        assertUnchanged("remind me at 5 to take 2 pills actually 6")
    }

    @Test
    fun `actually as a sentence adverb is not a correction`() {
        assertUnchanged("actually, what's the weather")
    }

    @Test
    fun `I mean as a phrase after a command is not a value correction`() {
        assertUnchanged("remind me to call Mum, I mean it")
    }

    @Test
    fun `actually in a note is not a correction`() {
        assertUnchanged("note that I actually like coffee")
    }

    @Test
    fun `a paste over the paste limit is never corrected`() {
        val input = "set an alarm for 6 no sorry 7 " + "x ".repeat(RouterClauses.PASTE_CHARS)
        assertEquals(input.trim(), RouterCorrections.resolve(input))
    }

    @Test
    fun `a long run of spaces before a marker is linear`() {
        val input = "set an alarm for 6" + " ".repeat(20_000) + "actually" + " ".repeat(20_000) + "x"
        val started = System.nanoTime()
        RouterCorrections.resolve(input)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 200, "resolve took $elapsedMs ms")
    }

    // ── round 2: a correction never rebuilds a reminder's item text, and never accepts an invalid time ──

    @Test
    fun `a corrected value inside a reminder item is not applied to the item`() {
        assertUnchanged("remind me at 9 to email Bob that the meeting is at 3 actually 4", checkResolve = false)
    }

    @Test
    fun `a corrected value inside a dated reminder item is not applied to the item`() {
        assertUnchanged("remind me on Friday at 9 to book the table for 6 actually 8", checkResolve = false)
    }

    @Test
    fun `a corrected duration inside a reminder about a timer is not applied to the item`() {
        assertUnchanged("remind me to tell Sam the timer is for 5 minutes actually 10", checkResolve = false)
    }

    @Test
    fun `a corrected time inside a reminder about an alarm is not applied to the item`() {
        assertUnchanged("remind me to set an alarm for 6 actually 7", checkResolve = false)
    }

    @Test
    fun `a reminder with I mean keeps its item and takes the corrected evening time`() {
        val routed = router.route("remind me to ring Sam about the boat at 6 I mean 7")
        val match = assertInstanceOf(RouteResult.RegexMatch::class.java, routed)
        assertEquals("add_reminder", match.intent.intentName)
        assertEquals("ring Sam about the boat", match.intent.params["item"])
        assertEquals("19:00", match.intent.params["time"])
        // #3035: the time of a message is not the reminder's, so it is asked for and every word stays.
        val asked = assertInstanceOf(RouteResult.NeedsSlot::class.java, router.route("remind me to text Sam I'll be there at 6 I mean 7"))
        assertEquals("text Sam I'll be there at 6 I mean 7", asked.intent.params["item"])
    }

    @Test
    fun `an invalid corrected time keeps the plain alarm time`() {
        // The plain route is the same code as main's, so it is what main gives here; the invalid correction must not replace it.
        assertUnchanged("set an alarm for 6 actually 99", checkResolve = false)
    }

    // ── round 3: the app's registry gives a bare hour as NeedsSlot, which must still be corrected ──

    @Test
    fun `a corrected bare alarm hour with the app's registry takes the corrected hour`() {
        assertEquals("07:00", clockOf(router.route("set an alarm for 6 actually 7")))
        assertRoutesLike("set an alarm for 7", "set an alarm for 6 actually 7")
    }

    @Test
    fun `a corrected clock fraction takes the whole corrected hour`() {
        assertEquals("07:00", clockOf(router.route("set an alarm for 6.30 actually 7")))
    }

    @Test
    fun `a corrected alarm in a joined request takes the corrected hour`() {
        val clauses = assertInstanceOf(RouteResult.Clauses::class.java, router.route("turn on the torch and set an alarm for 6 actually 7"))
        assertEquals(
            RouterGolden.describe(router.route("set an alarm for 7")),
            RouterGolden.describe(clauses.clauses.last().result),
        )
        assertEquals("07:00", clockOf(clauses.clauses.last().result))
    }

    @Test
    fun `a corrected alarm with a day word after its hour takes the corrected hour`() {
        assertEquals("07:00", clockOf(router.route("set an alarm for 6 tomorrow no sorry 7")))
    }

    @Test
    fun `an invalid correction of a bare alarm hour keeps the plain bare hour`() {
        assertUnchanged("set an alarm for 6 actually 99", checkResolve = false)
        assertEquals("06:00", clockOf(router.route("set an alarm for 6 actually 99")))
    }

    // ── #2749: markers in a run, a sign-off, a day, a full stop, a rest of command, "in" ──

    @Test
    fun `a run of markers is one marker in any order, with or without commas`() {
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6 sorry I meant 7"))
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6 no actually I meant 7"))
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6 no, sorry, I meant 7"))
        assertEquals("set a timer for 15 minutes", RouterCorrections.resolve("set a timer for 10 minutes, sorry, I meant 15"))
    }

    @Test
    fun `a lone no is not a marker`() {
        assertEquals("set an alarm for 6 no 7", RouterCorrections.resolve("set an alarm for 6 no 7"))
    }

    @Test
    fun `a sign-off, a day or a rest of command after the value is kept`() {
        assertEquals("set an alarm for 7 thanks", RouterCorrections.resolve("set an alarm for 6 actually 7, thanks"))
        assertEquals("set an alarm for 7 please", RouterCorrections.resolve("set an alarm for 6 actually 7 please"))
        assertEquals("set an alarm for 7 tomorrow", RouterCorrections.resolve("set an alarm for 6 actually 7 tomorrow"))
        assertEquals("remind me at 7 to call mum", RouterCorrections.resolve("remind me at 6 actually 7 to call mum"))
    }

    @Test
    fun `a full stop before the marker ends the head`() {
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6. Actually 7."))
    }

    @Test
    fun `an in duration is a slot`() {
        assertEquals("remind me in 15 minutes", RouterCorrections.resolve("remind me in 10 minutes actually 15 minutes"))
    }

    @Test
    fun `a rest that carries its own time is not corrected`() {
        assertEquals("set an alarm for 6 actually 7 at 8 pm", RouterCorrections.resolve("set an alarm for 6 actually 7 at 8 pm"))
    }

    @Test
    fun `dictated messages keep sorry, no and i meant word for word`() {
        for (text in listOf("text mum sorry I'm late", "text mum no I can't make it", "text mum no sorry I'm late", "text mum I meant to call you")) {
            assertEquals(text, RouterCorrections.resolve(text))
        }
        assertEquals("note that I meant to buy milk actually", RouterCorrections.resolve("note that I meant to buy milk actually"))
    }
}
