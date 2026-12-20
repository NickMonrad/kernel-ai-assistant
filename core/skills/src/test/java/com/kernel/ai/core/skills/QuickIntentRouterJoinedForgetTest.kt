package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate

/**
 * #2912 — "forget <X>, then remind me to <Y>" must never save a memory. A joined forget falls through framed, so the
 * model's turn is read-only: save_memory and run_intent to a save are refused by [FramedTurnGate].
 */
class QuickIntentRouterJoinedForgetTest {

    private val router = QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(12, 0) })
    private val contracts = IntentContractRegistry()

    /** The intent names a route would run: a regex match, a slot question, or every clause of a joined request. */
    private fun routedIntentNames(result: RouteResult): List<String> = when (result) {
        is RouteResult.RegexMatch -> listOf(result.intent.intentName)
        is RouteResult.NeedsSlot -> listOf(result.intent.intentName)
        is RouteResult.Clauses -> result.clauses.flatMap { clause -> routedIntentNames(clause.result) }
        is RouteResult.ClassifierMatch -> listOf(result.intent.intentName)
        else -> emptyList()
    }

    @ParameterizedTest(name = "\"{0}\" never saves a memory and falls through framed")
    @ValueSource(
        strings = [
            "Forget that my dog is called Biscuit, then remind me to walk him",
            "Jandal, forget that my dog is called Biscuit, then remind me to walk him",
            "Forget that my dog is called Biscuit then remind me to walk him",
            "Forget that my dog is called Biscuit and remind me to walk him",
            "forget that my dog is called biscuit and remind me to walk him at 5",
            "Forget that my dog is called Biscuit, and then remind me to walk him",
            "forget my dog's name and remind me to walk him",
            "forget my dog's name, then remind me to walk him",
            "forget my dog and remind me to walk him",
            "forget that my dog is called Biscuit and set an alarm for 7",
            "forget that I like tea, then set an alarm for 7",
            "forget that I like tea, and set an alarm for 7",
            "forget that I like tea then remind me to buy milk",
        ],
    )
    fun joinedForgetNeverSavesAMemory(phrase: String) {
        val result = router.route(phrase)
        assertTrue(routedIntentNames(result).none { it == "save_memory" }, "route('$phrase') = $result")
        assertTrue(routedIntentNames(result).none { it == "forget_memory" }, "route('$phrase') = $result")
        val fallThrough = assertInstanceOf(RouteResult.FallThrough::class.java, result, "route('$phrase')")
        assertNotNull(fallThrough.frame, "route('$phrase') must be framed so the model turn is read-only")
    }

    @ParameterizedTest(name = "framed turn for \"{0}\" refuses save_memory")
    @ValueSource(
        strings = [
            "Forget that my dog is called Biscuit, then remind me to walk him",
            "forget my dog's name and remind me to walk him",
            "forget that I like tea, then set an alarm for 7",
        ],
    )
    fun framedTurnRefusesSaveMemory(phrase: String) {
        val fallThrough = assertInstanceOf(RouteResult.FallThrough::class.java, router.route(phrase))
        val gate = FramedTurnGate(
            contracts,
            fallThrough.framedIntents,
            FramedTurnGate.handOffText(fallThrough),
        )
        assertNotNull(gate.refusalForSkill("save_memory"))
        assertNotNull(gate.refusalForSkill("run_intent", "save_memory"))
        assertNotNull(gate.refusalForSkill("run_intent", "forget_memory"))
    }

    @Test
    fun forgetThatMemoryStillRoutesToForgetMemory() {
        val intent = assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("forget that my dog is called Biscuit")).intent
        assertEquals("forget_memory", intent.intentName)
        assertEquals("my dog is called Biscuit", intent.params["query"])
    }

    @Test
    fun forgetMyDogsNameStillRoutesToForgetMemory() {
        val intent = assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("forget my dog's name")).intent
        assertEquals("forget_memory", intent.intentName)
    }

    @Test
    fun rememberThatStillSavesAMemory() {
        val intent = assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("remember that my dog is called Biscuit")).intent
        assertEquals("save_memory", intent.intentName)
        assertEquals("my dog is called Biscuit", intent.params["content"])
    }

    @Test
    fun remindMeToWalkTheDogAtFiveStillRoutesToAReminder() {
        val intent = assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("remind me to walk the dog at 5")).intent
        assertEquals("add_reminder", intent.intentName)
        assertEquals("walk the dog", intent.params["item"])
        assertEquals("17:00", intent.params["time"])
    }

    @Test
    fun dontForgetToBuyMilkStillAddsToTheList() {
        val intent = assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("don't forget to buy milk")).intent
        assertEquals("add_to_list", intent.intentName)
        assertEquals("milk", intent.params["item"])
    }
}
