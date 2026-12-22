package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.slot.ContactChoiceResolver.Outcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/** The reply table for "Did you mean Mary Smith?" (#2980). Made-up names only. */
class ContactChoiceResolverTest {

    private val suggested = "Mary Smith"
    private val question = "Did you mean Mary Smith?"

    private data class Case(val reply: String, val expected: Outcome)

    private val cases = listOf(
        Case("yes", Outcome.UseSuggested),
        Case("Yes.", Outcome.UseSuggested),
        Case("yep", Outcome.UseSuggested),
        Case("yes please", Outcome.UseSuggested),
        Case("yes, please", Outcome.UseSuggested),
        Case("yes, Mary", Outcome.UseSuggested),
        Case("yes mary smith", Outcome.UseSuggested),
        Case("yes, Mark", Outcome.NewName("Mark")),
        Case("no", Outcome.End),
        Case("nope", Outcome.End),
        Case("never mind", Outcome.End),
        Case("no, Tom Hale", Outcome.NewName("Tom Hale")),
        Case("ok", Outcome.AskAgain),
        Case("okay", Outcome.AskAgain),
        Case("sure", Outcome.AskAgain),
        Case("um", Outcome.AskAgain),
        Case("", Outcome.AskAgain),
        Case("Did you mean Mary Smith?", Outcome.AskAgain),
        Case("Mark Smith", Outcome.NewName("Mark Smith")),
        // Review r1 M1: whole-phrase yes and no forms, "I meant" and "call" stripped, a leading filler dropped.
        Case("yes that's right", Outcome.UseSuggested),
        Case("that's right", Outcome.UseSuggested),
        Case("correct", Outcome.UseSuggested),
        Case("yes call her", Outcome.UseSuggested),
        Case("yes that's her", Outcome.UseSuggested),
        Case("ok yes", Outcome.UseSuggested),
        Case("oh yes", Outcome.UseSuggested),
        Case("um yes", Outcome.UseSuggested),
        Case("nope, Tom Hale", Outcome.NewName("Tom Hale")),
        // Review r1 H4: a reply made only of the suggested name's words, with no yes, is not an answer.
        Case("Mary Smith", Outcome.AskAgain),
        Case("Mary", Outcome.AskAgain),
        Case("yes, Mary Smith", Outcome.UseSuggested),
        Case("nah", Outcome.End),
        Case("no thank you", Outcome.End),
        Case("not her", Outcome.End),
        Case("wrong", Outcome.End),
        Case("I meant Tom Hale", Outcome.NewName("Tom Hale")),
        Case("call Tom Hale", Outcome.NewName("Tom Hale")),
    )

    @TestFactory
    fun `reply table`(): List<DynamicTest> = cases.map { case ->
        DynamicTest.dynamicTest("\"${case.reply}\" -> ${case.expected}") {
            assertEquals(case.expected, ContactChoiceResolver.resolve(case.reply, suggested, question))
        }
    }
}
