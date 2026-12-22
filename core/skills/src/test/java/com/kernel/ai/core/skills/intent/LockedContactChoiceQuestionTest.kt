package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The held question on a locked phone names the bound contact after a did-you-mean yes (#2980). */
class LockedContactChoiceQuestionTest {

    @Test
    fun `before a did-you-mean yes the question names the said words`() {
        assertEquals(
            "Call Mark Smith? Say yes to call.",
            LockedActionPolicy.questionFor("make_call", mapOf("contact" to "Mark Smith")),
        )
    }

    @Test
    fun `after a did-you-mean yes the question names the bound contact`() {
        assertEquals(
            "Call Mary Smith? Say yes to call.",
            LockedActionPolicy.questionFor(
                "make_call",
                mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to "7", CONTACT_CHOICE_NAME to "Mary Smith"),
            ),
        )
    }

    @org.junit.jupiter.api.AfterEach
    fun resetGate() {
        LockedActionGate.cancelPending()
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    @Test
    fun `a model call holding a choice id and name asks about the said name only (review r1 H6)`() {
        LockedActionGate.install(locked = { true }, optIn = { true })
        val result = LockedActionGate.check(
            SkillCall(
                skillName = "make_call",
                arguments = mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to "2", CONTACT_CHOICE_NAME to "Tom Hale"),
                route = IntentRoute.LLM_TOOL,
            ),
        )
        val failure = org.junit.jupiter.api.Assertions.assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals("Call Mark Smith? Say yes to call.", failure.error)
    }

    @Test
    fun `a choice id without its name is stripped before the gate holds it (review r1 H6)`() {
        LockedActionGate.cancelPending()
        LockedActionGate.beginTurn("choice-only")
        LockedActionGate.install(locked = { true }, optIn = { true })
        val result = LockedActionGate.check(
            SkillCall(
                skillName = "make_call",
                arguments = mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to "2"),
                route = IntentRoute.OTHER,
            ),
        )
        val failure = org.junit.jupiter.api.Assertions.assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals("Call Mark Smith? Say yes to call.", failure.error)
    }
}
