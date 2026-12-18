package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.router.RouterGolden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * pattern:self_correction (#2659): the last value wins. A value-only correction after "no sorry", "I mean" or "actually"
 * replaces the last value before the marker. Anything else is left as typed.
 */
class RouterCorrectionsTest {

    private fun assertRoutesLike(expected: String, corrected: String) {
        val router = QuickIntentRouter()
        assertEquals(
            RouterGolden.describe(router.route(expected)),
            RouterGolden.describe(router.route(corrected)),
            "\"$corrected\" should route as \"$expected\"",
        )
    }

    @Test
    fun `no sorry replaces the alarm time with the value after it`() {
        assertEquals("set an alarm for 7", RouterCorrections.resolve("set an alarm for 6 no sorry 7"))
    }

    @Test
    fun `actually with make it replaces a spoken timer duration and keeps its unit as digits`() {
        assertEquals("set a timer for 15 minutes", RouterCorrections.resolve("set a timer for ten minutes actually make it fifteen"))
    }

    @Test
    fun `I mean replaces a digit duration with a duration that has its own unit`() {
        assertEquals("set a timer for 10 minutes", RouterCorrections.resolve("set a timer for 5 minutes, I mean 10 minutes"))
    }

    @Test
    fun `the last marker wins when two corrections are said`() {
        assertEquals("set an alarm for 8", RouterCorrections.resolve("set an alarm for 6 no sorry 7 actually 8"))
    }

    @Test
    fun `a correction that is a command, not a value, is left as typed`() {
        assertEquals("set an alarm for 6 actually I need to get up", RouterCorrections.resolve("set an alarm for 6 actually I need to get up"))
    }

    @Test
    fun `actually used in a sentence with no value before it is left as typed`() {
        assertEquals("I actually want an alarm for 7", RouterCorrections.resolve("I actually want an alarm for 7"))
    }

    @Test
    fun `a marker with no corrected value after it changes nothing`() {
        assertEquals("set an alarm for 6 no sorry", RouterCorrections.resolve("set an alarm for 6 no sorry"))
    }

    @Test
    fun `an input with no marker is unchanged`() {
        assertEquals("set a timer for 5 minutes", RouterCorrections.resolve("  set a timer for 5 minutes  "))
    }

    @Test
    fun `a corrected alarm routes as the corrected alarm said alone`() {
        assertRoutesLike("set an alarm for 7", "set an alarm for 6 no sorry 7")
    }

    @Test
    fun `a corrected timer routes as the corrected timer said alone`() {
        assertRoutesLike("set a timer for 15 minutes", "set a timer for ten minutes actually make it fifteen")
    }

    @Test
    fun `a long run of spaces before a marker is linear`() {
        val input = "set an alarm for 6" + " ".repeat(20_000) + "actually" + " ".repeat(20_000) + "x"
        val started = System.nanoTime()
        RouterCorrections.resolve(input)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 200, "resolve took $elapsedMs ms")
    }
}
