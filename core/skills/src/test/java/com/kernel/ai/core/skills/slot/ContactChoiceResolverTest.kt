package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.slot.ContactChoiceResolver.Outcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * The reply table for "Did you mean Mary Smith?" (#2980, review r2). Every reply is run against an open call and an
 * open text. Made-up names only.
 */
class ContactChoiceResolverTest {

    private val suggested = "Mary Smith"
    private val accented = "Mārama Hill"
    private val question = "Did you mean Mary Smith?"

    private data class Case(val reply: String, val call: Outcome, val text: Outcome, val suggestedName: String = "Mary Smith")

    private val cases = listOf(
        // Rule 1: a clear yes.
        Case("yes", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("Yes.", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yep", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yes please", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yes, Mary Smith", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yes call her", Outcome.UseSuggested, Outcome.NewCommand),
        Case("yes text her", Outcome.NewCommand, Outcome.UseSuggested),
        Case("that's right", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("correct", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("ok yes", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("oh yes", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yes Tom Hale", Outcome.NewName("Tom Hale"), Outcome.NewName("Tom Hale")),
        // Rule 2: a clear no ends it, also with the suggested name's words.
        Case("no", Outcome.End, Outcome.End),
        Case("no thanks", Outcome.End, Outcome.End),
        Case("nah", Outcome.End, Outcome.End),
        Case("not her", Outcome.End, Outcome.End),
        Case("wrong", Outcome.End, Outcome.End),
        Case("no Mary Smith", Outcome.End, Outcome.End),
        Case("no, Mary", Outcome.End, Outcome.End),
        // Rule 4: a different name is asked for, never acted on.
        Case("Tom Hale", Outcome.NewName("Tom Hale"), Outcome.NewName("Tom Hale")),
        Case("no, Tom Hale", Outcome.NewName("Tom Hale"), Outcome.NewName("Tom Hale")),
        Case("nope, Tom Hale", Outcome.NewName("Tom Hale"), Outcome.NewName("Tom Hale")),
        Case("I meant Tom Hale", Outcome.NewName("Tom Hale"), Outcome.NewName("Tom Hale")),
        Case("call Tom Hale", Outcome.NewName("Tom Hale"), Outcome.NewCommand),
        Case("text Tom Hale", Outcome.NewCommand, Outcome.NewName("Tom Hale")),
        Case("message Tom Hale", Outcome.NewCommand, Outcome.NewName("Tom Hale")),
        Case("no, text her instead", Outcome.NewCommand, Outcome.NewName("her instead")),
        Case("no 5", Outcome.NewName("5"), Outcome.NewName("5")),
        // Rule 5: only the suggested name's words, with no yes, ask again.
        Case("Mary Smith", Outcome.AskAgain, Outcome.AskAgain),
        Case("Mary", Outcome.AskAgain, Outcome.AskAgain),
        // Rule 6: filler, blanks and everyday replies ask again.
        Case("", Outcome.AskAgain, Outcome.AskAgain),
        Case("ok", Outcome.AskAgain, Outcome.AskAgain),
        Case("um", Outcome.AskAgain, Outcome.AskAgain),
        Case("not now", Outcome.AskAgain, Outcome.AskAgain),
        Case("wait", Outcome.AskAgain, Outcome.AskAgain),
        Case("go back", Outcome.AskAgain, Outcome.AskAgain),
        Case("no worries", Outcome.AskAgain, Outcome.AskAgain),
        Case("don't call her", Outcome.End, Outcome.End),
        Case("don't", Outcome.End, Outcome.End),
        Case("don't call Mary", Outcome.End, Outcome.End),
        // Review r3 item 6: more plain yeses, and "yeah right" is not one.
        Case("go ahead", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("do it", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yes yes", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yes thanks", Outcome.UseSuggested, Outcome.UseSuggested),
        Case("yeah right", Outcome.AskAgain, Outcome.AskAgain),
        // Review r3 item 7: a pronoun is not a name; "call" is another action for a text.
        Case("call her", Outcome.AskAgain, Outcome.NewCommand),
        Case("her", Outcome.AskAgain, Outcome.AskAgain),
        // Review r2 H2: accents folded on both sides before the name-words check.
        Case("Marama Hill", Outcome.AskAgain, Outcome.AskAgain, suggestedName = accented),
        Case("Mārama Hill", Outcome.AskAgain, Outcome.AskAgain, suggestedName = accented),
        Case("yes Marama Hill", Outcome.UseSuggested, Outcome.UseSuggested, suggestedName = accented),
        Case("Jose Ruiz", Outcome.AskAgain, Outcome.AskAgain, suggestedName = "José Ruiz"),
        Case("no Jose Ruiz", Outcome.End, Outcome.End, suggestedName = "José Ruiz"),
    )

    @TestFactory
    fun `reply table against an open call and an open text`(): List<DynamicTest> = cases.flatMap { case ->
        listOf(
            DynamicTest.dynamicTest("call: \"${case.reply}\" -> ${case.call}") {
                assertEquals(case.call, ContactChoiceResolver.resolve(case.reply, case.suggestedName, question, "make_call"))
            },
            DynamicTest.dynamicTest("text: \"${case.reply}\" -> ${case.text}") {
                assertEquals(case.text, ContactChoiceResolver.resolve(case.reply, case.suggestedName, question, "send_sms"))
            },
        )
    }

    /** Review r2 general rule: for any reply outside the yes list, nothing is confirmed, whatever the action. */
    @Test
    fun `no reply outside the yes list is a yes for a call or a text`() {
        val notYes = listOf(
            "Tom Hale", "no", "not now", "Mary", "Marama Hill", "text Tom Hale", "call Tom Hale", "turn on the torch",
            "hello", "no, Tom Hale", "I meant Tom Hale", "wait", "ok", "",
        )
        for (intent in listOf("make_call", "send_sms")) {
            for (reply in notYes) {
                assertNotEquals(
                    Outcome.UseSuggested,
                    ContactChoiceResolver.resolve(reply, suggested, question, intent),
                    "\"$reply\" for $intent must not be a yes",
                )
            }
        }
    }
}
