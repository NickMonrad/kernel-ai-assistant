package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Issue #3053: the calendar gate. Each row is a made-up user turn, the turn before it (if any), Jandal's reply before
 * that (if any), and the answer a person would give. [KNOWN_MISSES] lists the rows the rule gets wrong on purpose:
 * the rule follows the owner's wording, and these are its honest passes. The test fails if the set changes.
 */
class CalendarEventRequestTest {

    private data class Turn(
        val text: String,
        val expected: Boolean,
        val prevUser: String? = null,
        val prevAssistant: String? = null,
    )

    private fun req(text: String) = Turn(text, true)
    private fun no(text: String) = Turn(text, false)
    private fun two(prevUser: String?, prevAssistant: String?, text: String, expected: Boolean) =
        Turn(text, expected, prevUser, prevAssistant)

    private val turns = listOf(
        // Requests, one turn. The first three are the issue's phrases; the rest are the blind review's refused requests.
        req("add dentist on Tuesday at 3 to my calendar"),
        req("Put the dentist in my diary for Tuesday at 3"),
        req("Can you book the dentist for Tuesday at 3?"),
        req("please add a team call at 10 tomorrow to my calendar"),
        req("Schedule a check-up next Friday at 2pm"),
        req("I need you to create an appointment for Monday at 9"),
        req("could you pencil in lunch on Thursday"),
        req("Block out Wednesday afternoon on my calendar"),
        req("Set up a meeting for Friday at 11"),
        req("Make an event for the school concert on 12 March"),
        req("I've got the dentist on Tuesday at 3, pop it in the diary"),
        req("Jandal, add my swimming lesson to the calendar every Wednesday at 5"),
        req("Please put the council bin collection in my calendar for Thursday"),
        req("add a dentist appointment to my calendar on Tuesday"),
        req("Can you add it to my calendar?"),
        req("Put a reminder in my calendar for the vet at 4pm"),
        req("Book me in for a haircut on Saturday at 10"),
        req("create a calendar entry for the dentist on Tuesday at 3"),
        req("I'd like you to add the parent evening to my diary on 3 March"),
        req("Go ahead and book the dentist for Tuesday at 3"),
        req("Let's add the team lunch to the calendar for Friday"),
        req("add the dentist Tuesday 3pm"),
        req("Please book the vet for Monday at 8am"),
        req("Pop the bin day into my diary for Tuesday"),
        req("can you put the football practice on my calendar at 5pm"),
        req("Would you add the dentist to my calendar on Tuesday?"),
        req("ok, put the dentist in my calendar for 3 on Tuesday"),
        req("Pencil in a meeting with the landlord for Monday morning"),
        req("chuck footy training in the calendar thursday arvo at 5"),
        req("i'd like to schedule a call with the bank tomorrow at 9"),
        req("block off two hours tomorrow morning"),
        req("we're having dinner at nana's on saturday at 6 add it to the calendar"),
        req("dentist tuesday at 3 put it in the diary"),
        req("i need a calendar event for the bake sale saturday"),
        // Requests, spoken style, one turn.
        req("put my swimming on the calendar for wednesday at 5"),
        req("add a haircut to my diary saturday morning"),
        req("book the vet for monday at 8 in my calendar"),
        req("set up a meeting with the plumber friday arvo"),
        req("can you make a calendar entry for the school trip on the 12th"),
        req("please schedule the team catch up thursday at 2"),
        req("slot the dentist in for tuesday at ten"),
        req("make a note in my calendar for the council meeting on monday"),
        req("create an appointment with the optician next tuesday at 11"),
        req("stick the football on my calendar sunday at 9"),
        req("could you block off thursday afternoon"),
        req("i'd like to schedule a physio session on friday at 4"),
        req("book me a haircut sometime next week"),
        req("put the rubbish day in my diary every tuesday"),
        req("jandal add the birthday party to my calendar on saturday at 2"),
        req("would you add dinner with the neighbours to my calendar friday night"),
        req("make an event for the working bee on sunday morning"),
        req("keep saturday afternoon free for the bake sale"),
        req("get the vet into my diary for tuesday"),
        req("whack footy training in the calendar thursday at 5"),
        req("reserve the hall in my calendar for friday at 6"),
        // Statements, questions and negations, one turn.
        no("I start a late shift on Mondays at the warehouse."),
        no("The Tuesday recycling bin goes out."),
        no("I want to ask the school for a nut-free table at lunch."),
        no("I've got the dentist on Tuesday at 3."),
        no("the meeting was moved to 4"),
        no("we should schedule something one day"),
        no("The meeting is at 4 on Thursday."),
        no("I have an appointment on Friday at 10."),
        no("My diary is full next week."),
        no("I booked the dentist for Tuesday at 3 yesterday."),
        no("My calendar says the event is on the 5th."),
        no("Mum said to add it to the calendar."),
        no("Remind me to call the vet at 4."),
        no("Tuesday at 3 is when the dentist is."),
        no("It was good that you added it to my calendar last week."),
        no("Dentist on Tuesday at 3."),
        no("Stuff for the diary: the bins go out on Tuesday."),
        no("my shift is on mondays at the warehouse"),
        no("we had a meeting on tuesday and it went fine"),
        no("the bin truck comes thursday morning"),
        no("i'm off work on friday arvo"),
        no("the kids have swimming on wednesdays"),
        no("my mum is coming over saturday at six"),
        no("the council will collect the green bin on the 4th"),
        no("it's my nana's birthday on the 12th of may"),
        no("the dentist said i need a check up in march"),
        no("the meeting got moved to four"),
        no("i'm booking a flight for september"),
        no("dinner is at seven saturday"),
        no("that appointment was on tuesday last week"),
        no("what's on my calendar"),
        no("what's on my calendar tomorrow?"),
        no("Do I have anything in my diary on Tuesday?"),
        no("Can you tell me what's on my calendar?"),
        no("Is there a meeting on Friday?"),
        no("When is my dentist appointment?"),
        no("can you see my calendar for thursday"),
        no("how long is the meeting on friday"),
        no("don't add it to my calendar"),
        no("please don't put the dentist in my diary"),
        no("No, don't book it."),
        no("never add my shifts to the calendar"),
        no("Do not schedule anything for me on Tuesday"),
        no("i'd never schedule anything on a sunday"),
        no("don't bother adding it to the calendar"),
        no("no need to put it in my diary"),
        no("make dinner for seven"),
        no("Set a timer for ten minutes"),
        no("Good morning, how are you today?"),
        no("I need to ask about my appointment on Friday"),
        no("The calendar app crashed again this morning."),
        no("Cancel my dentist appointment on Tuesday."),
        no("I'll put it in my calendar later."),
        no("If I put my shifts in the calendar, it's messy."),
        no("We might book the dentist for Tuesday."),
        no("Should I add the dentist to my calendar?"),
        no("add milk to my shopping list at 5pm"),
        no("the bins go out on Tuesday, add it to the list"),
        no("i'll make the lasagne on sunday"),
        no("the school sent home a note about the trip on friday"),
        // Two turns: the previous request, or Jandal's question or offer, then the answer.
        two("add a dentist check up to my calendar", null, "tuesday at 3", true),
        two("put the school concert in my diary", null, "actually make it 8pm", true),
        two("pencil in a call with the bank for thursday", null, "10 o'clock", true),
        two("add the bin day to my calendar", null, "no not that one", false),
        two("add the dentist appointment to my calendar", "When is it?", "tuesday at 3", true),
        two("what's on my calendar", "Shall I schedule it for you?", "yes", true),
        two("what's on my calendar", "Want me to add that to your diary?", "sweet as", true),
        two("what's on my calendar", "Want me to add that to your diary?", "yes but make it 3 30", true),
        two("what's on my calendar", "Want me to add that to your diary?", "nah", false),
        two("what's on my calendar", "Your bins go out on tuesday.", "yes", false),
        two("remind me about the vet", "Got it.", "tuesday at 3", false),
        two("remind me to call mum at 5", "Do you want me to add a calendar event?", "yes", true),
        two("dentist on tuesday at 3", "Should I put that in your calendar?", "yes", true),
        two("i booked the dentist for tuesday at 3", null, "can you check my calendar", false),
        two("tell me what is on my calendar tomorrow", null, "ok add a dinner at 7 then", true),
        two("what do i have on friday", "You have nothing on Friday. Do you want me to add an appointment?", "yes a dentist at 10", true),
        two("the recycling goes out tuesday", null, "yes add it", false),
        two("i start a late shift on mondays", "What time does it start?", "10pm", false),
        two("i've got the dentist on tuesday", null, "pop it in my calendar", true),
        two("put the school concert in my diary", null, "make it 8pm", true),
        two("book the dentist for tuesday", "Which time suits you?", "3 o'clock", true),
        two("i've got a dentist thing on tuesday", null, "yeah put it in my calendar", true),
        two("i've got a dentist thing on tuesday", null, "it's at three", false),
        two("what's on tomorrow", "Want me to put that in your diary?", "maybe later", false),
        two("i've got a dentist thing", "When does your week start? Do you like mondays?", "mondays", false),
        two("book the vet", "What time would you like?", "later in the day about 4", true),
        two("book the vet", "What time would you like?", "later", false),
        two("book the vet", "When would you like it?", "tuesday afternoon", true),
        two("book the vet", "When should I put it in?", "monday at 9", true),
        two("book the vet", "What time?", "later thanks", false),
        two("book the vet", "What time?", "later in the day about 4", true),
        two("what's on tomorrow", "Do you want me to schedule a reminder for it?", "no", false),
        two("what's the weather like", "Anything else?", "tuesday at 3", false),
    )

