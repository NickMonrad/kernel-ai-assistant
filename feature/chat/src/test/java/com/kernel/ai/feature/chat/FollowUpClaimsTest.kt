package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3422 — "I've got that saved" and "Added eggs to your list" when nothing was. */
class FollowUpClaimsTest {

    private fun shown(
        reply: String, follows: Boolean = true, ran: Boolean = false, removal: RemovalAsked = RemovalAsked.ORDINARY, said: String = "And eggs too", before: String = "Add milk to my shopping list", savedEarlier: Boolean = false,
    ) = replyWithoutUnexecutedChange(
        reply, userAskedForDataChange = false, toolRanThisTurn = ran, removalAsked = removal, talk = TurnTalk(said, before, savedEarlier, follows),
    )

    private fun claimsKept(reply: String, said: String, before: String = "", savedEarlier: Boolean = false) = TurnTalk(said, before, savedEarlier).claimsKept(reply)

    private val notDone = UnexecutedDataChange.NOT_DONE.honestReply

    @Test
    fun `a claim after a follow-up to an action gets the true line`() {
        for (reply in listOf(
            "Right then, so I've got that saved. It's good to know you're allergic to shellfish and eggs.",
            "No worries. I\u2019ve made a note in your preferences that you're allergic to shellfish and eggs. That way, I'll keep those things out of your list going forward.",
            "Righto, got it. Thanks for letting me know about your allergies\u2014shellfish and eggs. I'll keep that in mind.",
            "Added eggs to your shopping list.", "Sweet as, added eggs to the shopping list!", "I've popped eggs on your groceries list.", "Eggs are on the list too.",
            "Done, added it to your shopping list.", "Noted!",
        )) {
            assertEquals(notDone, shown(reply), reply)
            assertEquals(reply, shown(reply, ran = true), reply)
        }
        for (reply in listOf("Reminder set for 6 pm to call Mum.", "Your reminder's set for 6.", "I'll remind you at 6.")) {
            assertEquals(notDone, shown(reply, said = "And one to call mum at 6", before = "Remind me to put the bins out at 9"), reply)
        }
        assertEquals(notDone, shown("Timer set for 20 minutes.", said = "and another for the rice", before = "Set a timer for 20 minutes called pasta"))
    }

    @Test
    fun `what is true of an earlier turn stays`() {
        for (reply in listOf(
            "Milk is on your shopping list. Want eggs too?", "I've got your peanut allergy noted, so here's a nut-free idea.", "Thanks for sharing your day!", "I've made a note of the chords for you.", "I've updated your profile text.",
        )) assertEquals(reply, shown(reply), reply)
        assertEquals("Your alarm is set for 7.", shown("Your alarm is set for 7.", said = "make it 8", before = "Wake me at 7"))
        // An earlier save in the chat does not make a claim after a follow-up true.
        for (reply in listOf("I've got that saved.", "Noted.", "I'll keep that in mind.")) assertEquals(notDone, shown(reply, savedEarlier = true), reply)
        assertEquals("I've got your peanut allergy noted.", shown("I've got your peanut allergy noted.", savedEarlier = true))
        assertEquals(notDone, shown("Right then, so I've got that saved. It's good to know you're allergic to shellfish and eggs.", savedEarlier = true))
    }

    @Test
    fun `an honest or ordinary reply after a follow-up stays`() {
        for (reply in listOf(
            "Got it!", "Do you want eggs on your shopping list?", "I can add eggs to your shopping list if you like.", "I haven't added eggs to your list.",
            "Eggs are a good source of protein.", "Milk is already on your shopping list.", "Sorry, I couldn't do that one.", "Which list do you mean?",
        )) assertEquals(reply, shown(reply), reply)
    }

    @Test
    fun `the same words in another turn are not about an action`() {
        for (reply in listOf("Added salt to the list of ingredients below.", "Thanks for letting me know!", "Noted, sounds fun.", "Got it!", "Eggs are on the list of common allergens.")) {
            assertEquals(reply, shown(reply, follows = false), reply)
            assertFalse(claimsKept(reply, "I'm off to the beach"), reply)
        }
    }

    @Test
    fun `cancel the pasta one is a request to cancel`() {
        for (said in listOf("Cancel the pasta one", "can you stop the pasta one please", "delete the second alarm thing")) {
            val asked = removalAskedAfterAction(removalAsked(said, "Timer set for 20 minutes."), said)
            assertEquals(UnexecutedDataChange.REMOVE.honestReply, shown("Cancelled the pasta timer.", removal = asked), said)
        }
        assertEquals(RemovalAsked.ORDINARY, removalAskedAfterAction(RemovalAsked.ORDINARY, "and eggs too"))
    }

    @Test
    fun `what asks for more of an action`() {
        for (said in listOf("And eggs too", "oh and bread", "can you put butter on there too?", "And one to call mum at 6", "Cancel the pasta one", "make it 15", "eggs as well", "another one for 10 minutes")) assertTrue(asksForMoreOfAction(said), said)
        for (said in listOf(
            "thanks", "cheers mate", "sweet as", "and how are you?", "did you add it?", "what's on it?", "thank you too", "I'm allergic to eggs too", "and what about tomorrow?", "my son is allergic too", "you too", "awesome",
        )) assertFalse(asksForMoreOfAction(said), said)
    }

    /** The chat looks at these only after a save that was refused. */
    @Test
    fun `a finished save is a claim when it can be about this turn`() {
        val claims = listOf(
            "So I've got that saved.", "I've got your egg allergy saved.", "I have made a note in your preferences that you don't eat eggs.", "I've made a note of that.", "Righto, that's saved.", "I've updated your preferences.",
        )
        for (reply in claims) {
            assertTrue(claimsKept(reply, "I don't eat eggs"), reply)
            assertFalse(claimsKept(reply, "Do you know what I don't eat?"), reply)
            for (said in listOf("cheers", "thanks heaps mate", "sweet as, bye!", "good night")) assertFalse(claimsKept(reply, said, "Remember I'm allergic to peanuts"), "$said / $reply")
        }
        assertTrue(claimsKept("I've made a note that your son hates broccoli.", "he can't stand it", "My son tried broccoli"))
        for (reply in listOf(
            "Got it!", "Noted, sounds fun.", "Want me to make a note of that?", "I haven't made a note of that.", "I can make a note of that if you like.", "If you turn on sync, it's saved to the cloud.",
            "I've made a note of the steps below.", "I've made a note of the chords for you.", "I've updated your profile text.", "I've got your peanut allergy noted, so here's an idea.", "She said \"I've got that saved\".", "That's good to know.", "You've got that saved in your photos.",
        )) assertFalse(claimsKept(reply, "I don't eat eggs"), reply)
        assertFalse(claimsKept("I've got that saved.", "I don't eat eggs", savedEarlier = true))
        assertTrue(claimsKept("I've got that saved, no eggs.", "I don't eat eggs", savedEarlier = true))
    }

    @Test
    fun `a true save is not a claim`() {
        assertFalse(looksLikeToolConfirmation("I've got that saved.", savedMemory = "Nick is allergic to eggs"))
    }
}
