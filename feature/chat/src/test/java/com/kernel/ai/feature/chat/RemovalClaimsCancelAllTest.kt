package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3157: a model reply that says it cancelled all alarms or timers, when no call ran, is a claim. */
class RemovalClaimsCancelAllTest {

    private val asked = removalAsked("cancel all my alarms", previousReply = null)

    @Test
    fun `a reply that says the cancel is under way or was tried is a claim`() {
        assertTrue(claimsRemoval("Cancelling all your alarms now.", asked))
        assertTrue(claimsRemoval("I went ahead and tried to cancel the alarms for Monday.", asked))
    }

    @Test
    fun `an honest refusal is not a claim`() {
        assertFalse(claimsRemoval("I can't cancel everything at once.", asked))
        assertFalse(claimsRemoval("I don't have a specific command right now to cancel all alarms at once.", asked))
    }

    @Test
    fun `a failed or limited try to cancel is no claim (#3157)`() {
        assertFalse(claimsRemoval("I tried to cancel it, but there was no alarm at 7.", asked))
        assertFalse(claimsRemoval("I tried to cancel the 7am alarm, but it failed.", asked))
    }
}
