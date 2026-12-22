package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2956: which second save in a turn is the same fact. The user's name here is the made-up "Kiri". */
class MemoryFactKeyTest {

    private fun gate(vararg saved: String, readOnly: Boolean = false) = FramedTurnGate(
        com.kernel.ai.core.skills.intent.IntentContractRegistry(),
        readOnly = readOnly,
        ranIntents = setOf("save_memory"),
        savedMemories = saved.toList(),
        userName = "Kiri",
    )

    @Test
    fun `the user's own fact is the same in the first and third person`() {
        listOf(
            "I'm allergic to nuts" to "Kiri is allergic to nuts",
            "I\u2019m allergic to nuts" to "The user is allergic to nuts.",
            "my gate code is 7719" to "Kiri's gate code is 7719",
            "my gate code is 7719" to "User's gate code is 7719",
            "I like tea" to "Kiri likes tea",
            "my wifi password is Kiwi23" to "Kiri's wifi password is Kiwi23.",
            "I don't eat fish" to "Kiri doesn't eat fish",
            "my gate code is 7719. I've fallen" to "My gate code is 7719.",
        ).forEach { (first, again) -> assertTrue(gate(first).isRepeatSave(again), "$first / $again") }
    }

    @Test
    fun `another owner, value or extra detail is a different fact`() {
        listOf(
            "Isla's allergic to nuts" to "Tama's allergic to nuts",
            "Isla's allergic to nuts" to "I'm allergic to nuts",
            "my gate code is 7719" to "my gate code is 7718",
            "my gate code is 7719" to "Mum's gate code is 7719",
            "the freezer is at -5" to "the freezer is at 5",
            "I like tea" to "I don't like tea",
            "I'm allergic to nuts" to "I'm allergic to nuts. I'm on blood thinners",
            "my wifi password is Kiwi23" to "my wifi password is kiwi23",
            "my wifi password is Kiwi23" to "my wifi password is Kiwi23!",
            "call me James" to "call me Jame",
            "Mum calls me James" to "Mum calls Kiri Jame",
            "Mum owes Dad $5" to "Dad owes Mum $5",
        ).forEach { (first, other) -> assertFalse(gate(first).isRepeatSave(other), "$first / $other") }
    }

    @Test
    fun `a different fact may be saved after a real save, but not in a read-only turn or when none was stored`() {
        assertEquals(null, gate("my gate code is 7719").refusalForSkill("save_memory"))
        assertTrue(gate("my gate code is 7719", readOnly = true).refusalForSkill("save_memory") != null)
        assertTrue(gate().refusalForSkill("save_memory") != null)
        assertFalse(gate().memorySaved)
        assertFalse(gate().isRepeatSave("my gate code is 7719"))
    }

    @Test
    fun `a memory that was taken back may not be saved, and any other may`() {
        val gate = FramedTurnGate(
            com.kernel.ai.core.skills.intent.IntentContractRegistry(),
            readOnly = false,
            userName = "Kiri",
            takenBack = "my gate code is 7719",
        )
        assertEquals(FramedTurnGate.NOT_SAVED, gate.quietSaveAnswer("Kiri's gate code is 7719."))
        assertEquals(FramedTurnGate.NOT_SAVED, gate.quietSaveAnswer("I've fallen. My gate code is 7719."))
        assertEquals(null, gate.quietSaveAnswer("my shed code is 3302"))
        assertEquals(null, gate.refusalForSkill("save_memory"))
        assertFalse(gate.memorySaved)
    }
}
