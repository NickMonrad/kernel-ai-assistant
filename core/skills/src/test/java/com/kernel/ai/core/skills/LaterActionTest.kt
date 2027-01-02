package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.time.LocalDateTime

/** #2703: a command with a condition that is not here yet is asked about and does not run. */
class LaterActionTest {
    private val router = QuickIntentRouter(clock = { LocalDateTime.parse("2026-12-14T09:00:00") })

    private fun later(text: String): RouteResult.Later? = (router.route(text) as? RouteResult.FallThrough)?.later

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "after lunch set a timer for 10 minutes|set a timer for 10 minutes",
            "After lunch, set a timer for 10 minutes.|set a timer for 10 minutes.",
            "after work turn on the torch|turn on the torch",
            "hey jandal after work please turn on the torch|turn on the torch",
            "before bed turn off the lights|turn off the lights",
            "just before bed turn off the wifi|turn off the wifi",
            "after breakfast turn on bluetooth|turn on bluetooth",
            "before work I need to set a timer for 10 minutes|set a timer for 10 minutes",
            "after lunch set a timer|set a timer",
            "after work call mum|call mum",
            "after dark turn on the lights|turn on the lights",
            "set a timer for 10 minutes after lunch|set a timer for 10 minutes",
            "set a timer for 20 minutes after dinner please|set a timer for 20 minutes",
            "turn on the torch after work|turn on the torch",
            "turn off the lights after dinner|turn off the lights",
            "ring nan after tea|ring nan",
            "after breakfast today set a timer for 10 minutes|set a timer for 10 minutes",
            "tonight after tea turn off the lights|turn off the lights",
            "Tomorrow, after work, turn on the torch.|turn on the torch.",
            "ring nan after lunch today|ring nan",
            "turn off the lights after tea tonight|turn off the lights",
            "set a timer for 10 minutes after work tomorrow|set a timer for 10 minutes",
            // #3408: the name stays with the timer.
            "after lunch set a timer for 10 minutes and call it eggs|set a timer for 10 minutes called eggs",
        ],
    )
    fun `the command is held and the yes runs it without the condition`(text: String, action: String) {
        val route = router.route(text) as RouteResult.FallThrough
        assertEquals(action, route.later?.action)
        assertEquals(QuickIntentRouter.FallThroughFrame.Conditional, route.frame)
        assertTrue(router.route(action).let { it is RouteResult.RegexMatch || it is RouteResult.NeedsSlot })
        assertNull(later(action))
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "after lunch set a timer for 10 minutes|I can't start a timer later. Do you want me to start it now?",
            "after work turn on the torch|I can't turn on the torch later. Do you want me to turn it on now?",
            "after work call mum|I can't call mum later. Do you want me to call now?",
            "before bed turn off the lights|I can't do that later. Do you want me to do it now?",
        ],
    )
    fun `the question says what can't be done later`(text: String, question: String) = assertEquals(question, later(text)?.question)

    @ParameterizedTest
    @ValueSource(
        strings = [
            // A reminder, an alarm, an event, a list, a note and a question do what they did.
            "after lunch remind me to take my pills", "remind me after work to call mum", "remind me to call mum after work",
            "after lunch set an alarm for 3pm", "after dinner add milk to the shopping list", "add after dinner mints to the shopping list",
            "after lunch what's the weather", "after lunch today what's the weather", "after work how long is left on my timer", "make a note after work call the plumber",
            "after lunch set a timer for 10 minutes and remind me to call mum",
            // Dictated words, titles and the alarm that is meant.
            "text mum I'll call after work", "play some music after dinner", "text mum I'll call after work tomorrow", "play songs from after dinner", "cancel my alarm after lunch",
            // The end can be wanted now.
            "set a timer for 20 minutes before dinner", "turn off the lights before bed",
            // Known limits: another day, "is over", and joined commands.
            "on friday after work call mum", "after work on friday call mum", "call mum tomorrow after work", "when lunch is over turn on the torch", "after lunch set a timer for 10 minutes and turn on the torch",
            // No fixed event, or not a condition at all.
            "after I get home turn on the torch", "after work mode turn on the lights", "I had a nap after lunch set a timer for 10 minutes",
            "after lunch timer for 10 minutes", "don't set a timer after lunch", "should I set a timer after lunch", "after lunch",
            "set a timer for 10 minutes", "turn on the torch", "after work call it a day", "after work open plan office tips",
        ],
    )
    fun `everything else routes as before`(text: String) = assertNull(later(text))

    @ParameterizedTest
    @ValueSource(strings = ["set a timer for 10 minutes", "turn on the torch", "turn off the lights"])
    fun `the task of a reminder for later does not run and its time is asked`(task: String) {
        val route = router.route("remind me after lunch to $task") as RouteResult.NeedsSlot
        assertEquals("add_reminder" to mapOf("item" to task), route.intent.intentName to route.intent.params)
        assertEquals("time", route.missingSlot.name)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "after work call 111", "after work today call 111", "tonight after dinner he fell down call an ambulance", "after lunch call an ambulance", "after dinner he fell down call an ambulance",
            "mum collapsed after lunch call an ambulance", "call the police after work", "after work call the police",
        ],
    )
    fun `a call for help is never asked about`(text: String) = assertNull(later(text))

    @Test
    fun `a long message is read in time`() {
        val texts = listOf("after lunch ", "tonight after lunch today ", "after work before bed ", " after dinner tonight", "right after ", "on ").map { it.repeat(20_000 / it.length) }
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(20)) { texts.forEach { assertNull(later(it)) } }
    }
}
