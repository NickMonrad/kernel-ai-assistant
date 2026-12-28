package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2581 on device: "forget that …", "forget what I said about …" and "delete the memory about …" route to forget_memory,
 * and the never-mind uses of "forget" fall through, through the regex layer of [QuickIntentRouter] on the Android regex
 * engine (ICU). The birthday lookahead and the curly apostrophe are the parts of the new pattern ICU must accept.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterForgetMemoryDeviceTest {

    private val router = QuickIntentRouter()

    private fun assertForgetMemory(input: String, query: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(input, "forget_memory", intent.intentName)
        assertEquals(input, query, intent.params["query"])
    }

    private fun assertNotForgetMemory(input: String) {
        val result = router.route(input)
        val routed = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertTrue("\"$input\" must not route to forget_memory, was $result", routed != "forget_memory")
    }

    @Test
    fun forgetPhrasesNameTheMemory() {
        assertForgetMemory("forget that I’m allergic to nuts", "I’m allergic to nuts")
        assertForgetMemory("forget what I said about my dentist", "my dentist")
        assertForgetMemory("delete the memory about Sarah’s gift", "Sarah’s gift")
        assertForgetMemory("forget that the test owl 2581", "the test owl 2581")
        assertForgetMemory("forget that the test owl 2581 likes tea", "the test owl 2581 likes tea")
    }

    @Test
    fun clockAndReminderForgetFallsThroughToTheCommand() {
        assertNotForgetMemory("forget that alarm at 7")
        assertNotForgetMemory("forget that my timer")
        assertNotForgetMemory("forget that reminder about mum")
    }

    @Test
    fun neverMindForgetFallsThrough() {
        assertNotForgetMemory("don't forget to buy milk")
        assertNotForgetMemory("I forgot that I'm allergic to nuts")
        assertNotForgetMemory("forget it")
        assertNotForgetMemory("forget about it")
    }

    @Test
    fun dontForgetToAddIsAListAdd() {
        // #2610: "don't forget to add X [to my|the (shopping) list]" is a list add, on the Android regex engine.
        listOf(
            "don't forget to add milk",
            "don’t forget to add milk",
            "don't forget to add milk to my list",
            "don’t forget to add milk to the shopping list",
        ).forEach { input ->
            val routed = when (val result = router.route(input)) {
                is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
                is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
                else -> null
            }
            assertEquals(input, "add_to_list", routed)
        }
        assertNotForgetMemory("don't forget to add milk")
    }

    @Test
    fun aBirthdayForgetIsAForgetAndTheDatesListKeepsItsRule() {
        assertForgetMemory("forget that Sarah’s birthday is in March", "Sarah’s birthday is in March")
        assertNotForgetMemory("forget Sarah’s birthday from my important dates")
    }

    /** #3040: the whole wording table, on ICU. JVM: ForgetWordingRouteTest. */
    @Test
    fun everyWordingInTheTableRoutesAsOnTheJvm() {
        val wrong = InstrumentationRegistry.getInstrumentation().context.assets.open("router/forget_wording.tsv")
            .bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { line ->
                val cells = line.split("\t")
                val result = router.route(cells[0])
                val intent = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent
                val isForget = intent?.intentName == "forget_memory"
                val expected = cells[1] == "forget_memory"
                line.takeIf { isForget != expected || (expected && intent?.params?.get("query") != cells[2]) }?.let { "$it -> $result" }
            }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}
