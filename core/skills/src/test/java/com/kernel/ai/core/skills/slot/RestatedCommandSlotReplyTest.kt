package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2585: a duration or time reply that restates the timer or alarm command fills the slot; other sentences do not. */
class RestatedCommandSlotReplyTest {

    @Test
    fun `duration reply restating set a time for five minutes is 300 seconds`() {
        assertEquals("300", normalizeSlotReply("set a time for five minutes", "duration_seconds"))
    }

    @Test
    fun `duration reply restating set a timer for 10 minutes is 600 seconds`() {
        assertEquals("600", normalizeSlotReply("set a timer for 10 minutes", "duration_seconds"))
    }

    @Test
    fun `duration reply restating timer for five minutes is 300 seconds`() {
        assertEquals("300", normalizeSlotReply("timer for five minutes", "duration_seconds"))
    }

    @Test
    fun `duration reply that is some other sentence is not parsed`() {
        assertEquals(
            "what is the weather like",
            normalizeSlotReply("what is the weather like", "duration_seconds"),
        )
    }

    @Test
    fun `time reply restating set an alarm for 6 is 6`() {
        assertEquals("6", normalizeSlotReply("set an alarm for 6", "time"))
    }
}
