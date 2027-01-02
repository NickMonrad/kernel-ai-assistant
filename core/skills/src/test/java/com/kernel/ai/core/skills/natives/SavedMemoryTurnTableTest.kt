package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3422 — whether a memory that the model wrote is saved, by what the person said in this turn. The rows are in test/resources/memory. */
class SavedMemoryTurnTableTest {

    private class Row(val save: Boolean, val before: String, val reply: String, val turn: String, val memory: String)

    private fun rows(file: String) = checkNotNull(javaClass.getResource("/memory/$file")).readText().lines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { line -> line.split("|").map { it.trim() }.let { Row(it[0] == "save", it[1], it[2], it[3], it[4]) } }

    private val messages = mockk<MessageDao> { coEvery { modelFacingTextsWith(any(), any(), any()) } returns emptyList() }
    private val memory = mockk<MemoryRepository> {
        every { observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { getAllCoreMemories() } returns listOf("Nick is allergic to shellfish", "Nick's sister is called Corin", "Nick's favourite band is Six60", "Nick goes to the gym on Mondays")
            .mapIndexed { i, text -> CoreMemoryEntity(id = "m$i", content = text, createdAt = 1, lastAccessedAt = 1, source = "user") }
    }
    private val check = SavedMemoryCheck(messages, memory, mockk { coEvery { get() } returns "" })

    private suspend fun verdict(row: Row): SavedMemoryVerdict {
        val call = """{"skillName":"run_intent","requestJson":"{\"intent_name\":\"add_to_list\"}"}"""
        val earlier = if (row.before.isEmpty()) emptyList() else listOf(
            message(0, "user", row.before.removePrefix("!")),
            message(1, "assistant", row.reply).copy(toolCallJson = call.takeIf { row.before.startsWith("!") }),
        )
        coEvery { messages.getModelFacingByConversation("chat") } returns earlier + message(2, "user", row.turn)
        return check.verdict(row.memory, "chat", "Nick")
    }

    private fun message(at: Int, role: String, text: String) =
        MessageEntity(id = "$at", conversationId = "chat", role = role, content = text, thinkingText = null, timestamp = at.toLong())

    private suspend fun check(file: String, atLeast: Int) {
        val rows = rows(file)
        assertTrue(rows.size >= atLeast, "${rows.size} rows")
        val results = rows.map { it to verdict(it) }
        val wrong = results.filter { (row, verdict) -> (verdict == SavedMemoryVerdict.SUPPORTED) != row.save }
        assertEquals(emptyList<String>(), wrong.map { (row, v) -> "$v: ${row.before} / ${row.reply} / ${row.turn} -> ${row.memory}" }, "of ${rows.size}")
    }

    @Test
    fun `a follow-up to an action and a fact of an older memory are not saved as told`() = runTest { check("said_this_turn.txt", atLeast = 150) }

    /** What the person told is saved as it was before #3422, however they said it. */
    @Test
    fun `ordinary facts are saved as before`() = runTest { check("facts_as_before.txt", atLeast = 250) }
}
