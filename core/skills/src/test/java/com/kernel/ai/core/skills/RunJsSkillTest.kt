package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.js.JsSkillRunner
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunJsSkillTest {

    private val runner: JsSkillRunner = mockk()
    private val skill = RunJsSkill(runner)

    private fun call(skillName: String) = SkillCall(
        skillName = "run_js",
        arguments = mapOf("skill_name" to skillName),
    )

    @Test
    fun `a name outside the bundled list is refused and the runner is never called`() = runTest {
        val refused = listOf("../x", "..", "/", "query-wikipedia/", "unknown-skill", "QUERY-WIKIPEDIA", " query-wikipedia")
        for (name in refused) {
            val result = skill.execute(call(name))
            assertInstanceOf(SkillResult.Failure::class.java, result, name)
            assertTrue((result as SkillResult.Failure).textForModel.startsWith("Unknown JS skill"), name)
        }
        coVerify(exactly = 0) { runner.execute(any(), any()) }
    }

    @Test
    fun `a blank name is refused as missing and the runner is never called`() = runTest {
        val result = skill.execute(call(""))
        assertInstanceOf(SkillResult.Failure::class.java, result)
        coVerify(exactly = 0) { runner.execute(any(), any()) }
    }

    @Test
    fun `a bundled name runs through the runner`() = runTest {
        coEvery { runner.execute("query-wikipedia", emptyMap()) } returns "ok"
        val result = skill.execute(call("query-wikipedia"))
        assertEquals("ok", (result as SkillResult.Success).content)
        coVerify(exactly = 1) { runner.execute("query-wikipedia", emptyMap()) }
    }
}
