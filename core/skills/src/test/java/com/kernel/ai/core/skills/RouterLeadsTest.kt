package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** ADR-0023 step 1 (#2632) and `pattern:signoff` (#2652): the lead step and trailing sign-off stripping. */
class RouterLeadsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = [
        "kia ora Jandal, remind me to cancel the alarm | remind me to cancel the alarm",
        "Kia ora, Jandal, set a timer for 4 minutes | set a timer for 4 minutes",
        "Good morning, remind me to call Mum on 1 March 2027 at 9am | remind me to call Mum on 1 March 2027 at 9am",
        "Good morning Jandal, remind me to call Mum | remind me to call Mum",
        "Good afternoon, set a timer for 5 minutes | set a timer for 5 minutes",
        "Good evening, remind me to take bins out | remind me to take bins out",
        "morena Jandal set a timer for 4 minutes | set a timer for 4 minutes",
        "hi Jandal turn on the lamp | turn on the lamp",
        "gidday, set an alarm for 6 | set an alarm for 6",
        "um, so set a reminder for the bins | set a reminder for the bins",
        "please turn on the fan | turn on the fan",
        "could you turn on the fan | turn on the fan",
        "would you turn on the fan | turn on the fan",
        "hey Jandal, please turn on the fan | turn on the fan",
    ])
    fun `greeting, wake and polite leads are stripped in a loop`(input: String, expected: String) {
        assertEquals(expected, RouterLeads.strip(input).text)
    }

    @Test
    fun `ok, tena koe and curly g'day are leads`() {
        assertEquals("set a timer for 4 minutes", RouterLeads.strip("ok, set a timer for 4 minutes").text)
        assertEquals("set a timer for 4 minutes", RouterLeads.strip("tena koe, set a timer for 4 minutes").text)
        assertEquals("set an alarm for 6", RouterLeads.strip("g\u2019day set an alarm for 6").text)
    }

    @Test
    fun `can't you lead is a polite question and keeps the command`() {
        val result = RouterLeads.strip("can't you just set an alarm for 7")
        assertEquals("set an alarm for 7", result.text)
        assertTrue(result.politeQuestion)
    }

    @Test
    fun `can you and could you leads set politeQuestion`() {
        assertTrue(RouterLeads.strip("can you turn on the fan").politeQuestion)
        assertTrue(RouterLeads.strip("could you turn on the fan").politeQuestion)
        assertFalse(RouterLeads.strip("turn on the fan").politeQuestion)
    }

    @Test
    fun `a greeting or filler on its own is not stripped to nothing`() {
        assertEquals("hi", RouterLeads.strip("hi").text)
        assertEquals("Good morning", RouterLeads.strip("Good morning").text)
        assertEquals("ok", RouterLeads.strip("ok").text)
        assertEquals("Jandal", RouterLeads.strip("kia ora Jandal").text)
    }

    @Test
    fun `wake lead keeps a bare list name`() {
        assertEquals("Jandal list groceries", RouterLeads.stripWake("Jandal list groceries"))
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = [
        "play some music cheers | play some music",
        "turn off the heater ta | turn off the heater",
        "set a timer for 5 minutes, cheers mate | set a timer for 5 minutes",
        "what time is it, or what | what time is it",
        "set a timer for 5 minutes, then | set a timer for 5 minutes",
        "turn the lamp on eh | turn the lamp on",
        "turn the fan on thanks heaps | turn the fan on",
        "turn the fan on ka pai | turn the fan on",
        "turn the fan on, please | turn the fan on",
        "switch off the kettle um | switch off the kettle",
        "turn the fan on mate | turn the fan on",
    ])
    fun `trailing sign-offs and filler are stripped`(input: String, expected: String) {
        assertEquals(expected, RouterLeads.stripTrailingSignOffs(input))
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = [
        "remember to bring the umbrella for my mate",
        "the bins for the cheers",
        "yeah nah",
        "nah yeah",
    ])
    fun `a sign-off bound by my, for, the or nah is kept`(input: String) {
        assertEquals(input, RouterLeads.stripTrailingSignOffs(input))
    }

    @Test
    fun `a sign-off alone is not stripped to nothing`() {
        assertEquals("ta", RouterLeads.stripTrailingSignOffs("ta"))
        assertEquals("cheers", RouterLeads.stripTrailingSignOffs("cheers"))
    }

    @Test
    fun `a sign-off word inside the text is left alone`() {
        assertEquals("text sarah a message saying hi", RouterLeads.stripTrailingSignOffs("text sarah a message saying hi"))
    }
}
