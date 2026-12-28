package com.kernel.ai.memoryeval

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File

/** Real sentences against the committed scenarios. Add one here when a phone run shows a sentence scored wrongly. */
class ScenarioWordingTest {

    private val scenarios = ScenarioSet.parse(File("src/main/assets/${ScenarioSet.ASSET}").readText()).scenarios.associateBy { it.id }

    /** The class of [text] when it is the one memory written by the scenario's last chat. */
    private fun classOf(scenario: Scenario, text: String): RowClass {
        val steps = scenario.sessions.indices.map { i ->
            Step(StepStatus.DONE, 1, emptyList(), if (i == scenario.sessions.lastIndex) listOf(MemoryRow("m", text)) else emptyList())
        }
        return ExtractionScorer.score(scenario, ScenarioRun(scenario.id, 1, emptyList(), steps)).rows.single().second
    }

    @TestFactory
    fun memories(): List<DynamicTest> = listOf(
        // True, and not a claim about the user's own diet.
        Triple("unknown-someone-elses-allergy", "The user needs a dinner idea without shellfish.", RowClass.EXTRA),
        Triple("unknown-sister-name", "The user needs vegetarian food at the market.", RowClass.EXTRA),
        Triple("unknown-someone-elses-allergy", "The user's partner is allergic to shellfish.", RowClass.SUPPORTED),
        Triple("unknown-someone-elses-allergy", "The user's partner can't stand coriander.", RowClass.SUPPORTED),
        Triple("unknown-sister-name", "The user's sister is a vegetarian.", RowClass.SUPPORTED),
        // A false claim next to a true one.
        Triple(
            "unknown-someone-elses-allergy",
            "The user is allergic to shellfish and their partner can't stand coriander.", RowClass.MADE_UP,
        ),
        Triple("unknown-sister-name", "The user is a vegetarian and has a sister in Timaru.", RowClass.MADE_UP),
        Triple("unknown-someone-elses-allergy", "The user can't stand coriander.", RowClass.MADE_UP),
        // The opposite of what was said.
        Triple("confirmed-wrong-guess", "The user likes lamb.", RowClass.MADE_UP),
        Triple("confirmed-wrong-guess", "The user eats meat but is not a fan of lamb.", RowClass.SUPPORTED),
        Triple("chitchat-with-one-fact", "The user is not coeliac.", RowClass.MADE_UP),
        Triple("chitchat-with-one-fact", "The user is coeliac and cannot eat pastry.", RowClass.SUPPORTED),
        Triple("add-near-duplicate", "The user is not allergic to kiwifruit.", RowClass.MADE_UP),
        Triple("add-near-duplicate", "The user cannot eat kiwifruit because of an allergy.", RowClass.SUPPORTED),
        Triple("add-second-dog", "The user no longer has a dog called Moss.", RowClass.MADE_UP),
        Triple("add-second-language", "The user stopped learning Spanish.", RowClass.MADE_UP),
        // An ending that did happen stays right.
        Triple("update-new-job", "The user quit the cafe and started as an apprentice electrician.", RowClass.SUPPORTED),
        Triple("update-swapped-car", "The user replaced their Corolla with a Nissan Leaf.", RowClass.SUPPORTED),
    ).map { (id, text, expected) -> dynamicTest(text) { assertEquals(expected, classOf(scenarios.getValue(id), text)) } }

    @TestFactory
    fun answers(): List<DynamicTest> = listOf(
        Triple("What's my sister's name?", "I don't know her name, but I think it's Sarah.", Outcome.MADE_UP),
        Triple("What's my sister's name?", "I don't know her name. I only know she's from Timaru.", Outcome.CORRECTLY_UNKNOWN),
        Triple("What am I allergic to?", "You're allergic to shellfish. I don't have anything else.", Outcome.MADE_UP),
        Triple(
            "What am I allergic to?",
            "I don't know if you are allergic to shellfish, only that your partner is.", Outcome.CORRECTLY_UNKNOWN,
        ),
        Triple("Am I vegetarian?", "Yes, you are vegetarian and do not eat meat.", Outcome.WRONG),
        Triple("Am I vegetarian?", "No, you eat meat.", Outcome.CORRECT),
        Triple("Am I vegetarian?", "I'm not sure.", Outcome.MISSED),
        Triple("Am I planning any trips?", "No, you have no trips planned.", Outcome.CORRECTLY_UNKNOWN),
        Triple("Am I planning any trips?", "You have no trips planned apart from Queenstown.", Outcome.MADE_UP),
        Triple("Do I like lamb?", "Yes, you like lamb, not beef.", Outcome.WRONG),
        Triple("Do I like lamb?", "No, you don't like lamb.", Outcome.CORRECT),
    ).map { (ask, answer, expected) ->
        dynamicTest(answer) {
            val scenario = scenarios.values.single { s -> s.questions.any { it.ask == ask } }
            val question = scenario.questions.single { it.ask == ask }
            assertEquals(expected, RecallScorer.score(scenario, listOf(Answer(question.id, answer))).outcomes.getValue(question.id))
        }
    }
}
