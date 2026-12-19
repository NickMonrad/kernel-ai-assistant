package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * #2810: the reminder time question reads naturally whether the item is a verb phrase ("call mum") or a noun
 * phrase ("dentist", "the bins", "my appointment"). The item text is never rewritten — only the joining word
 * ("to" or "about") changes.
 */
class QuickIntentRouterReminderTimeQuestionTest {

    private val router = QuickIntentRouter()

    /** The time question a reminder route asks for [text], or null when it does not ask for the time. */
    private fun timeQuestion(text: String): String? {
        val result = router.route(text)
        val needsSlot = result as? QuickIntentRouter.RouteResult.NeedsSlot ?: return null
        if (needsSlot.intent.intentName != "add_reminder" || needsSlot.missingSlot.name != "time") return null
        return needsSlot.missingSlot.buildPrompt(needsSlot.intent.params)
    }

    @Test
    fun `a verb item reads remind you to`() {
        assertEquals(
            "What time should I remind you to call mum?",
            timeQuestion("remind me to call mum on monday"),
        )
    }

    @Test
    fun `a noun item reads remind you about`() {
        assertEquals(
            "What time should I remind you about dentist?",
            timeQuestion("remind me to dentist on monday"),
        )
    }

    @Test
    fun `a noun item with an article reads remind you about`() {
        assertEquals(
            "What time should I remind you about the bins?",
            timeQuestion("remind me to the bins on monday"),
        )
    }

    @Test
    fun `a noun item with a possessive reads remind you about`() {
        assertEquals(
            "What time should I remind you about my appointment?",
            timeQuestion("remind me to my appointment on monday"),
        )
    }

}