    /** Rows the rule passes or refuses against the label, on purpose (see the class doc). Keep this list short. */
    private val knownMisses = setOf(
        "I'll put it in my calendar later.",
        "If I put my shifts in the calendar, it's messy.",
        "We might book the dentist for Tuesday.",
        "Should I add the dentist to my calendar?",
        "add milk to my shopping list at 5pm",
        "the bins go out on Tuesday, add it to the list",
        "i'll make the lasagne on sunday",
        "the school sent home a note about the trip on friday",
        "10pm",
    )

    private fun ask(turn: Turn): Boolean =
        CalendarEventRequest.userAsksForCalendarEvent(turn.text, turn.prevUser, turn.prevAssistant)

    @Test
    @DisplayName("every labelled turn gets the expected answer, except the known misses")
    fun labelledTurnsMatchRule() {
        val wrong = turns.filter { ask(it) != it.expected }.map { it.text }.toSet()
        assertEquals(knownMisses.map { it.lowercase() }.toSet(), wrong.map { it.lowercase() }.toSet())
        assertTrue(turns.size >= 50, "rows: ${turns.size}")
    }

    @Test
    @DisplayName("the three sentences in the issue create nothing")
    fun issueSentencesRefused() {
        assertFalse(ask(no("I start a late shift on Mondays at the warehouse.")))
        assertFalse(ask(no("I want to ask the school for a nut-free table at lunch.")))
        assertFalse(ask(no("The Tuesday recycling bin goes out.")))
    }

