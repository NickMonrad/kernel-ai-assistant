package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/** #2864: a reply that claims a change to the user's data, with no tool that ran, must not be shown as done. */
@DisplayName("unexecutedDataChange (#2864)")
internal class UnexecutedDataChangeTest {

    @ParameterizedTest(name = "claim: \"{0}\"")
    @ValueSource(
        strings = [
            // forget / delete / remove
            "I've forgotten your test pet's name.",
            "I have deleted that memory.",
            "Done, I deleted your birthday.",
            "The detail about your test pet is no longer in my records.",
            "Your reminder has been removed.",
            "I've deleted the note about your flight.",
            "Done! Your pet's name is forgotten.",
            // save / remember / note
            "I've saved that to memory.",
            "I've saved your birthday for the 14th of May.",
            "Memory saved!",
            "I've noted that for you.",
            "Your date of birth has been saved.",
            "I have saved the name.",
            // add
            "I've added milk to your shopping list.",
            "Added to your shopping list.",
            "Item added to your list.",
            "I've added that to your calendar.",
            // set
            "Your reminder is set for 7am.",
            "I've set a timer for 10 minutes.",
            "Alarm set for 7:00 AM.",
        ],
    )
    fun `claims a completed data change`(reply: String) {
        assertNotNull(unexecutedDataChange(reply), "Expected a claim for '$reply'")
    }

    @ParameterizedTest(name = "not a claim: \"{0}\"")
    @ValueSource(
        strings = [
            // offers and questions
            "Do you want me to forget your pet's name?",
            "Shall I save that?",
            "I can remember that for you.",
            "I could add that to your list if you want.",
            // future tense
            "I'll remember that for next time.",
            "I'll forget your pet's name if you want.",
            // negations
            "I haven't saved that yet.",
            "I didn't remove your reminder.",
            // quoted text
            "You asked me to say \"I've saved that\".",
            // general knowledge and other senses
            "Kiwis saved the forest birds from extinction.",
            "The file has been saved to the downloads folder.",
            "Removing the lid first makes it easier.",
            "I removed the lid, then wiped the bench.",
            "I've removed the stain from the shirt.",
            "Add milk to your shopping list.",
            "Set a timer for ten minutes before you start.",
            "I forgot to mention that the shop closes early.",
            "Your alarm went off at seven this morning.",
        ],
    )
    fun `does not claim when the sentence is an offer, question, future, negated or quoted`(reply: String) {
        assertNull(unexecutedDataChange(reply), "Expected no claim for '$reply'")
    }

    @ParameterizedTest(name = "honest reply is not a claim: {0}")
    @EnumSource(UnexecutedDataChange::class)
    fun `each honest reply passes through unchanged`(kind: UnexecutedDataChange) {
        assertNull(unexecutedDataChange(kind.honestReply))
        assertEquals(kind.honestReply, replyWithoutUnexecutedChange(kind.honestReply, toolRanThisTurn = false))
    }

    @Test
    @DisplayName("a turn where a tool ran keeps its reply unchanged")
    fun `a turn with a successful tool keeps its reply`() {
        val reply = "I've forgotten your test pet's name."
        assertEquals(reply, replyWithoutUnexecutedChange(reply, toolRanThisTurn = true))
    }

    @Test
    @DisplayName("a turn with no tool replaces a claim with the honest reply for that kind")
    fun `a model-only claim is replaced with an honest offer`() {
        assertEquals(
            UnexecutedDataChange.FORGET.honestReply,
            replyWithoutUnexecutedChange("The detail about your test pet is no longer in my records.", toolRanThisTurn = false),
        )
        assertEquals(
            UnexecutedDataChange.SAVE.honestReply,
            replyWithoutUnexecutedChange("I've saved your birthday for the 14th of May.", toolRanThisTurn = false),
        )
    }

    @Test
    @DisplayName("a normal reply with no claim is unchanged")
    fun `a normal reply is unchanged`() {
        val reply = "Kiwis are flightless birds native to New Zealand."
        assertEquals(reply, replyWithoutUnexecutedChange(reply, toolRanThisTurn = false))
    }
}
