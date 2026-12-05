package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.NativeIntentHandler
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2374 — the model invents `toggle_do_not_disturb` / `set_do_not_disturb`. The run_intent dispatch maps those
 * exact names to the registered `toggle_dnd_on` / `toggle_dnd_off` by the on/off state passed.
 */
class RunIntentDndAliasTest {

    private lateinit var handler: NativeIntentHandler
    private lateinit var skill: RunIntentSkill

    @BeforeEach
    fun setUp() {
        handler = mockk(relaxed = true)
        skill = RunIntentSkill(handler)
    }

    @Test
    fun `toggle_do_not_disturb with state off dispatches toggle_dnd_off`() = runTest {
        skill.execute(SkillCall("run_intent", mapOf("intent_name" to "toggle_do_not_disturb", "state" to "off")))

        coVerify(exactly = 1) { handler.handle("toggle_dnd_off", emptyMap(), any()) }
    }

    @Test
    fun `set_do_not_disturb with enabled true dispatches toggle_dnd_on`() = runTest {
        skill.execute(SkillCall("run_intent", mapOf("intent_name" to "set_do_not_disturb", "enabled" to "true")))

        coVerify(exactly = 1) { handler.handle("toggle_dnd_on", emptyMap(), any()) }
    }

    @Test
    fun `set_do_not_disturb with value on dispatches toggle_dnd_on`() = runTest {
        skill.execute(SkillCall("run_intent", mapOf("intent_name" to "set_do_not_disturb", "value" to "on")))

        coVerify(exactly = 1) { handler.handle("toggle_dnd_on", emptyMap(), any()) }
    }

    @Test
    fun `near-miss name without a clear state keeps its name`() = runTest {
        skill.execute(SkillCall("run_intent", mapOf("intent_name" to "toggle_do_not_disturb")))

        coVerify(exactly = 1) { handler.handle("toggle_do_not_disturb", emptyMap(), any()) }
    }

    @Test
    fun `registered toggle passes through unchanged`() = runTest {
        skill.execute(SkillCall("run_intent", mapOf("intent_name" to "toggle_dnd_off")))

        coVerify(exactly = 1) { handler.handle("toggle_dnd_off", emptyMap(), any()) }
    }
}