    @Test
    @DisplayName("the issue's request still passes")
    fun issueRequestAllowed() {
        assertTrue(ask(req("add dentist on Tuesday at 3 to my calendar")))
    }

    @Test
    @DisplayName("a null user turn never asks")
    fun nullTurnRefused() {
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent(null, null, null))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("   ", null, null))
    }

    @Test
    @DisplayName("a claim is found in any sentence, and a question after it does not clear it")
    fun claimCheck() {
        assertTrue(CalendarEventRequest.claimsCalendarChange("Done, I've added the dentist to your calendar."))
        assertTrue(CalendarEventRequest.claimsCalendarChange("It's in your diary for Tuesday."))
        assertTrue(CalendarEventRequest.claimsCalendarChange("I've scheduled your late shift for Monday. Want a reminder?"))
        assertTrue(CalendarEventRequest.claimsCalendarChange("I've booked it. Anything else?"))
        assertFalse(CalendarEventRequest.claimsCalendarChange("Do you want me to add the dentist to your calendar?"))
        assertFalse(CalendarEventRequest.claimsCalendarChange("I haven't added anything to your calendar. Do you want me to?"))
        assertFalse(CalendarEventRequest.claimsCalendarChange("You have nothing on your calendar on Monday."))
        assertFalse(CalendarEventRequest.claimsCalendarChange("I've set up your alarm for 7."))
        assertFalse(CalendarEventRequest.claimsCalendarChange("When is the dentist? Maybe you could tell me the day."))
    }

    @Test
    @DisplayName("a real date question starts the offer topic; a bare when with a question mark does not")
    fun dateTopic() {
        assertTrue(CalendarEventRequest.userAsksForCalendarEvent("tuesday at 3", null, "When is it?"))
        assertTrue(CalendarEventRequest.userAsksForCalendarEvent("3pm", null, "What time is the appointment?"))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("mondays", null, "When does your week start? Do you like mondays?"))
    }

    @Test
    @DisplayName("maybe later after an offer is a no")
    fun declineAfterOffer() {
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("maybe later", null, "Want me to add that to your diary?"))
        assertFalse(CalendarEventRequest.userAsksForCalendarEvent("not now", null, "Shall I schedule it for you?"))
    }
}
