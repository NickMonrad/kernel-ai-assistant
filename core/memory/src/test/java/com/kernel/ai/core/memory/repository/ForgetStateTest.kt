package com.kernel.ai.core.memory.repository

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3050: a reply saved at any moment of a forget is either read by it or counted as saved since. */
class ForgetStateTest {

    @Test
    fun `a reply saved while a forget runs is marked, before and after the count goes up`() = runTest {
        val turnBegan = ForgetState.forgets()
        assertFalse(ForgetState.forgotSince(turnBegan))
        ForgetState.whileForgetting {
            assertTrue(ForgetState.forgotSince(turnBegan), "between the read and the transaction")
            ForgetState.forgetRan()
            assertTrue(ForgetState.forgotSince(turnBegan))
            assertTrue(ForgetState.forgotSince(ForgetState.forgets()), "a turn that began during the forget")
        }
        assertTrue(ForgetState.forgotSince(turnBegan), "after the forget")
        assertFalse(ForgetState.forgotSince(ForgetState.forgets()), "a turn that began after it")
    }

    @Test
    fun `a forget that ends without forgetting, or fails, marks nothing later`() = runTest {
        val turnBegan = ForgetState.forgets()
        ForgetState.whileForgetting { }
        runCatching { ForgetState.whileForgetting<Unit> { error("failed") } }
        assertFalse(ForgetState.forgotSince(turnBegan))
    }
}
