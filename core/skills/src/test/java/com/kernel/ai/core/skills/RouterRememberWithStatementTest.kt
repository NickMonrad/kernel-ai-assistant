package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2951: a direct "remember ..." request saves when a statement comes before or after it, in the same message. A message
 * that only mentions, negates or supposes remembering never saves, and a joined command never runs beside a statement.
 */
class RouterRememberWithStatementTest {

    private val router = QuickIntentRouter()

    private fun intentNames(result: RouteResult): List<String> = when (result) {
        is RouteResult.Clauses -> result.clauses.flatMap { intentNames(it.result) }
        is RouteResult.RegexMatch -> listOf(result.intent.intentName)
        is RouteResult.NeedsSlot -> listOf(result.intent.intentName)
        is RouteResult.ClassifierMatch -> listOf(result.intent.intentName)
        is RouteResult.FallThrough -> emptyList()
    }

    private fun savedContents(result: RouteResult): List<String> = when (result) {
        is RouteResult.Clauses -> result.clauses.flatMap { savedContents(it.result) }
        is RouteResult.RegexMatch ->
            if (result.intent.intentName == "save_memory") listOf(result.intent.params["content"].orEmpty()) else emptyList()
        else -> emptyList()
    }

    @Test
    fun `remember request followed by a statement saves the fact and hands the statement on as a statement`() {
        val result = router.route("Please remember my new test shed padlock code is 4417. It is only a test fact.")
        val clauses = assertInstanceOf(RouteResult.Clauses::class.java, result)
        assertEquals(2, clauses.clauses.size)
        val save = assertInstanceOf(RouteResult.RegexMatch::class.java, clauses.clauses[0].result)
        assertEquals("save_memory", save.intent.intentName)
        assertEquals("my new test shed padlock code is 4417", save.intent.params["content"])
        val statement = assertInstanceOf(RouteResult.FallThrough::class.java, clauses.clauses[1].result)
        assertEquals(FallThroughFrame.Statement, statement.frame)
        assertTrue(clauses.clauses[1].text.contains("It is only a test fact"))
    }

    @Test
    fun `statement followed by a remember request still saves the request`() {
        val result = router.route("It is only a test fact. Please remember my shed padlock code is 4417.")
        val clauses = assertInstanceOf(RouteResult.Clauses::class.java, result)
        assertEquals(listOf("my shed padlock code is 4417"), savedContents(result))
        val statement = assertInstanceOf(RouteResult.FallThrough::class.java, clauses.clauses[0].result)
        assertEquals(FallThroughFrame.Statement, statement.frame)
    }

    @Test
    fun `contraction statement after a remember request is not saved with the request`() {
        val result = router.route("Please remember my shed code is 4417. It's only a test fact.")
        assertEquals(listOf("my shed code is 4417"), savedContents(result))
        assertInstanceOf(RouteResult.Clauses::class.java, result)
    }

    @Test
    fun `two remember requests in one message both save`() {
        val result = router.route("Please remember my shed code is 4417. Remember the blue shed is by the fence.")
        assertEquals(listOf("my shed code is 4417", "the blue shed is by the fence"), savedContents(result))
    }

    @Test
    fun `negated remember request does not save beside a statement`() {
        assertFalse(savedContents(router.route("Please don't remember my shed padlock code is 4417. It is only a test fact.")).isNotEmpty())
    }

    @Test
    fun `question about remembering does not save beside a statement`() {
        assertFalse(savedContents(router.route("Did you remember my new test shed padlock code is 4417? It is only a test fact.")).isNotEmpty())
    }

    @Test
    fun `report about remembering does not save beside a statement`() {
        assertFalse(savedContents(router.route("I told you to remember my shed padlock code is 4417. It is only a test fact.")).isNotEmpty())
    }

    @Test
    fun `remember request followed by a question stays a joined turn that saves nothing`() {
        val result = router.route("Please remember my shed code is 4417. Is it a test?")
        assertEquals(emptyList<String>(), savedContents(result))
        assertEquals(FallThroughFrame.UnsafeClauses, (result as RouteResult.FallThrough).frame)
    }

    @Test
    fun `remember request followed by a conditional command never runs the command`() {
        val result = router.route("Please remember my shed code is 4417. If Sarah calls, cancel the alarm.")
        assertFalse(intentNames(result).contains("cancel_alarm"))
    }

    @Test
    fun `remember request and statement beside another command stays a joined turn that runs nothing`() {
        val result = router.route("Please remember my shed code is 4417. It is a test. Turn on the torch.")
        assertEquals(FallThroughFrame.UnsafeClauses, (result as RouteResult.FallThrough).frame)
        assertFalse(intentNames(result).contains("toggle_flashlight_on"))
    }

    @Test
    fun `statement with a command head still makes a joined turn that refuses the statement's command`() {
        val result = router.route("It is only a test fact. Turn on the torch.")
        assertEquals(FallThroughFrame.UnsafeClauses, (result as RouteResult.FallThrough).frame)
        assertEquals(emptyList<String>(), savedContents(result))
    }
}
