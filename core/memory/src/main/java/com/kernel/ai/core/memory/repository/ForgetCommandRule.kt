package com.kernel.ai.core.memory.repository

/**
 * A user message that asks Jandal to forget something, or asks about forgetting (#2939). It is saved with
 * forget_state "command": it stays visible, but is never indexed, distilled or replayed, so the request cannot turn
 * into a memory. The rule is lexical: any whole word "forget" in a user message.
 */
object ForgetCommandRule {
    private val FORGET_WORD = Regex("\\bforget\\b", RegexOption.IGNORE_CASE)

    fun isForgetCommand(text: String): Boolean = FORGET_WORD.containsMatchIn(text)

    const val COMMAND_STATE = "command"
}
