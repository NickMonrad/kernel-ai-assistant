package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Replay costing from native token growth (#2880). [GemmaLikeTokenizer] stands in for the native count. */
class ReplayTokenCostTest {

    private val manager = ContextWindowManager()
    private val text = ReplayTestText(Random(2880))
    private val instructions = "[System: Do not greet the user again.]\n\n[System: Answer directly without calling a tool.]\n\n"

    private fun native(text: String) = GemmaLikeTokenizer.count(text)

    private fun stored(user: String, reply: String, notReplayed: String = instructions, extraNative: Int = 0) =
        exchangeReplayTokens(native(user) + native(reply) + native(notReplayed) + TURN_MARKER_TOKENS + extraNative, user, reply, notReplayed)

    private fun turn(user: String, reply: String) = ReplayTurn(user, reply, stored(user, reply))

    private fun nativeOf(turns: List<ReplayTurn>) = turns.sumOf { native(it.user) + native(it.assistant) + TURN_MARKER_TOKENS }

    @Test
    fun `prose and digit-heavy turns are charged within 10 percent of the native count and never below it`() {
        val prose = List(20) { turn(text.prose(120), text.prose(900)) }
        val digits = List(20) { turn(text.digits(150), text.digits(500)) }
        for (turns in listOf(prose, digits)) {
            val charged = turns.sumOf { it.cost }
            val actual = nativeOf(turns)
            assertTrue(charged >= actual, "charged $charged under-counts native $actual")
            assertTrue(charged <= actual * 1.1, "charged $charged is over 10% above native $actual")
        }
    }

    @Test
    fun `prose and digit-heavy histories fill the budget to within 10 percent of the native count`() {
        val prose = List(60) { turn(text.prose(100), text.prose(500)) }
        val digits = List(60) { turn(text.digits(50), text.digits(100)) }
        for (turns in listOf(prose, digits)) {
            // The cap is lifted: this checks the counting, and ReplayCadenceSimulationTest checks the cap.
            val filled = nativeOf(manager.selectHistory(turns, budget = 3126, cap = 3126))
            assertTrue(filled in 2814..3126, "native fill was $filled of 3126")
        }
    }

    @Test
    fun `thinking and RAG in the growth are not charged to the replay`() {
        val user = text.prose(100)
        val reply = text.prose(900)
        val cost = stored(user, reply, notReplayed = instructions + text.prose(1000) + text.prose(2000))!!
        val actual = native(user) + native(reply) + TURN_MARKER_TOKENS
        assertTrue(cost in actual..(actual * 3 / 2), "cost $cost, native $actual")
    }

    @Test
    fun `thinking that the native count leaves out does not lower the cost below the text`() {
        val user = text.prose(100)
        val reply = text.prose(900)
        val actual = native(user) + native(reply)
        assertTrue(exchangeReplayTokens(actual + 400, user, reply, notReplayed = text.prose(2000))!! >= actual)
    }

    @Test
    fun `text denser than the conservative rate keeps its native count`() {
        // One token per character: 700 tokens, where tokenCost says 400.
        val dense = "{".repeat(700)
        assertEquals(400, tokenCost(dense))
        assertTrue(exchangeReplayTokens(705, "a", dense, notReplayed = "")!! >= 700)
    }

    @Test
    fun `missing, zero, negative and too small growth store nothing`() {
        val user = text.prose(100)
        val reply = text.prose(900)
        assertNull(exchangeReplayTokens(null, user, reply, ""))
        assertNull(exchangeReplayTokens(0, user, reply, ""))
        assertNull(exchangeReplayTokens(-1200, user, reply, ""))
        assertNull(exchangeReplayTokens(40, user, reply, ""))
        // The growth holds the RAG block but not the exchange.
        val rag = text.prose(1000)
        assertNull(exchangeReplayTokens(minimumTokenCount(rag) + 20, user, reply, rag))
    }

    @Test
    fun `a turn with no usable count is charged the conservative cost`() {
        val user = text.prose(100)
        val reply = text.digits(400)
        val conservative = tokenCost(user) + tokenCost(reply) + TURN_MARKER_TOKENS
        for (count in listOf(null, 0, -5)) assertEquals(conservative, ReplayTurn(user, reply, count).cost)
        assertTrue(conservative >= native(user) + native(reply) + TURN_MARKER_TOKENS)
    }

    @Test
    fun `a stored count too small for the text is raised to the expected count`() {
        val reply = text.digits(400)
        assertTrue(ReplayTurn("ok", reply, nativeTokens = 3).cost >= native(reply))
    }

    @Test
    fun `the cap limits expected tokens and the budget limits conservative cost`() {
        // Prose of 350 characters: 200 tokens at the conservative cost, 100 by the stored count.
        val texts = List(20) { "a".repeat(175) to "b".repeat(175) }
        val counted = texts.map { ReplayTurn(it.first, it.second, nativeTokens = 100) }
        val uncounted = texts.map { ReplayTurn(it.first, it.second) }
        assertEquals(10, manager.selectHistory(counted, budget = 1000, cap = 1000).size)
        assertEquals(counted.takeLast(7), manager.selectHistory(counted, budget = 1000, cap = 700))
        assertEquals(5, manager.selectHistory(uncounted, budget = 1050, cap = 1050).size)
        // A stored count never keeps fewer turns than no count would.
        assertEquals(5, manager.selectHistory(counted, budget = 1050, cap = 100).size)
        // The replay the app asks for: the cap is a share of the budget.
        assertEquals(600, ContextWindowManager.replayCap(1000))
    }

    @Test
    fun `an oversize newest turn is kept truncated within the budget`() {
        val old = ReplayTurn("old", "old")
        for (newest in listOf(
            turn(text.prose(3000), text.prose(6000)),
            turn(text.digits(3000), text.digits(3000)),
            turn(text.prose(3000), text.digits(3000)),
            ReplayTurn(text.prose(3000), text.digits(3000)),
            ReplayTurn("😀".repeat(900), "ā".repeat(900)),
        )) {
            val kept = manager.selectHistory(listOf(old, newest), budget = 1000).single()
            assertTrue(kept.user.isNotEmpty() && kept.assistant.isNotEmpty())
            assertTrue(newest.user.startsWith(kept.user) && newest.assistant.startsWith(kept.assistant))
            assertTrue(!kept.user.last().isHighSurrogate())
            assertTrue(nativeOf(listOf(kept)) <= 1000, "native ${nativeOf(listOf(kept))} is over the budget")
        }
    }

    @Test
    fun `the turn markers are charged, so many short turns do not overfill the budget (#3419)`() {
        val short = List(200) { ReplayTurn("ok $it", "yes") }
        val kept = manager.selectHistory(short, budget = 512, cap = 512)
        assertEquals(short.takeLast(kept.size), kept)
        assertTrue(kept.sumOf { it.cost } in 480..512, "kept ${kept.size}")
        assertTrue(nativeOf(kept) <= 512, "kept ${kept.size}")
    }

    @Test
    fun `no budget or no turns selects nothing`() {
        assertEquals(emptyList<ReplayTurn>(), manager.selectHistory(listOf(ReplayTurn("a", "b")), budget = 0))
        assertEquals(emptyList<ReplayTurn>(), manager.selectHistory(emptyList(), budget = 100))
        assertEquals(emptyList<ReplayTurn>(), manager.selectHistory(listOf(ReplayTurn("abcdef", "b")), budget = 1))
    }

    @Test
    fun `expected count never exceeds the conservative cost`() {
        for (sample in listOf(text.prose(500), text.digits(500), text.json(500), "kōrero 😀 日本語", "")) {
            assertTrue(expectedTokenCount(sample) <= tokenCost(sample))
            assertTrue(minimumTokenCount(sample) <= expectedTokenCount(sample))
        }
    }
}
