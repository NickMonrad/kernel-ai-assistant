package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3053: the calendar gate's regexes on Android ICU. JVM unit tests pass on syntax that can still differ on device
 * (see #1968), so each branch of the gate is exercised here: create verbs, booking verbs, time cues, reported speech,
 * negation, read cues, and the two-turn and offer paths. Mirrors the unit table in CalendarEventRequestTest.
 */
@RunWith(AndroidJUnit4::class)
class CalendarEventRequestDeviceTest {

    private fun ask(text: String, prevUser: String? = null, prevAssistant: String? = null): Boolean =
        CalendarEventRequest.userAsksForCalendarEvent(text, prevUser, prevAssistant)

    @Test
    fun createVerbsWithCalendarOrTimeAreRequests() {
        assertEquals(true, ask("add dentist on Tuesday at 3 to my calendar"))
        assertEquals(true, ask("chuck footy training in the calendar thursday arvo at 5"))
        assertEquals(true, ask("dentist tuesday at 3 put it in the diary"))
        assertEquals(true, ask("i need a calendar event for the bake sale saturday"))
        assertEquals(true, ask("pencil in a call for wednesday 3pm"))
        assertEquals(true, ask("block off two hours tomorrow morning"))
        assertEquals(true, ask("would you add dinner with the neighbours to my calendar friday night"))
    }

    @Test
    fun statementsAndQuestionsWithoutACreateCommandAreRefused() {
        assertEquals(false, ask("I start a late shift on Mondays at the warehouse."))
        assertEquals(false, ask("The Tuesday recycling bin goes out."))
        assertEquals(false, ask("I want to ask the school for a nut-free table at lunch."))
        assertEquals(false, ask("what's on my calendar tomorrow?"))
        assertEquals(false, ask("can you see my calendar for thursday"))
        assertEquals(false, ask("Mum said to add it to the calendar."))
    }

    @Test
    fun negationRefuses() {
        assertEquals(false, ask("don't add it to my calendar"))
        assertEquals(false, ask("please don't put the dentist in my diary"))
        assertEquals(false, ask("No, don't book it."))
    }

    @Test
    fun twoTurnPaths() {
        assertEquals(true, ask("tuesday at 3", prevUser = "add the dentist appointment to my calendar"))
        assertEquals(true, ask("yes", prevAssistant = "Want me to add that to your diary?"))
        assertEquals(true, ask("yes but make it 3 30", prevAssistant = "Want me to add that to your diary?"))
        assertEquals(false, ask("nah", prevAssistant = "Want me to add that to your diary?"))
        assertEquals(false, ask("yes", prevAssistant = "Your bins go out on tuesday."))
    }

    @Test
    fun claimCheckOnDevice() {
        assertEquals(true, CalendarEventRequest.claimsCalendarChange("Done, I've added the dentist to your calendar."))
        assertEquals(false, CalendarEventRequest.claimsCalendarChange("Do you want me to add the dentist to your calendar?"))
    }
}
