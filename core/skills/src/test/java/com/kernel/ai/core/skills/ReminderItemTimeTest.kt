package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

/** #3035: whose time the time at the end of a reminder is. The routes are in the golden table (`item_time.*`). */
class ReminderItemTimeTest {

    private fun wholeItem(task: String) = ReminderItemTime.wholeItem("remind me to $task at 5:30", task)?.item

    @ParameterizedTest
    @ValueSource(
        strings = [
            "tell mum the bus leaves", "tell the kids dinner is", "tell mum dinner's", "text sam that the game starts", "tell mum I'll be home",
            "let dad know we're leaving", "ring mum before the shops close", "take a coat because it rains",
            "wait until mum gets home",
        ],
    )
    fun `the time of a statement or a clause stays in the item`(task: String) = assertEquals("$task at 5:30", wholeItem(task))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "feed the cat", "tell mum to leave", "tell the kids to go to bed", "tell mum about the party", "text mum sam's number",
            "let the dog out", "call mum when I get home", "ring sam after the movie finishes", "let mum know", "go to mum's", "make sure the door is locked", "ring dad after dinner",
            "ring dad after the open home", "leave before the start", "text the group before the start", "get the kids after school pickup",
        ],
    )
    fun `any other item leaves the time to the reminder`(task: String) = assertNull(wholeItem(task))

    @Test
    fun `long input stays fast`() {
        val items = listOf("before the ", "tell mum that ", "mum's ", "when a", "leaves ").map { it.repeat(5_000).trim() }
        assertTimeoutPreemptively(Duration.ofSeconds(2)) { items.forEach { wholeItem(it) } }
    }
}
