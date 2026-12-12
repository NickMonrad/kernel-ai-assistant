package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SlotFillerManagerTest {
    private lateinit var manager: SlotFillerManager

    private val conversationOne = "conv-1"
    private val conversationTwo = "conv-2"

    @BeforeEach
    fun setUp() {
        manager = SlotFillerManager(IntentContractRegistry())
    }

    @Test
    fun `send email chains contact subject and body before completion`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "send_email",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(
                    name = "contact",
                    promptTemplate = "Who would you like to email?",
                ),
            ),
        )

        val first = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "to Nick"),
        )
        assertTrue(manager.hasPendingFor(conversationOne))
        assertEquals("subject", first.request.missingSlot.name)
        assertEquals(
            "What's the subject of your email to Nick?",
            first.request.promptMessage,
        )

        val second = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "Weekend plans"),
        )
        assertTrue(manager.hasPendingFor(conversationOne))
        assertEquals("body", second.request.missingSlot.name)
        assertEquals(
            "What would you like the email to say?",
            second.request.promptMessage,
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "Let's catch up on Saturday"),
        )
        assertFalse(manager.hasPending)
        assertEquals(
            mapOf(
                "contact" to "Nick",
                "subject" to "Weekend plans",
                "body" to "Let's catch up on Saturday",
            ),
            completed.params,
        )
    }

    @Test
    fun `pending slot fill is scoped to its originating conversation`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "send_email",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("contact", "Who would you like to email?"),
            ),
        )

        assertFalse(manager.hasPendingFor(conversationTwo))
        assertTrue(manager.hasPendingFor(conversationOne))
    }

    @Test
    fun `starting a second conversation slot fill preserves the first one`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "send_email",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("contact", "Who would you like to email?"),
            ),
        )

        manager.startSlotFill(
            conversationTwo,
            PendingSlotRequest(
                intentName = "send_sms",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("contact", "Who do you want to send a message to?"),
            ),
        )

        assertTrue(manager.hasPendingFor(conversationOne))
        assertTrue(manager.hasPendingFor(conversationTwo))

        assertEquals("send_email", manager.pendingRequestFor(conversationOne)?.intentName)
        assertEquals("send_sms", manager.pendingRequestFor(conversationTwo)?.intentName)
    }

    @Test
    fun `add to list asks for list name after item reply`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_to_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("item", "What would you like to add?"),
            ),
        )

        val firstResult = manager.onUserReply(conversationOne, "Milk")
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, firstResult)
        val first = firstResult as SlotFillResult.NeedsMore
        assertEquals("list_name", first.request.missingSlot.name)
        assertEquals(
            "Which list should I add it to?",
            first.request.promptMessage,
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "on my shopping list"),
        )
        assertFalse(manager.hasPending)
        assertEquals("Milk", completed.params["item"])
        assertEquals("on my shopping list", completed.params["list_name"])
    }

    @Test
    fun `a remember command drops an open list question, and only a list question (#2543)`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_to_list",
                existingParams = mapOf("item" to "apples, bread"),
                missingSlot = SlotSpec("list_name", "Which list should I add them to?"),
            ),
        )
        manager.startSlotFill(
            conversationTwo,
            PendingSlotRequest(
                intentName = "save_memory",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("content", "What would you like me to remember?"),
            ),
        )

        assertFalse(manager.consumesReplyOrDropsQuestion(conversationOne, "Jandal, remember my packing list is passport, charger"))
        assertFalse(manager.hasPendingFor(conversationOne))
        assertFalse(manager.consumesReplyOrDropsQuestion(conversationOne, "Jandal, remember my packing list is passport, charger"))

        // A plain list answer is still the answer to the list question, and any other question keeps its reply.
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_to_list",
                existingParams = mapOf("item" to "apples"),
                missingSlot = SlotSpec("list_name", "Which list should I add it to?"),
            ),
        )
        assertTrue(manager.consumesReplyOrDropsQuestion(conversationOne, "shopping"))
        assertTrue(manager.consumesReplyOrDropsQuestion(conversationTwo, "remember that the code is 4417"))
        assertTrue(manager.hasPendingFor(conversationTwo))

    @Test
    fun `a short remember reply is the list name, so the open list question keeps its items (#2543)`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_to_list",
                existingParams = mapOf("item" to "apples"),
                missingSlot = SlotSpec("list_name", "Which list should I add it to?"),
            ),
        )

        // "Remember the milk" has no clause and only two words after "remember", so it is not dropped.
        assertTrue(manager.consumesReplyOrDropsQuestion(conversationOne, "remember the milk"))
        assertTrue(manager.hasPendingFor(conversationOne))
        assertEquals("apples", manager.pendingRequestFor(conversationOne)?.existingParams?.get("item"))
    }
    }

    @Test
    fun `create list preserves leading words in legitimate list names`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "create_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(
                    name = "list_name",
                    promptTemplate = "What would you like to call the list?",
                ),
            ),
        )

        // "The" should be kept — it's part of the list name "The Boys" (a TV show).
        val titled = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "The Boys"),
        )
        assertEquals("The Boys", titled.params["list_name"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `generic list replies preserve the requested name for shared resolution`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "create_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(
                    name = "list_name",
                    promptTemplate = "What would you like to call the list?",
                ),
            ),
        )
        val todo = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "to do list"),
        )
        assertEquals("to do list", todo.params["list_name"])
        assertFalse(manager.hasPending)

        // Preserve the original phrasing so list resolution can try an exact title first.
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "create_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(
                    name = "list_name",
                    promptTemplate = "What would you like to call the list?",
                ),
            ),
        )
        val possessive = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "my shopping list"),
        )
        assertEquals("my shopping list", possessive.params["list_name"])
        assertFalse(manager.hasPending)

        // Preserve articles for the same exact-title-first resolution path.
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "create_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(
                    name = "list_name",
                    promptTemplate = "What would you like to call the list?",
                ),
            ),
        )
        val article = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "the shopping list"),
        )
        assertEquals("the shopping list", article.params["list_name"])
        assertFalse(manager.hasPending)

        // "My Tasks" (capitalized named list) → keep as-is
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "create_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec(
                    name = "list_name",
                    promptTemplate = "What would you like to call the list?",
                ),
            ),
        )
        val named = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "My Tasks"),
        )
        assertEquals("My Tasks", named.params["list_name"])
        assertFalse(manager.hasPending)

        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "create_list",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("list_name", "What would you like to call the list?"),
            ),
        )
        val listTitle = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "Meal Plan List"),
        )
        assertEquals("Meal Plan List", listTitle.params["list_name"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `important date slot fill extracts terminal date from natural sentence reply`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "save_important_date",
                existingParams = mapOf("label" to "Emily's birthday"),
                missingSlot = SlotSpec(
                    name = "date",
                    promptTemplate = "What date is {label}?",
                ),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "Can you remember that Emily's birthday is 19 November"),
        )

        assertEquals(
            mapOf("label" to "Emily's birthday", "date" to "19 November"),
            completed.params,
        )
        assertFalse(manager.hasPending)
    }

    @Test
    fun `important date slot fill keeps ordinal of month date replies`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "save_important_date",
                existingParams = mapOf("label" to "Emily's birthday"),
                missingSlot = SlotSpec(
                    name = "date",
                    promptTemplate = "What date is {label}?",
                ),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "on 19th of November"),
        )

        assertEquals(
            mapOf("label" to "Emily's birthday", "date" to "19th of November"),
            completed.params,
        )
        assertFalse(manager.hasPending)
    }

    @Test
    fun `reminder schedule reply can fill day and time together`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "buy milk"),
                missingSlot = SlotSpec("day", "Which day should I set the reminder for?"),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "Tomorrow at 5 pm"),
        )

        assertEquals(
            mapOf("item" to "buy milk", "day" to "tomorrow", "time" to "17:00"),
            completed.params,
        )
        assertFalse(manager.hasPending)
    }

    @Test
    fun `reminder day reply preserves item and asks only for time`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "buy milk"),
                missingSlot = SlotSpec("day", "Which day should I set the reminder for?"),
            ),
        )

        val needsMore = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "Tomorrow"),
        )

        assertEquals("tomorrow", needsMore.request.existingParams["day"])
        assertEquals("time", needsMore.request.missingSlot.name)
    }

    @Test
    fun `reminder time reply completes an item-first reminder without a day`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "buy milk"),
                missingSlot = SlotSpec("time", "What time should I remind you to buy milk?"),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "5 pm"),
        )

        assertEquals(mapOf("item" to "buy milk", "time" to "17:00"), completed.params)
        assertFalse(manager.hasPending)
    }

    @Test
    fun `reminder time reply completes using existing day`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "buy milk", "day" to "tomorrow"),
                missingSlot = SlotSpec("time", "What time on tomorrow should I remind you to buy milk?"),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "5 pm"),
        )

        assertEquals(
            mapOf("item" to "buy milk", "day" to "tomorrow", "time" to "17:00"),
            completed.params,
        )
        assertFalse(manager.hasPending)
    }

    @Test
    fun `reminder next monday reply fills day with prefix`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "buy milk"),
                missingSlot = SlotSpec("day", "Which day should I set the reminder for?"),
            ),
        )

        val needsMore = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "Next Monday"),
        )

        assertEquals("next monday", needsMore.request.existingParams["day"])
        assertEquals("time", needsMore.request.missingSlot.name)
        assertTrue(manager.hasPending)
    }

    @Test
    fun `reminder next monday at 5 pm fills day with prefix and time`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = mapOf("item" to "buy milk"),
                missingSlot = SlotSpec("day", "Which day should I set the reminder for?"),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "Next Monday at 5 pm"),
        )

        assertEquals(
            mapOf("item" to "buy milk", "day" to "next monday", "time" to "17:00"),
            completed.params,
        )
        assertFalse(manager.hasPending)
    }

    @Test
    fun `reminder item reply keeps the item and splits off a trailing schedule phrase`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("item", "What should I remind you about?"),
            ),
        )

        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "put the bins out at 5 pm"),
        )

        assertEquals(mapOf("item" to "put the bins out", "time" to "17:00"), completed.params)
        assertFalse(manager.hasPending)
    }

    @Test
    fun `reminder item reply keeps numbers and day-like words inside the item`() {
        for (reply in listOf("call 3 people", "put on sun cream")) {
            manager.startSlotFill(
                conversationOne,
                PendingSlotRequest(
                    intentName = "add_reminder",
                    existingParams = emptyMap(),
                    missingSlot = SlotSpec("item", "What should I remind you about?"),
                ),
            )

            val needsMore = assertInstanceOf(
                SlotFillResult.NeedsMore::class.java,
                manager.onUserReply(conversationOne, reply),
                reply,
            )

            assertEquals(mapOf("item" to reply), needsMore.request.existingParams, reply)
            assertEquals("time", needsMore.request.missingSlot.name, reply)
        }
    }

    @Test
    fun `reminder item reply that is only a schedule asks for the item again`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("item", "What should I remind you about?"),
            ),
        )

        val needsMore = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "tomorrow at 5 pm"),
        )

        assertEquals(mapOf("day" to "tomorrow", "time" to "17:00"), needsMore.request.existingParams)
        assertEquals("item", needsMore.request.missingSlot.name)
    }

    @Test
    fun `reminder item reply with p m accepts the final dot and keeps the day`() {
        startItemSlotFill()
        val completed = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "ring mum tomorrow at 5 p.m."),
        )
        assertEquals(
            mapOf("item" to "ring mum", "day" to "tomorrow", "time" to "17:00"),
            completed.params,
        )

        startItemSlotFill()
        val completedNoDot = assertInstanceOf(
            SlotFillResult.Completed::class.java,
            manager.onUserReply(conversationOne, "put the bins out at 5 pm."),
        )
        assertEquals(mapOf("item" to "put the bins out", "time" to "17:00"), completedNoDot.params)
    }

    @Test
    fun `reminder item reply that is only a p m time asks for the item again with the time kept`() {
        startItemSlotFill()
        val needsMore = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "at 5 p.m."),
        )
        assertEquals(mapOf("time" to "17:00"), needsMore.request.existingParams)
        assertEquals("item", needsMore.request.missingSlot.name)
    }

    @Test
    fun `reminder item reply with a bare hour on another day asks morning or evening and keeps the day`() {
        startItemSlotFill()
        val needsMore = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "ring mum tomorrow at 6"),
        )
        assertEquals(
            mapOf("item" to "ring mum", "day" to "tomorrow", "bare_time" to "06:00"),
            needsMore.request.existingParams,
        )
        assertEquals("time_of_day", needsMore.request.missingSlot.name)

        startItemSlotFill()
        val kidsNeedsMore = assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationOne, "pick up the kids on Monday at 3"),
        )
        assertEquals(
            mapOf("item" to "pick up the kids", "day" to "monday", "bare_time" to "03:00"),
            kidsNeedsMore.request.existingParams,
        )
        assertEquals("time_of_day", kidsNeedsMore.request.missingSlot.name)
    }

    private fun startItemSlotFill() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "add_reminder",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("item", "What should I remind you about?"),
            ),
        )
    }

    @Test
    fun `blank reply cancels and clears pending request`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "send_email",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("contact", "Who would you like to email?"),
            ),
        )

        assertTrue(manager.hasPendingFor(conversationOne))
        val result = manager.onUserReply(conversationOne, "")
        assertInstanceOf(SlotFillResult.Cancelled::class.java, result)
        assertFalse(manager.hasPending)
    }

    @Test
    fun `sequential slot completions do not leak values between independent requests`() {
        // Simulate: complete open_app(app_name=Spotify), then new set_timer(duration_seconds=5min)
        // The second completion must not inherit app_name from the first.

        // First request: open_app → fill app_name=Spotify
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "open_app",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("app_name", "Which app?"),
            ),
        )
        val firstResult = manager.onUserReply(conversationOne, "Spotify")
        assertInstanceOf(SlotFillResult.Completed::class.java, firstResult)
        val completed = firstResult as SlotFillResult.Completed
        assertEquals("open_app", completed.intentName)
        assertEquals("Spotify", completed.params["app_name"])
        assertFalse(manager.hasPending)

        // Second independent request: set_timer → fill duration_seconds=300
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long?"),
            ),
        )
        val secondResult = manager.onUserReply(conversationOne, "5 minutes")
        assertInstanceOf(SlotFillResult.Completed::class.java, secondResult)
        val completed2 = secondResult as SlotFillResult.Completed
        assertEquals("set_timer", completed2.intentName)
        assertEquals("300", completed2.params["duration_seconds"])
        // MUST NOT leak app_name from first request
        assertNull(completed2.params["app_name"])
    }

    @Test
    fun `current reply value wins over stale existing params`() {
        // existingParams carries a stale value (e.g. app_name=5 minutes from a previous bug),
        // but the current reply is "Spotify" — the current reply must win.
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "open_app",
                existingParams = mapOf("app_name" to "5 minutes"),  // stale value
                missingSlot = SlotSpec("app_name", "Which app?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "Spotify")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("Spotify", completed.params["app_name"])
    }

    @Test
    fun `cancel clears all pending state for new independent requests`() {
        // First: create a pending open_app request
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "open_app",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("app_name", "Which app?"),
            ),
        )
        assertTrue(manager.hasPending)

        // Simulate cancellation — new independent command clears incompatible pending slot state
        manager.cancel()

        assertFalse(manager.hasPending)
        assertNull(manager.pendingRequest)

        // New independent request must work fresh
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long?"),
            ),
        )
        assertTrue(manager.hasPending)
        val result = manager.onUserReply(conversationOne, "300")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("set_timer", completed.intentName)
        assertEquals("300", completed.params["duration_seconds"])
    }

    // ── Slot validation integration tests ─────────────────────────────────

    @Test
    fun `invalid timer duration like donuts returns InvalidSlot with clarification`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long would you like the timer for?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "donuts")
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, result)
        val invalid = result as SlotFillResult.InvalidSlot
        assertEquals("duration_seconds", invalid.request.missingSlot.name)
        // Should show a clarification prompt telling the user the value wasn't understood
        assertTrue(invalid.request.promptMessage.isNotBlank())
        // Pending request should still be active for retry
        assertTrue(manager.hasPending)
    }

    @Test
    fun `valid timer duration still completes normally`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long would you like the timer for?"),
            ),
        )
        // "5 minutes" normalises to "300" by SlotSpec.normalizeDurationSlotReply
        val result = manager.onUserReply(conversationOne, "5 minutes")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("300", completed.params["duration_seconds"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `valid timer numeric seconds still completes normally`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long would you like the timer for?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "300")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("300", completed.params["duration_seconds"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `valid timer 30 seconds normalises to 30 and completes`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long would you like the timer for?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "30 seconds")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("30", completed.params["duration_seconds"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `invalid alarm time returns InvalidSlot with clarification`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("time", "What time should I set the alarm for?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "donuts")
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, result)
        val invalid = result as SlotFillResult.InvalidSlot
        assertEquals("time", invalid.request.missingSlot.name)
        assertTrue(invalid.request.promptMessage.isNotBlank())
        assertTrue(manager.hasPending)
    }

    @Test
    fun `valid alarm time still completes normally`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("time", "What time should I set the alarm for?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "5pm")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("5pm", completed.params["time"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `valid alarm time completes when day is optional`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_alarm",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("time", "What time?"),
            ),
        )
        val result = manager.onUserReply(conversationOne, "7am")
        assertInstanceOf(SlotFillResult.Completed::class.java, result)
        val completed = result as SlotFillResult.Completed
        assertEquals("7am", completed.params["time"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `invalid timer value keeps pending so user can retry`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long?"),
            ),
        )
        // First attempt: invalid
        val first = manager.onUserReply(conversationOne, "donuts")
        assertInstanceOf(SlotFillResult.InvalidSlot::class.java, first)
        assertTrue(manager.hasPendingFor(conversationOne))

        // Second attempt: valid — should now complete
        val second = manager.onUserReply(conversationOne, "5 minutes")
        assertInstanceOf(SlotFillResult.Completed::class.java, second)
        val completed = second as SlotFillResult.Completed
        assertEquals("300", completed.params["duration_seconds"])
        assertFalse(manager.hasPending)
    }

    @Test
    fun `blank reply after invalid slot cancels still`() {
        manager.startSlotFill(
            conversationOne,
            PendingSlotRequest(
                intentName = "set_timer",
                existingParams = emptyMap(),
                missingSlot = SlotSpec("duration_seconds", "How long?"),
            ),
        )
        manager.onUserReply(conversationOne, "donuts")
        assertTrue(manager.hasPendingFor(conversationOne))

        // Blank reply should cancel
        val cancel = manager.onUserReply(conversationOne, "")
        assertInstanceOf(SlotFillResult.Cancelled::class.java, cancel)
        assertFalse(manager.hasPending)
    }
}
