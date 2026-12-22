package com.kernel.ai.core.memory.repository

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ForgetCommandRuleTest {

    @Test
    fun forgetRequestsAndQuestionsAreCommands() {
        assertTrue(ForgetCommandRule.isForgetCommand("forget that my dog is called Biscuit"))
        assertTrue(ForgetCommandRule.isForgetCommand("Can you Forget what I said about Biscuit?"))
    }

    @Test
    fun otherWordsAreNotCommands() {
        assertFalse(ForgetCommandRule.isForgetCommand("My dog is called Biscuit"))
        assertFalse(ForgetCommandRule.isForgetCommand("Forgotten: my dog is called Biscuit"))
    }

    @Test
    fun aWholeWordForgetOverMatchesOnPurpose() {
        // Known trade-off (#2939): "I always forget my keys" is kept out of distillation, indexing and replay.
        assertTrue(ForgetCommandRule.isForgetCommand("I always forget my keys"))
    }
}
