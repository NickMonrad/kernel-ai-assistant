package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Issue #3053: the rule that lets a model-made create_calendar_event run. Each row is a made-up user turn and whether the
 * user asked for an event. Rows 1-30 are requests, rows 31-70 are statements, questions, negations and answers.
 */
class CalendarEventRequestTest {

    private val requests = listOf(
        "add dentist on Tuesday at 3 to my calendar",
        "Put the dentist in my diary for Tuesday at 3",
        "Can you book the dentist for Tuesday at 3?",
        "please add a team call at 10 tomorrow to my calendar",
        "Schedule a check-up next Friday at 2pm",
        "I need you to create an appointment for Monday at 9",
        "could you pencil in lunch on Thursday",
        "Block out Wednesday afternoon on my calendar",
        "Set up a meeting for Friday at 11",
        "Make an event for the school concert on 12 March",
        "I've got the dentist on Tuesday at 3, pop it in the diary",
        "Jandal, add my swimming lesson to the calendar every Wednesday at 5",
        "Please put the council bin collection in my calendar for Thursday",
        "add a dentist appointment to my calendar on Tuesday",
        "Can you add it to my calendar?",
        "Put a reminder in my calendar for the vet at 4pm",
        "Book me in for a haircut on Saturday at 10",
        "create a calendar entry for the dentist on Tuesday at 3",
        "I'd like you to add the parent evening to my diary on 3 March",
        "Go ahead and book the dentist for Tuesday at 3",
        "Let's add the team lunch to the calendar for Friday",
        "add the dentist Tuesday 3pm",
        "Please book the vet for Monday at 8am",
        "Pop the bin day into my diary for Tuesday",
        "can you put the football practice on my calendar at 5pm",
        "Would you add the dentist to my calendar on Tuesday?",
        "Schedule the dentist",
        "ok, put the dentist in my calendar for 3 on Tuesday",
        "Pencil in a meeting with the landlord for Monday morning",
    )

    private val statements = listOf(
        "I start a late shift on Mondays at the warehouse.",
        "The Tuesday recycling bin goes out.",
        "I want to ask the school for a nut-free table at lunch.",
        "I've got the dentist on Tuesday at 3.",
        "the meeting was moved to 4",
        "we should schedule something one day",
        "The meeting is at 4 on Thursday.",
        "I have an appointment on Friday at 10.",
        "My diary is full next week.",
        "I booked the dentist for Tuesday at 3 yesterday.",
        "I'll put it in my calendar later.",
        "My calendar says the event is on the 5th.",
        "Mum said to add it to the calendar.",
        "Remind me to call the vet at 4.",
        "We might book the dentist for Tuesday.",
        "Tuesday at 3 is when the dentist is.",
        "The school event is on Friday night.",
        "If I put my shifts in the calendar, it's messy.",
        "It was good that you added it to my calendar last week.",
        "I'm going to the meeting at 9 tomorrow.",
        "Work starts at 8 on Mondays, then it's the warehouse.",
        "Dentist on Tuesday at 3.",
        "Stuff for the diary: the bins go out on Tuesday.",
        "I will be at the appointment on Monday.",
        "My sister's event is on the weekend.",
        "what's on my calendar",
        "what's on my calendar tomorrow?",
        "Do I have anything in my diary on Tuesday?",
        "Can you tell me what's on my calendar?",
        "Is there a meeting on Friday?",
        "When is my dentist appointment?",
        "Should I add the dentist to my calendar?",
        "don't add it to my calendar",
        "please don't put the dentist in my diary",
        "No, don't book it.",
        "never add my shifts to the calendar",
        "Do not schedule anything for me on Tuesday",
        "add milk to my shopping list at 5pm",
        "make dinner for seven",
        "Set a timer for ten minutes",
        "Good morning, how are you today?",
        "the bins go out on Tuesday, add it to the list",
        "I need to ask about my appointment on Friday",
        "What time is the meeting on Thursday?",
        "The calendar app crashed again this morning.",
        "Cancel my dentist appointment on Tuesday.",
    )

    private val afterOffer = "Want me to add the dentist to your calendar for Tuesday at 3?"

    @Test
    @DisplayName("the labelled user turns get the expected answer, counting every miss")
    fun labelledTurnsMatchRule() {
        val misses = mutableListOf<String>()
        requests.forEach { turn ->
            if (!CalendarEventRequest.userAsksForCalendarEvent(turn, null)) misses += "missed request: $turn"
        }
        statements.forEach { turn ->
            if (CalendarEventRequest.userAsksForCalendarEvent(turn, null)) misses += "wrong pass: $turn"
        }
        assertEquals(emptyList<String>(), misses, "misses out of ${requests.size + statements.size}")
        assertTrue(requests.size + statements.size >= 50)
    }

    @Test
    @DisplayName("the three sentences in the issue create nothing")
    fun issueSentencesRefused() {
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("I start a late shift on Mondays at the warehouse.", null))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("I want to ask the school for a nut-free table at lunch.", null))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("The Tuesday recycling bin goes out.", null))
    }

    @Test
    @DisplayName("the issue's request still passes")
    fun issueRequestAllowed() {
        assertTrue(CalendarEventRequest.userAsksForCalendarEvent("add dentist on Tuesday at 3 to my calendar", null))
    }

    @Test
    @DisplayName("yes, sure and go on after a calendar offer are requests")
    fun affirmativeAfterOffer() {
        listOf("yes", "Yes", "sure", "go on", "yes please", "yeah, do it").forEach {
            assertTrue(CalendarEventRequest.userAsksForCalendarEvent(it, afterOffer), "yes-answer: $it")
        }
    }

    @Test
    @DisplayName("a no, a not-yet, or a yes with no calendar offer before it is not a request")
    fun notAffirmative() {
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("no thanks", afterOffer))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("not yet", afterOffer))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("yes", null))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("yes", "Want me to set a timer for 5 minutes?"))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("yes", "The dentist is on Tuesday at 3."))
    }

    @Test
    @DisplayName("no user turn means no request")
    fun nullTurnRefused() {
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent(null, null))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("   ", null))
    }
}
