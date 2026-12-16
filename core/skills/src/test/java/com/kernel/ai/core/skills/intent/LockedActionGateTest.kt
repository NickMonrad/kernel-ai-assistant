package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2673: the gate at the choke point, for router calls, confirmations and model tool calls, and the yes/no/silence paths. */
class LockedActionGateTest {

    /** Records every run. The gate must stop calls before they reach here. */
    private class FakeSkill(override val name: String) : Skill {
        override val description = "fake"
        override val schema = SkillSchema()
        var runs = 0
        override suspend fun execute(call: SkillCall): SkillResult {
            runs++
            return SkillResult.Success("ran $name")
        }
    }

    private var locked = false
    private var optIn = false
    private var blocked = 0

    @BeforeEach
    fun setUp() {
        locked = false
        optIn = false
        blocked = 0
        LockedActionGate.install(locked = { locked }, optIn = { optIn }, blockedWhileLocked = { blocked++ })
        LockedActionGate.cancelPending()
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.cancelPending()
    }

    private fun run(skill: Skill, args: Map<String, String> = emptyMap(), route: IntentRoute = IntentRoute.QUICK_REGEX) =
        runBlocking { SkillOutcomeEvents.execute(skill, SkillCall(skill.name, args, route = route)) }

    @Test
    fun `unlocked, every risk level runs`() {
        assertInstanceOf(SkillResult.Success::class.java, run(FakeSkill("make_call"), mapOf("contact" to "Mum")))
        assertInstanceOf(SkillResult.Success::class.java, run(FakeSkill("set_timer")))
        assertNull(LockedActionGate.pendingCall())
    }

    @Test
    fun `locked with the setting on, LOW and MEDIUM run`() {
        locked = true; optIn = true
        assertInstanceOf(SkillResult.Success::class.java, run(FakeSkill("set_timer")))
        assertInstanceOf(SkillResult.Success::class.java, run(FakeSkill("add_reminder")))
    }

    @Test
    fun `locked with the setting on, a HIGH action is held for a yes and does not run`() {
        locked = true; optIn = true
        val skill = FakeSkill("make_call")
        val held = run(skill, mapOf("contact" to "Mum"))
        assertInstanceOf(SkillResult.Failure::class.java, held)
        assertEquals("Call Mum? Say yes to call.", (held as SkillResult.Failure).error)
        assertEquals(0, skill.runs)
        assertEquals("make_call", LockedActionGate.pendingCall()?.skillName)
    }

    @Test
    fun `a yes runs the held call once with the confirmed route`() {
        locked = true; optIn = true
        val skill = FakeSkill("make_call")
        run(skill, mapOf("contact" to "Mum"))
        val confirmed = LockedActionGate.takeConfirmed("yes")
        assertEquals(IntentRoute.CONFIRMATION, confirmed?.route)
        assertInstanceOf(SkillResult.Success::class.java, run(skill, confirmed!!.arguments, route = confirmed.route))
        assertEquals(1, skill.runs)
        assertNull(LockedActionGate.pendingCall())
    }

    @Test
    fun `a no or silence or anything else cancels the held call and it never runs`() {
        for (answer in listOf("no", "", "maybe later", "yes but not Mum")) {
            locked = true; optIn = true
            val skill = FakeSkill("send_sms")
            run(skill, mapOf("contact" to "Sam", "message" to "hi"))
            assertNull(LockedActionGate.takeConfirmed(answer), answer)
            assertNull(LockedActionGate.pendingCall(), answer)
            assertEquals(0, skill.runs, answer)
        }
    }

    @Test
    fun `a yes with nothing held does nothing`() {
        assertNull(LockedActionGate.takeConfirmed("yes"))
    }

    @Test
    fun `locked with the setting off, HIGH is refused and notes the blocked turn`() {
        locked = true
        val skill = FakeSkill("make_call")
        val refused = run(skill, mapOf("contact" to "Mum"))
        assertEquals("Unlock your phone to do that.", (refused as SkillResult.Failure).error)
        assertEquals(0, skill.runs)
        assertEquals(1, blocked)
        assertNull(LockedActionGate.pendingCall())
    }

    @Test
    fun `locked with the setting off, a confirmed HIGH is still refused`() {
        locked = true
        val skill = FakeSkill("remove_important_date")
        val refused = run(skill, mapOf("label" to "Test"), route = IntentRoute.CONFIRMATION)
        assertInstanceOf(SkillResult.Failure::class.java, refused)
        assertEquals(0, skill.runs)
    }

    @Test
    fun `locked with the setting off, MEDIUM saves still run`() {
        locked = true
        val skill = FakeSkill("save_important_date")
        assertInstanceOf(SkillResult.Success::class.java, run(skill, mapOf("label" to "x", "date" to "2027-01-01")))
        assertEquals(1, skill.runs)
        assertEquals(0, blocked)
    }

    @Test
    fun `locked with the setting off, a personal read is refused and the reply says unlock to hear`() {
        locked = true
        val skill = FakeSkill("read_calendar_events")
        val refused = run(skill)
        assertEquals("Unlock your phone to hear that.", (refused as SkillResult.Failure).error)
        assertEquals(0, skill.runs)
    }

    @Test
    fun `locked with the setting on, a personal read runs`() {
        locked = true; optIn = true
        assertInstanceOf(SkillResult.Success::class.java, run(FakeSkill("search_memory")))
    }

    @Test
    fun `a model tool call to a HIGH skill is gated the same way`() {
        locked = true
        val skill = FakeSkill("send_email")
        val registry = SkillRegistry(setOf(skill))
        val result = runBlocking { SkillExecutor(registry).execute("""{"name":"send_email","arguments":{"contact":"Sam"}}""") }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(0, skill.runs)
    }

    @Test
    fun `a model run_intent call is gated on the intent it names, not on run_intent`() {
        locked = true; optIn = true
        val runIntent = FakeSkill("run_intent")
        val registry = SkillRegistry(setOf(runIntent))
        val result = runBlocking {
            SkillExecutor(registry).execute("""{"name":"run_intent","arguments":{"intent_name":"remove_important_date","label":"x"}}""")
        }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(0, runIntent.runs)
        assertEquals("remove_important_date", LockedActionGate.pendingCall()?.arguments?.get("intent_name"))
    }

    @Test
    fun `a model LOW tool call still runs while locked with the setting off`() {
        locked = true
        val skill = FakeSkill("set_timer")
        val registry = SkillRegistry(setOf(skill))
        val result = runBlocking { SkillExecutor(registry).execute("""{"name":"set_timer","arguments":{}}""") }
        assertFalse(result is SkillResult.Failure)
        assertEquals(1, skill.runs)
        assertTrue(blocked == 0)
    }
}
