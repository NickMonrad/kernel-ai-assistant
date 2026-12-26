package com.kernel.ai.core.skills

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3187: one record of what was started, for the router and the model. */
class StartedContactsTest {

    @AfterEach
    fun tearDown() = StartedContacts.stored(StartedContacts.notStored())

    private fun skill(skillName: String, result: SkillResult) = object : Skill {
        override val name = skillName
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall) = result
    }

    private val done = SkillResult.Success("Done.")

    @Test
    fun `every route notes a call, a text or an email that ran`() = runTest {
        IntentRoute.entries.forEach { SkillOutcomeEvents.execute(skill("run_intent", done), mapOf("intent_name" to "send_sms", "contact" to "Sam"), it) }
        assertEquals(IntentRoute.entries.map { "send_sms" to "Sam" }, StartedContacts.notStored().map { it.intent to it.contact })
        tearDown()
        SkillOutcomeEvents.execute(skill("make_call", SkillResult.DirectReply("Press call to ring 111.")), mapOf("contact" to "111"), IntentRoute.QUICK_REGEX)
        assertTrue(StartedContacts.notStored().single().isEmergency)
    }

    @Test
    fun `nothing is noted for a failure, another action or an action outside the chat`() = runTest {
        val call = mapOf("intent_name" to "make_call", "contact" to "Sam")
        SkillOutcomeEvents.execute(skill("run_intent", SkillResult.Failure("run_intent", "No.")), call, IntentRoute.LLM_TOOL)
        SkillOutcomeEvents.execute(skill("run_intent", done), mapOf("intent_name" to "set_alarm"), IntentRoute.LLM_TOOL)
        SkillOutcomeEvents.execute(skill("run_intent", done), call, IntentRoute.ACTION_UI, outsideChat = true)
        assertEquals(emptyList<StartedContact>(), StartedContacts.notStored())
    }

    @Test
    fun `it is stored in the row of a reply and read back`() {
        val contacts = listOf(StartedContact("make_call", "the police", 5), StartedContact("send_email", "Sam \"Sammy\" Lee", 6))
        assertEquals(contacts, StartedContacts.of(StartedContacts.marked(null, contacts)))
        assertEquals(contacts, StartedContacts.of(StartedContacts.marked(OutsideContent.marked("""{"skillName":"x"}"""), contacts)))
        listOf(null, "", "no json", "{}").forEach { assertEquals(emptyList<StartedContact>(), StartedContacts.of(it)) }
        assertEquals(null, StartedContacts.marked(null, emptyList()))
    }

    @Test
    fun `only a call to an emergency number or service is one, and it is just now for 15 minutes`() {
        listOf("111", "the police", "an ambulance").forEach { assertTrue(StartedContact("make_call", it).isEmergency, it) }
        assertFalse(StartedContact("make_call", "Sam").isEmergency)
        assertFalse(StartedContact("send_sms", "the police").isEmergency)
        val call = StartedContact("make_call", "111", atMillis = 1_000)
        assertTrue(call.isJustNow(1_000 + 15 * 60_000))
        assertFalse(call.isJustNow(1_001 + 15 * 60_000))
        assertFalse(call.isJustNow(999))
    }
}
