package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/** #2864: a reply that claims a data change the user asked for, with no action run, must not be shown as done. */
@DisplayName("unexecutedDataChange (#2864)")
internal class UnexecutedDataChangeTest {

    private val ordinaryTurn = "Can you help me tidy this up?"

    @ParameterizedTest(name = "claim when the user asked: \"{0}\"")
    @ValueSource(
        strings = [
            // forget / delete
            "I've forgotten your test pet's name.",
            "I have deleted that memory.",
            "Done, I deleted your birthday.",
            "I've deleted the note about your flight.",
            "I've deleted it from your shopping list, so you won't see it again.",
            "The detail about your test pet is no longer in my records.",
            "Your reminder has been removed.",
            "Consider it forgotten.",
            "Your pet's name is gone from my memory.",
            "Okay, I won't remember your pet's name anymore.",
            "I'll forget your pet's name.",
            // save / remember / note / update (#2844 forms)
            "I've saved that to memory.",
            "Memory saved!",
            "I'll make a note of that.",
            "Noted! Your birthday is 12 March.",
            "I've noted your birthday: 12 March.",
            "Got it, I'll remember that.",
            "Done, your birthday's saved.",
            "I've updated your birthday to 12 March.",
            // add to a list
            "I've added milk to your shopping list.",
            "Added to your shopping list.",
            "Item added to your list.",
            "I've put milk on your shopping list.",
            "Okay, I've wiped that from my memory.",
            "Okay, I've cleared that.",
            "Done, it's gone.",
            "Reminder set for 5pm: call mum.",
            "Okay, I'll remind you to call mum at 5.",
            "Got it! Your birthday is 12 March.",
            "Milk has been added to your shopping list.",
            "Alarm set for 7am.",
            "Done! Milk is on your shopping list.",
            // set a reminder, alarm or timer
            "Your reminder is set for 7am.",
            "I've set a timer for 10 minutes.",
            "I've set up a reminder for tomorrow.",
        ],
    )
    fun `claims a completed or future data change when the user asked for one`(reply: String) {
        assertNotNull(unexecutedDataChange(reply, userAskedForDataChange = true), "Expected a claim for '$reply'")
    }

