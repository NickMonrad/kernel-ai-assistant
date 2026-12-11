package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2488 — "Here is my list: apples, bread, eggs" is dictated items for a list, never a memory. With no list named the
 * router asks which list (the add_to_list list_name slot); with a list named it adds the items.
 */
class QuickIntentRouterDictatedListTest {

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
            "Here is my list: apples, bread, cheese, dates, eggs.",
            "here is my list: apples, bread, cheese, dates, eggs",
            "Here's my list: milk and eggs",
            "here's my list: milk, eggs and bread",
            "my list is milk, eggs and bread",
            "This is my list: milk, eggs",
        ],
    )
    fun `dictated list without a list name asks which list`(input: String) {
        val result = router.route(input)

        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, input)
        assertEquals("add_to_list", needs.intent.intentName, input)
        assertEquals("list_name", needs.missingSlot.name, input)
        assertFalse(needs.intent.params.containsKey("list_name"), input)
    }

    @Test
    fun `dictated list keeps each item for the add`() {
        val result = router.route("Here is my list: apples, bread, cheese, dates, eggs.")

        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("apples, bread, cheese, dates, eggs", needs.intent.params["item"])
        assertEquals(
            """["apples","bread","cheese","dates","eggs"]""",
            needs.intent.params["items"],
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "here is my shopping list: milk, eggs",
            "Here is my shopping list: milk, eggs.",
            "here's my grocery list: milk and eggs",
            "this is my shopping list: milk, eggs",
            "my grocery list is milk, eggs",
            "my shopping list is milk, eggs and bread",
        ],
    )
    fun `dictated list with a list name adds the items to it`(input: String) {
        val result = router.route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, input)
        assertEquals("add_to_list", match.intent.intentName, input)
        assertEquals(true, match.intent.params["list_name"]?.endsWith(" list"), input)
        assertEquals(true, match.intent.params["items"]?.startsWith("[\""), input)
    }

    @Test
    fun `named dictated list uses the list name and every item`() {
        val result = router.route("here is my shopping list: milk, eggs and bread")

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("shopping list", match.intent.params["list_name"])
        assertEquals("""["milk","eggs","bread"]""", match.intent.params["items"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "here is my list of reasons why I love the sea",
            "Here is my list of reasons why I should learn to cook.",
            "what's on my list",
            "read my list",
            "read me my list",
            "my list is on the fridge",
            "my list is long and boring",
            "my list is milk and eggs",
            "here is my list: what should I buy?",
            "is my list milk, eggs?",
        ],
    )
    fun `prose and list reads are not dictated list adds`(input: String) {
        val result = router.route(input)

        assertFalse(intentOf(result) == "add_to_list", "'$input' must not add to a list: $result")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Here is my list: apples, bread, cheese, dates, eggs.",
            "here is my shopping list: milk, eggs",
            "my grocery list is milk, eggs",
            "my list is milk and eggs",
            "here is my list of reasons why I love the sea",
            "what's on my list",
            "read my list",
            "my list is on the fridge",
        ],
    )
    fun `no dictated list input is ever saved as a memory`(input: String) {
        val result = router.route(input)

        assertFalse(intentOf(result) == "save_memory", "'$input' must not call save_memory: $result")
    }
}
