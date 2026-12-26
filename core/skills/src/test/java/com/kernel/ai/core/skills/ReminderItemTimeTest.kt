package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import java.time.Duration
import java.time.LocalDateTime

/** #3035: whose time the time at the end of a reminder is. The routes are in the golden table (`item_time.*`). */
class ReminderItemTimeTest {

    private fun wholeItem(task: String) = ReminderItemTime.wholeItem("remind me to $task at 5:30", task)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "tell mum the bus leaves", "tell the kids dinner is", "tell mum dinner's", "text sam that the game starts", "tell mum I'll be home",
            "let dad know we're leaving", "ring mum before the shops close", "take a coat because it rains",
            "wait until mum gets home", "tell mum the party is on", "ring the bank before it closes", "text sam I'll be there",
        ],
    )
    fun `the time of a statement or a clause stays in the item`(task: String) = assertEquals("$task at 5:30", wholeItem(task))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "feed the cat", "tell mum to leave", "tell the kids to go to bed", "tell mum about the party", "text mum sam's number",
            "let the dog out", "text nan I love you", "tell mum tea is ready", "text my boss I'm sick", "tell dad I'll be late",
            "call the vet because the cat is sick", "text mum when I get home", "tell mum where we meet", "call mum when I get home", "ring sam after the movie finishes", "let mum know", "go to mum's", "make sure the door is locked", "ring nana after dinner",
            "ring dad after the open home", "leave before the start", "text the group before the start", "get the kids after school pickup",
        ],
    )
    fun `any other item leaves the time to the reminder`(task: String) = assertNull(wholeItem(task))

    @ParameterizedTest
    @CsvSource(
        "remind me to ring the bank before it shuts at 4:30 tomorrow, tomorrow",
        "remind me to tell mum the bus leaves at 4:30 on friday, friday",
        "remind me friday to call mum before the shop shuts at 4:30, friday",
        "remind me to call mum before the shop shuts at 4:30,",
    )
    fun `the answer is set for the day that was said`(text: String, day: String?) {
        val now = LocalDateTime.parse("2026-12-14T09:00:00")
        val ask = QuickIntentRouter(clock = { now }).route(text) as RouteResult.NeedsSlot
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest(ask.intent.intentName, ask.intent.params, ask.missingSlot))
        val done = manager.onUserReply("c", "2pm", now = now) as SlotFillResult.Completed
        assertEquals("14:00" to day, done.params["time"] to done.params["day"])
        assertEquals(text.removePrefix("remind me ").removePrefix("friday ").removePrefix("to "), done.params["item"])
    }

    @Test
    fun `long input stays fast`() {
        val items = listOf("before the ", "tell mum that ", "mum's ", "when a", "leaves ", "before it's ", "before a b ").map { it.repeat(5_000).trim() }
        assertTimeoutPreemptively(Duration.ofSeconds(2)) { items.forEach { wholeItem(it) } }
    }
}
