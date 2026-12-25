package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2673: the gate at the choke point, with conversation scope, lapse, unlock, one HIGH per turn, and the replies. */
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
    private var nowMs = 0L

    @BeforeEach
    fun setUp() {
        locked = false
        optIn = false
        blocked = 0
        nowMs = 1_000_000L
        LockedActionGate.install(locked = { locked }, optIn = { optIn }, blockedWhileLocked = { blocked++ })
        LockedActionGate.clock = { nowMs }
        LockedActionGate.beginTurn(null)
        LockedActionGate.cancelPending()
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.clock = { System.currentTimeMillis() }
        LockedActionGate.beginTurn(null)
        LockedActionGate.cancelPending()
    }

    private fun run(skill: Skill, args: Map<String, String> = emptyMap(), route: IntentRoute = IntentRoute.QUICK_REGEX) =
        runBlocking { SkillOutcomeEvents.execute(skill, SkillCall(skill.name, args, route = route)) }

    /** Holds a HIGH send_email in [conversation] on a locked phone with the setting on. */
    private fun holdEmailIn(conversation: String): FakeSkill {
        locked = true; optIn = true
        LockedActionGate.beginTurn(conversation)
        val skill = FakeSkill("send_email")
        val result = run(skill, mapOf("contact" to "Sam"))
        assertEquals("locked_voice_yes", (result as SkillResult.Failure).technicalDetail)
        assertEquals(0, skill.runs)
        return skill
    }

    private fun confirmedRunOf(conversation: String, text: String): SkillCall? =
        LockedActionGate.takeConfirmed(text, conversation, LockedActionGate.askedHoldId())

    @Test
    fun `unlocked, every risk level runs and nothing is held`() {
        for (name in listOf("set_timer", "save_important_date", "send_email", "remove_important_date")) {
            val skill = FakeSkill(name)
            assertFalse(run(skill) is SkillResult.Failure, name)
            assertEquals(1, skill.runs, name)
        }
        assertNull(LockedActionGate.pendingCall("c1"))
    }

    @Test
    fun `locked with the setting on, LOW and MEDIUM run and HIGH is held for a yes`() {
        locked = true; optIn = true
        LockedActionGate.beginTurn("c1")
        val low = FakeSkill("set_timer")
        val medium = FakeSkill("save_important_date")
        assertFalse(run(low) is SkillResult.Failure)
        assertFalse(run(medium) is SkillResult.Failure)
        assertEquals(1, low.runs)
        assertEquals(1, medium.runs)
        holdEmailIn("c1")
        assertEquals("send_email", LockedActionGate.pendingCall("c1")?.skillName)
    }

    @Test
    fun `a yes in the same conversation runs the held call once with the confirmed route`() {
        val skill = holdEmailIn("c1")
        LockedActionGate.beginTurn("c1")
        val confirmed = confirmedRunOf("c1", "yes")
        assertNotNull(confirmed)
        assertEquals(IntentRoute.CONFIRMATION, confirmed!!.route)
        runBlocking { SkillOutcomeEvents.execute(skill, confirmed) }
        assertEquals(1, skill.runs)
        assertNull(LockedActionGate.pendingCall("c1"))
        assertNull(confirmedRunOf("c1", "yes"))
    }

    @Test
    fun `a no, silence or anything else cancels the held call and it never runs`() {
        for (answer in listOf("no", "", "sure", "maybe later")) {
            val skill = holdEmailIn("c1")
            LockedActionGate.beginTurn("c1")
            assertNull(confirmedRunOf("c1", answer), answer)
            assertNull(LockedActionGate.pendingCall("c1"), answer)
            assertEquals(0, skill.runs, answer)
        }
    }

    @Test
    fun `a yes in another conversation does not run it, and clears it`() {
        val skill = holdEmailIn("c1")
        LockedActionGate.beginTurn("c2")
        assertNull(confirmedRunOf("c2", "yes"))
        LockedActionGate.beginTurn("c1")
        assertNull(LockedActionGate.pendingCall("c1"))
        assertEquals(0, skill.runs)
    }

    @Test
    fun `after unlock, a yes in the same conversation runs the held call once`() {
        val skill = holdEmailIn("c1")
        locked = false
        LockedActionGate.beginTurn("c1")
        val confirmed = confirmedRunOf("c1", "yes")
        assertNotNull(confirmed)
        runBlocking { SkillOutcomeEvents.execute(skill, confirmed!!) }
        assertEquals(1, skill.runs)
        assertNull(confirmedRunOf("c1", "yes"))
    }

    @Test
    fun `after unlock, a no in the same conversation cancels the held call`() {
        val skill = holdEmailIn("c1")
        locked = false
        LockedActionGate.beginTurn("c1")
        assertNull(confirmedRunOf("c1", "no"))
        assertNull(LockedActionGate.pendingCall("c1"))
        assertEquals(0, skill.runs)
    }

    @Test
    fun `after unlock, a yes in another conversation does not run it`() {
        val skill = holdEmailIn("c1")
        locked = false
        LockedActionGate.beginTurn("c2")
        assertNull(confirmedRunOf("c2", "yes"))
        assertEquals(0, skill.runs)
    }

    @Test
    fun `after unlock, the hold still lapses after the window`() {
        holdEmailIn("c1")
        locked = false
        nowMs += LockedActionGate.PENDING_MS + 1
        LockedActionGate.beginTurn("c1")
        assertNull(confirmedRunOf("c1", "yes"))
    }

    @Test
    fun `a yes after the window lapses does not run it, and a lapsed hold is not a cancel`() {
        holdEmailIn("c1")
        nowMs += LockedActionGate.PENDING_MS + 1
        LockedActionGate.beginTurn("c1")
        assertNull(LockedActionGate.pendingCall("c1"))
        assertNull(confirmedRunOf("c1", "yes"))
        assertFalse(LockedActionGate.cancelPending())
    }

    @Test
    fun `cancelPending reports a live hold as cancelled and nothing else`() {
        assertFalse(LockedActionGate.cancelPending())
        holdEmailIn("c1")
        assertTrue(LockedActionGate.cancelPending())
        assertFalse(LockedActionGate.cancelPending())
    }

    @Test
    fun `a model follow-up turn clears the hold, so a later yes does not run it`() {
        val skill = holdEmailIn("c1")
        LockedActionGate.beginTurn("c1")
        assertNull(confirmedRunOf("c1", "what is the weather like"))
        LockedActionGate.beginTurn("c1")
        assertNull(confirmedRunOf("c1", "yes"))
        assertEquals(0, skill.runs)
    }

    @Test
    fun `a second HIGH action in one turn is refused, and the first stays held`() {
        locked = true; optIn = true
        LockedActionGate.beginTurn("c1")
        val first = FakeSkill("send_email")
        val second = FakeSkill("make_call")
        assertEquals("locked_voice_yes", (run(first, mapOf("contact" to "Sam")) as SkillResult.Failure).technicalDetail)
        val refused = run(second, mapOf("contact" to "Mum")) as SkillResult.Failure
        assertEquals("locked_refused", refused.technicalDetail)
        assertEquals(LockedActionPolicy.ONE_AT_A_TIME, refused.error)
        assertEquals(0, second.runs)
        assertEquals("send_email", LockedActionGate.pendingCall("c1")?.skillName)
        LockedActionGate.beginTurn("c1")
        assertNull(LockedActionGate.turnHoldText())
    }

    @Test
    fun `the turn hold text is the question, or the refusal, and clears with the next turn`() {
        locked = true; optIn = true
        LockedActionGate.beginTurn("c1")
        run(FakeSkill("make_call"), mapOf("contact" to "Mum"))
        assertEquals("Call Mum? Say yes to call.", LockedActionGate.turnHoldText())
        LockedActionGate.beginTurn("c1")
        optIn = false
        run(FakeSkill("send_sms"), mapOf("contact" to "Sam"))
        assertEquals(LockedActionPolicy.UNLOCK_TO_DO, LockedActionGate.turnHoldText())
        LockedActionGate.beginTurn("c1")
        assertNull(LockedActionGate.turnHoldText())
    }

    @Test
    fun `locked with the setting off, HIGH is refused and notes the blocked turn`() {
        locked = true
        val skill = FakeSkill("send_email")
        val refused = run(skill, mapOf("contact" to "Sam")) as SkillResult.Failure
        assertEquals(LockedActionPolicy.UNLOCK_TO_DO, refused.error)
        assertEquals("locked_refused", refused.technicalDetail)
        assertEquals(0, skill.runs)
        assertEquals(1, blocked)
        assertNull(LockedActionGate.pendingCall("c1"))
    }

    @Test
    fun `locked with the setting off, a personal read is refused with unlock to hear`() {
        locked = true
        val skill = FakeSkill("list_important_dates")
        val refused = run(skill) as SkillResult.Failure
        assertEquals(LockedActionPolicy.UNLOCK_TO_HEAR, refused.error)
        assertEquals(0, skill.runs)
    }

    @Test
    fun `locked with the setting off, a list read is refused and a MEDIUM save still runs`() {
        locked = true
        val list = FakeSkill("get_list_items")
        val save = FakeSkill("save_important_date")
        assertTrue(run(list) is SkillResult.Failure)
        assertFalse(run(save) is SkillResult.Failure)
        assertEquals(0, list.runs)
        assertEquals(1, save.runs)
    }

    @Test
    fun `forget is a personal read with the setting on, and its confirmation is HIGH`() {
        locked = true; optIn = true
        LockedActionGate.beginTurn("c1")
        val forget = FakeSkill("forget_memory")
        assertFalse(run(forget, mapOf("query" to "dog")) is SkillResult.Failure)
        assertEquals(1, forget.runs)
        val confirm = FakeSkill("confirm_forget_memory")
        assertEquals("locked_voice_yes", (run(confirm) as SkillResult.Failure).technicalDetail)
        assertEquals(0, confirm.runs)
        assertEquals("Forget that? Say yes to forget it.", LockedActionGate.turnHoldText())
        assertNotNull(confirmedRunOf("c1", "yes"))
    }

    @Test
    fun `the undo of a forget waits for a yes like the forget, and is refused with the setting off (#2960)`() {
        locked = true
        val undo = FakeSkill("undo_forget")
        assertEquals(LockedActionPolicy.UNLOCK_TO_DO, (run(undo) as SkillResult.Failure).error)
        optIn = true
        LockedActionGate.beginTurn("c1")
        assertEquals("locked_voice_yes", (run(undo) as SkillResult.Failure).technicalDetail)
        assertEquals(0, undo.runs)
        assertEquals("Bring back what I just forgot? Say yes to bring it back.", LockedActionGate.turnHoldText())
        assertNotNull(confirmedRunOf("c1", "yes"))
    }

    @Test
    fun `forget with the setting off is refused as a personal read`() {
        locked = true
        val forget = FakeSkill("forget_memory")
        assertEquals(LockedActionPolicy.UNLOCK_TO_HEAR, (run(forget) as SkillResult.Failure).error)
        assertEquals(0, forget.runs)
    }

    @Test
    fun `run_js runs for the bundled read-only skills and is HIGH for any other`() {
        locked = true
        val bundled = FakeSkill("run_js")
        assertFalse(run(bundled, mapOf("skill_name" to "query-wikipedia")) is SkillResult.Failure)
        assertEquals(1, bundled.runs)
        val other = FakeSkill("run_js")
        assertEquals(LockedActionPolicy.UNLOCK_TO_DO, (run(other, mapOf("skill_name" to "send-sms-js")) as SkillResult.Failure).error)
        assertEquals(0, other.runs)
        optIn = true
        LockedActionGate.beginTurn("c1")
        val held = FakeSkill("run_js")
        assertEquals("locked_voice_yes", (run(held, mapOf("skill_name" to "send-sms-js")) as SkillResult.Failure).technicalDetail)
        assertEquals(0, held.runs)
    }

    @Test
    fun `connectivity toggles only open Settings, so they run while locked with the setting off`() {
        locked = true
        val airplane = FakeSkill("toggle_airplane_mode")
        assertFalse(run(airplane) is SkillResult.Failure)
        assertEquals(1, airplane.runs)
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
        LockedActionGate.beginTurn("c1")
        val runIntent = FakeSkill("run_intent")
        val registry = SkillRegistry(setOf(runIntent))
        val result = runBlocking {
            SkillExecutor(registry).execute("""{"name":"run_intent","arguments":{"intent_name":"remove_important_date","label":"x"}}""")
        }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(0, runIntent.runs)
        assertEquals("remove_important_date", LockedActionGate.pendingCall("c1")?.arguments?.get("intent_name"))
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

    private fun runOutside(skill: Skill, args: Map<String, String> = emptyMap()) =
        runBlocking { SkillOutcomeEvents.execute(skill, SkillCall(skill.name, args, route = IntentRoute.QUICK_REGEX), outsideChat = true) }

    @Test
    fun `a second HIGH keeps the first question on screen and adds the one-at-a-time note (N4)`() {
        locked = true; optIn = true
        LockedActionGate.beginTurn("c1")
        run(FakeSkill("send_email"), mapOf("contact" to "Sam"))
        val firstQuestion = LockedActionGate.turnHoldText()
        assertNotNull(firstQuestion)

        run(FakeSkill("make_call"), mapOf("contact" to "Sam"))

        assertEquals("$firstQuestion ${LockedActionPolicy.ONE_AT_A_TIME}", LockedActionGate.turnHoldText())
    }

    @Test
    fun `only a clear no is a no, and stop is not (N5)`() {
        assertTrue(LockedActionPolicy.isNo("no"))
        assertTrue(LockedActionPolicy.isNo("Nope."))
        assertTrue(LockedActionPolicy.isNo("no thanks"))
        assertFalse(LockedActionPolicy.isNo("stop"))
        assertFalse(LockedActionPolicy.isNo("yes"))
    }

    @Test
    fun `an outside-chat HIGH call holds nothing and cancels an earlier chat hold (N7, M1)`() {
        locked = true; optIn = true
        LockedActionGate.beginTurn("c1")
        holdEmailIn("c1")

        val outside = runOutside(FakeSkill("make_call"), mapOf("contact" to "Sam"))

        assertEquals(LockedActionReplies.OPEN_CHAT, (outside as SkillResult.Failure).error)
        assertNull(LockedActionGate.takeConfirmed("yes", "c1", LockedActionGate.askedHoldId()), "an outside HIGH request cancels the earlier chat hold (M1)")
    }

    @Test
    fun `M-b, a second HIGH call while a hold is live is refused, the held call is unchanged and the yes runs it (round 7)`() {
        holdEmailIn("c1")
        // The next message in the same chat starts a new turn while the question still waits.
        LockedActionGate.beginTurn("c1")

        val second = FakeSkill("make_call")
        val refused = run(second, mapOf("contact" to "Ann"))

        val failure = refused as SkillResult.Failure
        assertEquals("locked_refused", failure.technicalDetail)
        assertEquals(LockedActionPolicy.ONE_AT_A_TIME, failure.error)
        assertEquals(0, second.runs)
        assertEquals("send_email", LockedActionGate.pendingCall("c1")?.skillName, "the held call must not be overwritten")
        assertEquals("send_email", LockedActionGate.takeConfirmed("yes", "c1", LockedActionGate.askedHoldId())?.skillName)
    }

    // ── PR #2682 round 5: a voice quick action hands its hold to chat ───────────────────────────────────────────────

    private fun handOff(query: String = "delete gate test day"): SkillResult? {
        locked = true; optIn = true
        return LockedActionGate.check(
            SkillCall("run_intent", mapOf("intent_name" to "remove_important_date", "label" to "gate test day"), route = IntentRoute.QUICK_REGEX),
            outsideChat = true,
            voiceHandoffQuery = query,
        )
    }

    @Test
    fun `a voice quick action holds a HIGH call for chat, and only the turn with its own text adopts it`() {
        val result = handOff()
        assertEquals(LockedActionGate.HANDOFF_DETAIL, (result as SkillResult.Failure).technicalDetail)
        assertEquals("Remove the important date gate test day? Say yes to remove it.", result.error)
        // Waiting for adoption it is in no conversation, and a check from another chat does not clear it.
        assertNull(LockedActionGate.pendingCall("conv-a"))
        assertNull(LockedActionGate.liveHoldConversation())
        assertNull(LockedActionGate.adoptHandoff("conv-a", "something else"))
        assertTrue(LockedActionGate.handoffWaitingFor("Delete gate test day "))

        assertEquals("Remove the important date gate test day? Say yes to remove it.", LockedActionGate.adoptHandoff("conv-a", "delete gate test day"))
        assertEquals("conv-a", LockedActionGate.liveHoldConversation())
        assertTrue(LockedActionGate.isHeldIn("conv-a"))
        assertFalse(LockedActionGate.isHeldIn("conv-b"))
        assertNotNull(confirmedRunOf("conv-a", "yes"))
    }

    @Test
    fun `a handed-over hold lapses after 45 s and is never adopted late`() {
        handOff()
        nowMs += LockedActionGate.PENDING_MS + 1
        assertFalse(LockedActionGate.handoffWaitingFor("delete gate test day"))
        assertNull(LockedActionGate.adoptHandoff("conv-a", "delete gate test day"))
    }

    @Test
    fun `adoption restarts the 45 s from the question`() {
        handOff()
        nowMs += 30_000
        LockedActionGate.adoptHandoff("conv-a", "delete gate test day")
        nowMs += 30_000
        assertTrue(LockedActionGate.isHeldIn("conv-a"))
    }

    @Test
    fun `isHeldIn never clears a hold in another conversation`() {
        holdEmailIn("conv-a")
        assertFalse(LockedActionGate.isHeldIn("conv-b"))
        assertTrue(LockedActionGate.isHeldIn("conv-a"))
    }

    @Test
    fun `an answer mic that hears nothing cancels the live hold and names its conversation`() {
        holdEmailIn("conv-a")
        val heard = mutableListOf<LockedActionGate.UnheardAnswer>()
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            LockedActionGate.unheardAnswers.collect { heard += it }
        }
        try {
            assertTrue(LockedActionGate.answerNotHeard())
            assertEquals(listOf(LockedActionGate.UnheardAnswer("conv-a", overlaySpeaksCancel = false)), heard)
            assertNull(LockedActionGate.liveHoldConversation())
            assertFalse(LockedActionGate.answerNotHeard(), "nothing left to cancel")
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `requestAnswerMic reports whether the overlay opened`() {
        LockedActionGate.install(locked = { locked }, optIn = { optIn }, openAnswerMic = { true })
        assertTrue(LockedActionGate.requestAnswerMic())
        LockedActionGate.install(locked = { locked }, optIn = { optIn }, openAnswerMic = { error("no assistant") })
        assertFalse(LockedActionGate.requestAnswerMic())
    }

    @Test
    fun `the question reads back the whole action`() {
        assertEquals("Text Mum \u201Crunning late\u201D? Say yes to send it.",
            LockedActionPolicy.questionFor("send_sms", mapOf("contact" to "Mum", "message" to "running late")))
        assertEquals("Remove milk from shopping list? Say yes to remove it.",
            LockedActionPolicy.questionFor("remove_from_list", mapOf("item" to "milk", "list_name" to "shopping list")))
        assertEquals("Call Mum? Say yes to call.", LockedActionPolicy.questionFor("make_call", mapOf("contact" to "Mum")))
        assertEquals("Remove that important date? Say yes to remove it.", LockedActionPolicy.questionFor("remove_important_date", emptyMap()))
    }
}
