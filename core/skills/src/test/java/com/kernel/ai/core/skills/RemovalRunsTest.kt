package com.kernel.ai.core.skills

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2920: only a run that really removed something counts. */
class RemovalRunsTest {

    private suspend fun countedBy(name: String, arguments: Map<String, String>, result: SkillResult): Long {
        val skill = mockk<Skill>(relaxed = true) {
            every { this@mockk.name } returns name
            coEvery { execute(any()) } returns result
        }
        val before = RemovalRuns.count()
        SkillOutcomeEvents.execute(skill, arguments, IntentRoute.OTHER)
        return RemovalRuns.count() - before
    }

    @Test
    fun `a removal that worked counts, by the router or the model`() = runTest {
        assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "cancel_alarm"), SkillResult.Success("Cancelled your 7:00 AM alarm.")))
        assertEquals(1, countedBy("run_intent", mapOf("intent_name" to "remove_from_list", "item" to "milk"), SkillResult.DirectReply("Removed milk.")))
    }

    @Test
    fun `a failed removal and every other tool do not count`() = runTest {
        assertEquals(0, countedBy("run_intent", mapOf("intent_name" to "cancel_alarm"), SkillResult.Failure("run_intent", "No alarm set.")))
        assertEquals(0, countedBy("run_intent", mapOf("intent_name" to "set_alarm"), SkillResult.Success("Alarm set.")))
        assertEquals(0, countedBy("search_memory", emptyMap(), SkillResult.Success("Found: a note")))
    }
}
