package com.kernel.ai.core.skills.intent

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
}
