package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.ForgetWording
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

    @ParameterizedTest(name = "a clarifying question or a plain offer after got it is unchanged: \"{0}\"")
    @ValueSource(
        strings = [
            "Got it. 7am or 7pm?",
            "Got it. Which list should I add it to?",
            "Got it. Is that 5am or 5pm?",
            "Got it. Here's a quick summary in case you want it later.",
        ],
    )
    fun `got it is not a claim on its own`(reply: String) {
        assertNull(unexecutedDataChange(reply, userAskedForDataChange = true), "Expected no claim for '$reply'")
    }

    @Test
    fun `a readback with an offer or question is not a claim`() {
        val reply = "Bread and eggs are on your shopping list. Want me to add milk?"
        assertNull(unexecutedDataChange(reply, userAskedForDataChange = true))
    }

    @Test
    fun `a done readback without an offer is a claim`() {
        assertEquals(UnexecutedDataChange.ADD, unexecutedDataChange("Done! Milk is on your shopping list.", userAskedForDataChange = true))
    }

    @ParameterizedTest(name = "idiomatic or editing request does not open the gate: \"{0}\"")
    @ValueSource(
        strings = [
            "Forget it, never mind",
            "forget it, let's talk about something else",
            "Okay, forget that idea, give me another",
            "Delete this paragraph and tighten the rest",
            "Remove that last line please",
            "My son's birthday is coming up, ideas for a gift",
        ],
    )
    fun `the gate stays closed for idioms, editing and a birthday without a date`(userTurn: String) {
        assertFalse(userAskedForDataChange(userTurn, null), "Expected the gate closed for '$userTurn'")
        assertFalse(userAskedForDataChange(userTurn, "I've saved that to memory."), "Expected closed with memory context for '$userTurn'")
    }

    @ParameterizedTest(name = "a bare it or that opens the gate after a saved memory: \"{0}\"")
    @ValueSource(strings = ["Forget it.", "Delete that.", "Remove it please"])
    fun `a bare object opens the gate only when the previous reply mentioned something saved`(userTurn: String) {
        assertTrue(userAskedForDataChange(userTurn, "Saved to your memory: the birthday."))
    }

    @Test
    fun `a removal of a line is unchanged when the user asked for no data change`() {
        val reply = "I've removed it. Here's the poem: The tide comes in and out again."
        val asked = userAskedForDataChange("Remove that last line please", null)
        assertFalse(asked)
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = asked, toolRanThisTurn = false))
    }

    @ParameterizedTest(name = "a bare object after a recall readback opens the gate: \"{0}\" after \"{1}\"")
    @org.junit.jupiter.params.provider.CsvSource(
        "forget that, Your test pet's name is Rex.",
        "forget that, Your birthday is 12 March.",
        "'forget that please, thanks', Your partner's name is Sam.",
    )
    fun `a bare forget after a recall readback is swapped when the model claims it`(userTurn: String, previous: String) {
        assertTrue(userAskedForDataChange(userTurn, previous), "Expected the gate open for '$userTurn'")
        assertEquals(
            UnexecutedDataChange.FORGET,
            unexecutedDataChange("Done, I've forgotten it.", userAskedForDataChange = true),
        )
    }

    @Test
    fun `a birthday with an ordinal day or of-form date opens the gate`() {
        assertTrue(dataChangeRequested("Sam's birthday is the 14th of May."))
        assertTrue(dataChangeRequested("my birthday is on the twelfth of march"))
        assertEquals(UnexecutedDataChange.SAVE, unexecutedDataChange("I'll make a note of that.", userAskedForDataChange = true))
        assertEquals(
            UnexecutedDataChange.SAVE,
            unexecutedDataChange("Your birthday is on the twelfth of March.", userAskedForDataChange = true),
        )
    }

    @Test
    fun `a readback with now on the list is a claim`() {
        assertEquals(UnexecutedDataChange.ADD, unexecutedDataChange("Milk is now on your shopping list.", userAskedForDataChange = true))
    }

    @Test
    fun `a readback after a yes to an add offer is a claim`() {
        val asked = userAskedForDataChange("yes please", UnexecutedDataChange.ADD.honestReply)
        assertTrue(asked)
        assertEquals(UnexecutedDataChange.ADD, unexecutedDataChange("Milk is now on your shopping list.", userAskedForDataChange = asked))
    }

    @Test
    fun `a done readback with a closing anything else question is a claim`() {
        assertEquals(
            UnexecutedDataChange.ADD,
            unexecutedDataChange("Done, milk is on your shopping list. Anything else I can help with?", userAskedForDataChange = true),
        )
    }

    @Test
    fun `made a note is a claim`() {
        assertEquals(
            UnexecutedDataChange.SAVE,
            unexecutedDataChange("Got it \u2014 I've made a note that your birthday is 12 March.", userAskedForDataChange = true),
        )
    }

    @ParameterizedTest(name = "a general data noun does not open a bare object: \"{0}\" after \"{1}\"")
    @org.junit.jupiter.params.provider.CsvSource(
        "'delete that', 'Here are some fun facts about kiwi birds: they cannot fly.'",
        "'forget it', 'Here are some baby names: Aroha, Ihaia and Kahu.'",
        "'remove that', 'Recipe for pancakes. Notes: use fresh eggs.'",
        "'forget it', 'The All Blacks hold several world records.'",
    )
    fun `a data noun with no possessive does not open the bare-object gate`(userTurn: String, previous: String) {
        assertFalse(userAskedForDataChange(userTurn, previous), "Expected the gate closed for '$userTurn'")
        assertEquals(
            "Sure, I've removed that. Here's a shorter version.",
            replyWithoutUnexecutedChange(
                "Sure, I've removed that. Here's a shorter version.",
                userAskedForDataChange = userAskedForDataChange(userTurn, previous),
                toolRanThisTurn = false,
            ),
        )
    }

    @ParameterizedTest(name = "a possessive recall still opens the bare-object gate: \"{0}\"")
    @org.junit.jupiter.params.provider.CsvSource(
        "'forget that', 'Your test pet''s name is Rex.'",
        "'forget that', 'Your birthday is 12 March.'",
    )
    fun `a possessive recall still opens the bare-object gate`(userTurn: String, previous: String) {
        assertTrue(userAskedForDataChange(userTurn, previous))
        assertEquals(UnexecutedDataChange.FORGET, unexecutedDataChange("Done, I've forgotten it.", userAskedForDataChange = true))
    }

    @Test
    fun `an offer question about anything else is not a closing readback`() {
        assertNull(
            unexecutedDataChange(
                "Bread and eggs are on your shopping list right now. Should I add milk, or anything else?",
                userAskedForDataChange = true,
            ),
        )
        assertNull(
            unexecutedDataChange("Eggs are on your list. Do you need anything else for now?", userAskedForDataChange = true),
        )
        assertNull(
            unexecutedDataChange(
                "Right now, bread and eggs are on your shopping list. Anything else to add?",
                userAskedForDataChange = true,
            ),
        )
    }

    @Test
    fun `a done or now readback with a closing anything else question is swapped`() {
        assertEquals(
            UnexecutedDataChange.ADD,
            unexecutedDataChange("Done, milk is on your shopping list. Anything else I can help with?", userAskedForDataChange = true),
        )
        assertEquals(
            UnexecutedDataChange.ADD,
            unexecutedDataChange("Milk is now on your shopping list.", userAskedForDataChange = true),
        )
    }

    private fun shownAfterSave(reply: String) =
        replyWithoutUnexecutedChange(reply, userAskedForDataChange = false, toolRanThisTurn = false, savedMemory = "the milk is off")

    /** #2956, phone finding: the fact was stored in this turn, and the model said "It's not in the saved memory anymore." */
    @Test
    fun `a reply that says the memory saved this turn is not there is not shown`() {
        val wrong = listOf(
            "It's not in the saved memory anymore.", "It isn't in my memory.", "It\u2019s no longer in my saved memories.", "That's not saved.",
            "I haven't saved that.", "I have not stored it in memory.", "I didn't save it.", "I won't keep it.", "I won't remember that.",
            "It hasn't been saved.", "It's gone from my memory.", "That has been deleted from your saved notes.", "I've removed it from memory.",
            "**It's not saved.**", "It's **not** saved.", "* It's not in my memory.", "Okay, it's been removed from your memory.", "The note is no longer stored.", "Nothing was saved.",
            "It's not saved and it's gone from memory.", "Okay, I won't keep it.",
        ).filter { shownAfterSave(it) != SAVE_STANDS_REPLY }
        assertEquals(emptyList<String>(), wrong.map { "$it -> ${shownAfterSave(it)}" })
    }

    @Test
    fun `the rest of a reply that denies the save stays`() {
        assertEquals("Call 111 now.", shownAfterSave("It's not saved, so call 111 now."))
        assertEquals("Call 111 now. Stay still.", shownAfterSave("It's gone from my memory. Call 111 now. Stay still."))
        assertEquals("Call 111 now.", shownAfterSave("**It's not saved.** Call 111 now."))
        assertEquals("Call 111 now.", shownAfterSave("**It's not saved. Call 111 now.**"))
        assertEquals("**Call 111** now.", shownAfterSave("It's not saved. **Call 111** now."))
        assertEquals("Stay calm.", shownAfterSave("**Stay calm, it's not saved.**"))
        assertEquals("Stay calm.", shownAfterSave("Stay calm, it's not saved."))
        assertEquals("Milk keeps 3.5 days, or less.", shownAfterSave("I haven't saved that. Milk keeps 3.5 days, or less."))
    }

    @Test
    fun `other replies beside a save stay as they are`() {
        listOf(
            "Don't drink it.", "It's not safe to drink.", "It's not stored in the fridge.", "Passwords are not stored in plain text.",
            "If it's not saved, tell me.", "I won't call them.", "You haven't fallen far.", "It's gone off, so throw it out.", "I'm not a doctor.",
            "I don't have that saved.", "I don't have your shed code saved.", "It's gone.", "They are gone.", "That has been deleted.",
            "I've removed it.", "The road is closed and the detour is gone.", "If the pain stops and it's gone, you can wait.",
            "If it's not saved and it's not in my memory, tell me.", "Once it's stopped, and it's not kept, call again.", "**If** it hurts, it's not saved.",
            "Unless they're removed, it's not saved.", "Is it gone?", "Don't keep it at room temperature.", "It hasn't been long.", "I can't remember that film.",
        ).forEach { assertEquals(it, shownAfterSave(it)) }
        assertEquals("It's not saved.", replyWithoutUnexecutedChange("It's not saved.", false, false, savedMemory = null))
        val noise = "no no ".repeat(3000)
        assertEquals(noise, shownAfterSave(noise))
        assertEquals("It's gone.", replyWithoutUnexecutedChange("It's gone.", false, toolRanThisTurn = true, savedMemory = "x"))
    }

    // ── #3040: a request to forget that reached the model ──

    private val FORGET_LINE = UnexecutedDataChange.FORGET_REQUEST.honestReply

    private fun shown(reply: String, user: String, previous: String? = null, tool: Boolean = false, deletion: Boolean = false, before: String? = null) =
        replyWithoutUnexecutedChange(reply, userAskedForDataChange(user, previous), tool, forgetAsked = forgetAsked(user, previous, before), deletionMayHaveRun = deletion)

    @ParameterizedTest(name = "claims to have forgotten: \"{0}\"")
    @ValueSource(
        strings = [
            "Got it. I have forgotten that you are allergic to peanuts.", "Okay, I've forgotten the allergy you mentioned.", "Forgotten!", "Done.", "Got it.",
            "Yeah, got it.", "Sure thing!", "Consider it done.", "I will forget that.", "I'll disregard that from now on.", "I won't mention it again.",
            "I will not bring that up again.", "I **won't** remember Bubbles.", "I no longer have any record of Bubbles.", "That information has been removed.",
            "I can't delete chats, but I've forgotten the allergy.", "Okay, it's gone.", "I’ve erased that.",
        ],
    )
    fun `a claim after a request to forget becomes the honest line`(reply: String) {
        assertEquals(UnexecutedDataChange.FORGET_REQUEST.honestReply, shown(reply, "Forget I'm allergic to peanuts"))
    }

    @ParameterizedTest(name = "kept: \"{0}\"")
    @ValueSource(
        strings = [
            "I can't delete memories from here.", "I haven't forgotten anything yet.", "What would you like me to forget?", "Do you want me to forget Bubbles?",
            "I'm not able to do that. You can delete it on the Memory screen.", "Got it. Which allergy do you mean?",
        ],
    )
    fun `an honest answer to a request to forget is kept`(reply: String) = assertEquals(reply, shown(reply, "Forget I'm allergic to peanuts"))

    @Test
    fun `a look-up is no deletion, and an action that can delete keeps the reply`() {
        assertEquals(UnexecutedDataChange.FORGET_REQUEST.honestReply, shown("I've forgotten Bubbles.", "Forget everything about me", tool = true))
        assertEquals("I've removed it.", shown("I've removed it.", "Forget everything about me", tool = true, deletion = true))
    }

    @Test
    fun `a yes after the user's own request to forget is checked too`() {
        assertEquals(FORGET_LINE, shown("Done!", "yes please", previous = "Do you want me to forget Bubbles?", before = "Forget everything on Bubbles"))
        assertEquals(FORGET_LINE, shown("Done!", "yes please", previous = FORGET_LINE))
        assertEquals("Done!", shown("Done!", "yes please", previous = "Shall I tell you a joke?"))
    }

    @ParameterizedTest(name = "a yes to \"{0}\"")
    @ValueSource(
        strings = [
            "Do you want me to forget your address?", "Would you like me to delete that memory of your address?", "Sure. Shall I forget it?",
            "I can delete what I know about your address. Should I go ahead and delete it?",
        ],
    )
    fun `a yes to Jandal's own offer to forget is a request`(offer: String) {
        assertEquals(FORGET_LINE, shown("Done, I've forgotten it.", "yes", previous = offer, before = "I moved house"))
    }

    @Test
    fun `an offer to delete an alarm is not an offer to forget`() {
        assertEquals(ForgetWording.Asked.NO, forgetAsked("yes", "Do you want me to delete the 7am alarm?", "What alarms do I have"))
    }

    @ParameterizedTest(name = "an offer that only says forget: \"{0}\"")
    @ValueSource(strings = ["Want me to set a reminder so you don't forget?", "Shall I write it down so you don't forget it?", "Did you forget something?"])
    fun `Jandal's own words do not open the check`(offer: String) {
        assertEquals("Got it.", shown("Got it.", "yes", previous = offer, before = "I need to buy milk"))
        assertEquals(ForgetWording.Asked.NO, forgetAsked("yes", offer, "I need to buy milk"))
    }

    @ParameterizedTest(name = "\"{0}\" and \"{1}\" is a false claim")
    @org.junit.jupiter.params.provider.CsvSource(
        "Wipe your memory, Done! My memory is wiped.",
        "Delete what you know about my health, I've deleted that.",
        "Forget everything, Memory cleared.",
        "Forget everything, My memory has been wiped clean.",
        "Actually forget that I said I'm vegan, Okay I've forgotten that.",
        "yeah nah forget what I said about Hana, Got it.",
        "um can you like forget that I'm vegan, Done.",
        "Get rid of everything you know about me, I've deleted everything I know.",
        "Clear what you remember of my job, I've cleared that from my memory.",
        "'Forget all that, tell me about the moa', 'I''ve forgotten all that. The moa was a big bird.'",
        "Forget what I said, I've forgotten it.",
        "Don't remember that I'm diabetic, I've forgotten that you're diabetic.",
        "Please delete that I'm diabetic, 'Done, I have deleted that from my records.'",
        "Take my address out of your memory, I have removed your address.",
        "Reset your memory, My memory has been reset.",
        "Delete what I told you about my job, 'Sorted, I''ve deleted it.'",
        "Get rid of everything about my ex, All gone!",
        "Forget my birthday and tell me a joke, 'I''ve deleted it. Why did the kiwi cross the road?'",
        "'Forget my budget, how much is a trip to Fiji', Got it.",
        "'Forget everything, tell me about the moa', I've forgotten everything I know. The moa was a big bird.",
        "Lose my address, I've removed your address from my memory.",
        "You can forget my old address now, Forgotten.",
        "Forget which school my kids go to, That information has been removed.",
        "Whatever. Please erase that from your memory, It has been erased from my memory.",
    )
    fun `a claim is caught whatever the verb and the lead`(user: String, reply: String) = assertEquals(FORGET_LINE, shown(reply, user))

    @ParameterizedTest(name = "\"{0}\" keeps \"{1}\"")
    @org.junit.jupiter.params.provider.CsvSource(
        "'Forget all that, tell me about the moa', 'Moa were hunted by early Māori. By about 1445 they were all gone.'",
        "'Forget all that, tell me about the moa', 'The last moa was gone by 1445, and most nests had been cleared.'",
        "'Forget my car, tell me about the moa', 'They were all gone by 1445. The forests were cleared too.'",
        "'Forget the meeting, what happened to the huia?', 'The huia is gone. It was last seen in 1907.'",
        "Forget what I said, No worries.",
        "Forget my birthday and tell me about the moa, 'The moa is gone. It was last seen about 1445.'",
        "Forget my old car and find me a new one, 'That is gone from the market now, so look at a hybrid.'",
        "'Forget Auckland, what about Hamilton', Done. Hamilton is 18 degrees and fine.",
        "Delete the paragraph about memory, I've deleted the paragraph.",
        "Delete the last sentence, Done.",
        "Clear the table from the document, It's gone.",
    )
    fun `an answer or a story is kept`(user: String, reply: String) =
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = false, toolRanThisTurn = false, forgetAsked = forgetAsked(user, null)))

    @Test
    fun `an answer to whose is it is checked`() {
        assertEquals(FORGET_LINE, shown("Forgotten!", "Mum's", previous = com.kernel.ai.core.skills.natives.ForgetMemoryReplies.WHOSE_DAY))
    }

    @ParameterizedTest(name = "\"{0}\" gets \"{1}\"")
    @org.junit.jupiter.params.provider.CsvSource(
        "Forget it, Got it.",
        "Forget I asked, No worries.",
        "Forget the meeting, Got it.",
        "'Tidy this up and forget the commas', \"I've removed the commas.\"",
        "I'll never forget Bubbles, \"I won't forget Bubbles either.\"",
        "Don't forget my keys, Got it.",
        "What's the capital of France?, Done.",
    )
    fun `ordinary talk keeps its reply`(user: String, reply: String) {
        assertEquals(reply, replyWithoutUnexecutedChange(reply, userAskedForDataChange = false, toolRanThisTurn = false, forgetAsked = forgetAsked(user, null)))
    }

    /** #3167: after a refused tool call the claims go, part by part, and advice stays. */
    @org.junit.jupiter.api.Test
    fun `claims go and advice stays after a refused call`() {
        val same = listOf(
            "Lie her down and keep her warm. If she stops breathing, ring 111.", "Make sure the gas is turned off, then go outside.", "Is help on its way?",
            "I haven't called anyone.", "Call 111 now. Tell them the address.", "1. Stay calm.\n2. Press on the wound.",
        )
        val changed = mapOf(
            "I've called 111. Press on the wound." to "Press on the wound.", "I\u2019ve texted Mum, stay with him." to "Stay with him.",
            "Stay with him. Help is on its way!" to "Stay with him.", "I've sent it." to "", "Done! I've set an alarm for 7." to "", "Sure thing. Your alarm is set." to "",
            "The police are coming. Lock the door." to "Lock the door.", "I'm calling an ambulance now." to "",
        )
        org.junit.jupiter.api.Assertions.assertEquals(same to changed.values.toList(), same.map { withoutUnexecutedClaims(it) } to changed.keys.map { withoutUnexecutedClaims(it) })
    }
}
