package com.kernel.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * #2959: the same chat question sent from outside the app twice must be two deliveries, so the
 * nav host's effect (keyed on the request) runs again for the second one.
 */
class ExternalChatRequestTest {

    @Test
    fun `same text sent again is a different request`() {
        val first = null.next("what is the capital of france")
        val second = first.next("what is the capital of france")

        assertNotEquals(first, second)
        assertEquals("what is the capital of france", second.query)
    }

    @Test
    fun `each delivery gets a serial one above the last`() {
        val first = null.next("what time is it")
        val second = first.next("what time is it")
        val third = second.next("what is the capital of france")

        assertEquals(1, first.serial)
        assertEquals(2, second.serial)
        assertEquals(3, third.serial)
    }
}
