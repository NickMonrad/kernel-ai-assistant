package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2543 — "remember ..." is a save_memory, with or without a wake word or name in front ("Jandal, remember ..."). A list
 * sentence without "remember" is a dictated list: a named list gets the items directly, an unnamed one asks which list.
 */
class QuickIntentRouterRememberNamedListTest {

    private lateinit var router: QuickIntentRouter

    @BeforeEach
    fun setUp() {
        router = QuickIntentRouter()
    }

    private fun intentOf(result: QuickIntentRouter.RouteResult): String? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        else -> null
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remember my packing list is passport, charger, adapter",
            "Jandal, remember my packing list is passport, charger, adapter",
            "Jandal, remember my packing list is passport, charger, adapter",
            "Hey Jandal, remember my packing list is passport, charger, adapter",
            "remember my shopping list is on the fridge",
            "Jandal, remember my shopping list is on the fridge",
            "remember my list is passport, charger, adapter",
            "Jandal, remember my list is passport, charger, adapter",
        ],
    )
    fun `remember a list sentence is a save_memory whether or not a name is named`(input: String) {
        val result = router.route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, input)
        assertEquals("save_memory", match.intent.intentName, input)
        assertTrue(match.intent.params["content"]?.startsWith("my ") == true, input)
        assertFalse(match.intent.params.containsKey("list_name"), input)
    }

    @Test
    fun `remember my packing list keeps the whole sentence as the memory`() {
        val result = router.route("Jandal, remember my packing list is passport, charger, adapter")

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("my packing list is passport, charger, adapter", match.intent.params["content"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "my packing list is passport, charger, adapter",
            "Jandal, my packing list is passport, charger, adapter",
            "Jandal, my packing list is passport, charger, adapter",
            "Jandal, here is my packing list: passport, charger, adapter",
            "here is my packing list: passport, charger, adapter",
        ],
    )
    fun `dictated items for a named list add to that list, without asking which list`(input: String) {
        val result = router.route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, input)
        assertEquals("add_to_list", match.intent.intentName, input)
        assertEquals("packing list", match.intent.params["list_name"], input)
        assertEquals("passport, charger, adapter", match.intent.params["item"], input)
        assertEquals("""["passport","charger","adapter"]""", match.intent.params["items"], input)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "here is my list: passport, charger, adapter",
            "Jandal, here is my list: passport, charger, adapter",
            "my list is passport, charger, adapter",
            "Jandal, my list is passport, charger, adapter",
        ],
    )
    fun `dictated items with no list named ask which list, and keep the items`(input: String) {
        val result = router.route(input)

        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, input)
        assertEquals("add_to_list", needs.intent.intentName, input)
        assertEquals("list_name", needs.missingSlot.name, input)
        assertEquals("passport, charger, adapter", needs.intent.params["item"], input)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Jandal, my packing list is on the fridge",
            "Jandal, what's on my packing list",
            "Jandal, read my packing list",
            "Jandal, remember that I parked on level 3",
        ],
    )
    fun `a wake word in front does not turn prose into a list add`(input: String) {
        val result = router.route(input)

        assertFalse(intentOf(result) == "add_to_list", "'$input' must not add to a list: $result")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Jandal, my list is on the fridge",
            "my list is on the fridge",
        ],
    )
    fun `a list sentence with no comma is never a memory`(input: String) {
        val result = router.route(input)

        assertFalse(intentOf(result) == "save_memory", "'$input' must not call save_memory: $result")
    }

    @Test
    fun `remember that a plain fact is still a save_memory with the fact as content`() {
        val result = router.route("remember that the gate code is 4417")

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("save_memory", match.intent.intentName)
        assertEquals("the gate code is 4417", match.intent.params["content"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remember my packing list is passport, charger, adapter",
            "Jandal, remember my packing list is passport, charger, adapter",
            "remember that I parked on level 3",
        ],
    )
    fun `isRememberCommand is true for a remember lead, with or without a name in front`(input: String) {
        assertTrue(QuickIntentRouter.isRememberCommand(input), input)
    }

    @Test
    fun `hey comma jandal comma remember is a save_memory and isRememberCommand (#2543)`() {
        assertTrue(QuickIntentRouter.isRememberCommand("Hey, Jandal, remember my packing list is passport"))
        val result = router.route("Hey, Jandal, remember my passport is in the drawer")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("save_memory", match.intent.intentName)
        assertEquals("my passport is in the drawer", match.intent.params["content"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remember my packing list is passport, charger, adapter",
            "Jandal, remember my packing list is passport, charger",
            "remember that the gate code is 4417",
            "Jandal, remember passport and charger and the adapter",
        ],
    )
    fun `isRememberSaveClause is true for a sentence with is or are, or more than three words`(input: String) {
        assertTrue(QuickIntentRouter.isRememberSaveClause(input), input)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remember the milk",
            "Jandal, remember the milk",
            "remember eggs",
            "milk",
        ],
    )
    fun `isRememberSaveClause is false for a short remember reply`(input: String) {
        assertFalse(QuickIntentRouter.isRememberSaveClause(input), input)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "here is my packing list: passport, charger, adapter",
            "my packing list is passport, charger, adapter",
            "passport, charger, adapter",
            "shopping",
        ],
    )
    fun `isRememberCommand is false for list answers and dictation`(input: String) {
        assertFalse(QuickIntentRouter.isRememberCommand(input), input)
    }
}
