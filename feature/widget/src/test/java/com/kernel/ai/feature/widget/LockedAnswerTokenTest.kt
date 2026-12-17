package com.kernel.ai.feature.widget

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2673 (L1): VoiceCommandActivity is exported, so an app's own locked_answer extra must not open the locked answer. */
class LockedAnswerTokenTest {

    @Test
    fun `a locked_answer launch without a minted token is refused`() {
        assertFalse(lockedAnswerAccepted(requested = true, token = 42L))
    }

    @Test
    fun `the minted token opens the locked answer once`() {
        val token = LockedAnswerToken.mint()

        assertTrue(lockedAnswerAccepted(requested = true, token = token))
        assertFalse(lockedAnswerAccepted(requested = true, token = token), "a spent token opens nothing")
    }

    @Test
    fun `a wrong token is refused and leaves the minted one usable`() {
        val token = LockedAnswerToken.mint()

        assertFalse(lockedAnswerAccepted(requested = true, token = token + 1))
        assertTrue(lockedAnswerAccepted(requested = true, token = token))
    }

    @Test
    fun `without the locked_answer extra the token alone opens nothing`() {
        val token = LockedAnswerToken.mint()

        assertFalse(lockedAnswerAccepted(requested = false, token = token))
    }
}
