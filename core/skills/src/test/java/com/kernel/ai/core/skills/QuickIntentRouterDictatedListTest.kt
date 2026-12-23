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
    fun `add apples and eggs to the list routes with the whole item text for the splitter (#2511)`() {
        val match = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("add apples and eggs to the shopping list"),
        )
        assertEquals("add_to_list", match.intent.intentName)
        assertEquals("apples and eggs", match.intent.params["item"])
        assertEquals("shopping list", match.intent.params["list_name"])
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

    @ParameterizedTest
    @ValueSource(
        strings = [
            "my to-do list is huge, I'm stressed",
            "my bucket list is long, I want to do so much",
            "here is my list: I'm stressed, eggs",
            "here's my list: what do you think",
            "here is my list: milk, I need to buy so many things",
        ],
    )
    fun `parts that read as clauses fall through instead of becoming items`(input: String) {
        val result = router.route(input)

        assertFalse(intentOf(result) == "add_to_list", "'$input' must not add clauses: $result")
        assertFalse(intentOf(result) == "save_memory", "'$input' must not call save_memory: $result")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "here's my new list: milk, eggs",
            "here is my full list: milk, eggs",
            "here is my complete list: milk, eggs",
        ],
    )
    fun `modifiers alone do not name a list`(input: String) {
        val result = router.route(input)

        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, input)
        assertEquals("list_name", needs.missingSlot.name, input)
        assertFalse(needs.intent.params.containsKey("list_name"), input)
    }

    @Test
    fun `modifiers are dropped from a named list`() {
        val updated = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("my updated shopping list: milk, eggs"),
        )
        assertEquals("shopping list", updated.intent.params["list_name"])

        val latest = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("my latest shopping list is milk, eggs"),
        )
        assertEquals("shopping list", latest.intent.params["list_name"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "ok, so here is my list: milk, eggs",
            "right, here is my list: milk, eggs",
            "alright here's my list: milk, eggs",
            "here is my list, milk, eggs",
        ],
    )
    fun `lead-ins and comma after list still dictate items`(input: String) {
        val result = router.route(input)

        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, input)
        assertEquals("add_to_list", needs.intent.intentName, input)
        assertEquals("list_name", needs.missingSlot.name, input)
    }

    @Test
    fun `is with a colon names the list`() {
        val match = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route("my shopping list is: milk, eggs"),
        )
        assertEquals("shopping list", match.intent.params["list_name"])
        assertEquals("""["milk","eggs"]""", match.intent.params["items"])
    }

    @Test
    fun `several dictated items ask which list to add them to`() {
        val needs = assertInstanceOf(
            QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            router.route("Here is my list: apples, bread, eggs"),
        )
        assertEquals("Which list should I add them to?", needs.missingSlot.promptTemplate)
    }

    /**
     * Best of three after one warm-up call, so a busy CI machine does not fail the test. The limit only has to catch a
     * regex that backtracks out of control; it is not a speed target. At 40,000 spaces a quadratic one is over the limit.
     */
    private fun assertRoutesInBoundedTime(input: String) {
        val label = "'${input.take(20)}...' (${input.length} characters)"
        assertFalse(intentOf(router.route(input)) == "add_to_list", "$label must not add")
        val bestMs = (1..3).minOf {
            val started = System.nanoTime()
            router.route(input)
            (System.nanoTime() - started) / 1_000_000
        }
        assertTrue(bestMs < 1_000, "route took $bestMs ms at best for $label")
    }

    @Test
    fun `a long run of spaces after the colon routes in bounded time and falls through`() {
        assertRoutesInBoundedTime("here is my list:" + " ".repeat(40_000))
    }

    @Test
    fun `hostile whitespace shapes route in bounded time without adding`() {
        val spaces = " ".repeat(40_000)
        for (input in listOf("my$spaces" + "list is x?", "here is my$spaces" + "list x", "here is my list:$spaces" + "x?")) {
            assertRoutesInBoundedTime(input)
        }
    }

    @Test
    fun `a long run of lead-in words does not throw`() {
        val input = "ok ".repeat(1500) + "my list: x"

        val result = router.route(input)

        assertFalse(intentOf(result) == "add_to_list", "lead-in run must not add: $result")
    }

    @Test
    fun `a long run of lead-in words before remove from my list does not overflow a 1 MB stack`() {
        val input = "ok ".repeat(3000) + "remove milk from my list"
        val result = java.util.concurrent.atomic.AtomicReference<QuickIntentRouter.RouteResult?>()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = Thread(null, {
            try {
                result.set(router.route(input))
            } catch (t: Throwable) {
                failure.set(t)
            }
        }, "route-1mb", 1L shl 20)
        worker.start()
        worker.join()

        assertEquals(null, failure.get(), "route must not throw on a 1 MB stack")
        assertFalse(intentOf(result.get()!!) == "remove_from_list", "a run of 'ok' is not a removal lead: ${result.get()}")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "my list is what my dad is doing",
            "my shopping list is long and my patience is short",
        ],
    )
    fun `my list is sentences are never saved as a memory`(input: String) {
        val result = router.route(input)

        assertFalse(intentOf(result) == "save_memory", "'$input' must not call save_memory: $result")
    }
}

class AnaphoricListAddSplitItemsTest {

    @Test
    fun `and splits only the last part when commas are present`() {
        assertEquals(
            listOf("mac and cheese", "salt and pepper", "bread"),
            AnaphoricListAddResolver.splitItems("mac and cheese, salt and pepper, bread"),
        )
        assertEquals(listOf("milk", "eggs", "bread"), AnaphoricListAddResolver.splitItems("milk, eggs and bread"))
        assertEquals(listOf("apples", "cheese"), AnaphoricListAddResolver.splitItems("apples, and cheese"))
    }

    @Test
    fun `numeric commas are not item separators`() {
        assertEquals(listOf("1,000 g flour", "eggs"), AnaphoricListAddResolver.splitItems("1,000 g flour, eggs"))
    }

    @Test
    fun `kept-together pairs stay one item (#2511)`() {
        assertEquals(listOf("mac and cheese"), AnaphoricListAddResolver.splitItems("mac and cheese"))
        assertEquals(
            listOf("salt and vinegar", "ben and jerry's", "mum and dad", "romeo and juliet", "fish and chips"),
            AnaphoricListAddResolver.splitItems("salt and vinegar, ben and jerry's, mum and dad, romeo and juliet, fish and chips"),
        )
        assertEquals(listOf("salt and pepper", "milk"), AnaphoricListAddResolver.splitItems("salt and pepper and milk"))
        assertEquals(
            listOf("mac and cheese", "salt and pepper", "bread"),
            AnaphoricListAddResolver.splitItems("mac and cheese, salt and pepper, bread"),
        )
    }

    @Test
    fun `trailing politeness is dropped`() {
        assertEquals(listOf("milk", "eggs"), AnaphoricListAddResolver.splitItems("milk, eggs please"))
        assertEquals(listOf("milk", "eggs"), AnaphoricListAddResolver.splitItems("milk and eggs, thank you"))
        assertEquals(emptyList<String>(), AnaphoricListAddResolver.splitItems("please"))
    }
}