    @ParameterizedTest(name = "not a claim when the user asked for nothing: \"{0}\"")
    @ValueSource(
        strings = [
            // Editing tasks
            "I've removed the extra spaces and cleaned it up.",
            "I've removed the duplicates from your list below:",
            "I deleted the second paragraph since it repeated the first.",
            "I have removed the jargon from this explanation, so it reads more simply.",
            "I've cleared that up below.",
            "I've added them in alphabetical order below.",
            "I've recorded the steps below for your notes.",
            // Recall answers
            "Your birthday is saved as 12 March.",
            "According to your notes, your pet's name was recorded as Rex.",
            "You have an alarm set for 7am tomorrow.",
            "Your dentist reminder is set for Tuesday at 3pm.",
            "You mentioned your birthday is in March, and I've remembered that from earlier.",
            // General knowledge and history
            "Many names were removed from the register in 1890.",
            "The information was erased from public records.",
            "Her name was removed from the ballot.",
            "The species is no longer in the records of the Department of Conservation.",
            "Old entries are deleted automatically after a year.",
            "If you delete a contact, it is removed from your contacts list.",
            "Deleted items are removed from your calendar after 30 days.",
            "In Excel, once the items are added to your list, sort them.",
            // Te reo and NZ phrasing
            "Te reo names were removed from many maps; they are being restored now.",
            "Kei te pai. The marae records were destroyed but the names have been recorded in the whakapapa book.",
            // Recipe, how-to and other senses
            "The timer is set for 20 minutes in most recipes.",
            "When the alarm is set, the light turns on.",
            "In Android, alarms are set with AlarmManager.",
            "The timer set by the referee was 90 minutes.",
            "Tip: keep your reminders set for the morning.",
            "I remember that trip!",
            "I remember your dog Rex!",
            "I've cleared that up below.",
            "That item added last week is still on your list.",
            "I've cleared up the confusion: the event is on Saturday.",
        ],
    )
    fun `ordinary replies are not rewritten when the user asked for no data change`(reply: String) {
        assertNull(unexecutedDataChange(reply, userAskedForDataChange = false), "Expected no claim for '$reply'")
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = false, toolRanThisTurn = false))
    }

    @ParameterizedTest(name = "not a claim even when the user asked: \"{0}\"")
    @ValueSource(
        strings = [
            "Which list should I add it to?",
            "Shall I save that?",
            "Do you want me to forget your pet's name?",
            "I can remember that for you.",
            "I could add that to your list if you want.",
            "I haven't saved that yet.",
            "I didn't remove your reminder.",
            "You asked me to say \"I've saved that\".",
            "Kiwis saved the forest birds from extinction.",
            "Your birthday is saved as 12 March, from what you told me earlier.",
            "Yes, your dog's name is saved as Rex.",
            "I remember that trip!",
            "I remember your dog Rex!",
            "I've cleared that up below.",
        ],
    )
    fun `offers, questions, negations, quotes and recall are not claims`(reply: String) {
        assertNull(unexecutedDataChange(reply, userAskedForDataChange = true), "Expected no claim for '$reply'")
    }

    @ParameterizedTest(name = "user asked for a data change: \"{0}\"")
    @ValueSource(
        strings = [
            "Forget my test pet's name.",
            "Delete the note about my flight.",
            "Please remember that I'm allergic to peanuts.",
            "Save my birthday as 12 March.",
            "Note that I prefer tea.",
            "Add milk to my shopping list.",
            "Set a reminder for tomorrow at 9.",
            "Set an alarm for 7am.",
            "Set a timer for 10 minutes.",
            "Remind me to call Mum.",
            "Sam's birthday is 5 January.",
        ],
    )
    fun `the gate is open for a request to change the user's data`(userTurn: String) {
        assertTrue(dataChangeRequested(userTurn), "Expected the gate open for '$userTurn'")
    }

    @ParameterizedTest(name = "user did not ask for a data change: \"{0}\"")
    @ValueSource(
        strings = [
            "Tidy up this paragraph.",
            "how do I set an alarm on my phone?",
            "do you remember my dog's name?",
            "Remember when we went to Rotorua? It was so fun",
            "Can you rewrite this email and remove the jargon from it?",
            "How do timers work in Kotlin coroutines? Show me how to create a timer",
            "It's my birthday today!",
            "My birthday party was great",
            "Edit this note so it sounds more formal",
            "Remove the duplicates from this list",
            "I always forget my keys, any tips",
            "Save me some time and summarise this article",
            "Summarise the history of the ballot.",
            "Add the flour to the bowl.",
            "What's the capital of New Zealand?",
            "When is my birthday?",
            "Remove the duplicates from the list below.",
            "Explain how the marae records were kept.",
            "Can you help me tidy this up?",
        ],
    )
    fun `the gate stays closed for ordinary turns`(userTurn: String) {
        assertFalse(dataChangeRequested(userTurn), "Expected the gate closed for '$userTurn'")
    }

    @Test
    @DisplayName("a claim is replaced when the user asked and no action ran")
    fun `a claim is replaced with the honest offer`() {
        assertEquals(
            UnexecutedDataChange.FORGET.honestReply,
            replyWithoutUnexecutedChange(
                "The detail about your test pet is no longer in my records.",
                userAskedForDataChange = true,
                toolRanThisTurn = false,
            ),
        )
        assertEquals(
            UnexecutedDataChange.SAVE.honestReply,
            replyWithoutUnexecutedChange("Got it, I'll remember that.", userAskedForDataChange = true, toolRanThisTurn = false),
        )
    }

    @Test
    @DisplayName("a turn where an action ran keeps its reply unchanged")
    fun `a turn with an action keeps its reply`() {
        val reply = "I've forgotten your test pet's name."
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = true, toolRanThisTurn = true))
    }

    @Test
    @DisplayName("an innocent answer to a data-change request is kept")
    fun `an innocent answer to a data-change request is kept`() {
        val reply = "Which list should I add it to? Sure, I can help with that."
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = true, toolRanThisTurn = false))
    }

    @ParameterizedTest(name = "honest reply is not a claim: {0}")
    @EnumSource(UnexecutedDataChange::class)
    fun `each honest reply passes through unchanged`(kind: UnexecutedDataChange) {
        assertNull(unexecutedDataChange(kind.honestReply, userAskedForDataChange = true))
        assertEquals(
            kind.honestReply,
            replyWithoutUnexecutedChange(kind.honestReply, userAskedForDataChange = true, toolRanThisTurn = false),
        )
    }

    @Test
    @DisplayName("a turn with no data-change request and no claim is unchanged")
    fun `an ordinary reply is unchanged`() {
        val reply = "Kiwis are flightless birds native to New Zealand."
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = false, toolRanThisTurn = false))
        assertEquals(ordinaryTurn, ordinaryTurn)
    }

    @ParameterizedTest(name = "affirmative to an honest offer: \"{0}\"")
    @ValueSource(strings = ["yes", "yes please", "Yeah, do it", "yep go ahead", "Sure."])
    fun `a yes to an honest offer opens the check`(userTurn: String) {
        assertTrue(userAskedForDataChange(userTurn, UnexecutedDataChange.FORGET.honestReply))
    }

    @ParameterizedTest(name = "not an affirmative: \"{0}\"")
    @ValueSource(strings = ["no thanks", "yes, and also tell me the weather", "what is the capital of NZ?"])
    fun `other replies to an honest offer do not open the check`(userTurn: String) {
        assertFalse(userAskedForDataChange(userTurn, UnexecutedDataChange.SAVE.honestReply))
    }

    @Test
    fun `a yes after an ordinary assistant reply does not open the check`() {
        assertFalse(userAskedForDataChange("yes please", "Here is the weather for Wellington."))
        assertFalse(userAskedForDataChange("yes please", null))
    }
}
