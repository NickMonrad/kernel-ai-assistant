package com.kernel.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * #2959: a chat question sent from outside the app is a delivery with its own serial. The same
 * text sent again is a new delivery and must open a chat; a delivery already handled (rotation,
 * process restore, going back, theme change) must not open a chat again.
 */
class ExternalChatRequestTest {

    @Test
    fun `same text delivered twice, second is handled after the first`() {
        val first = ExternalChatRequest("what is the capital of france", serial = 1)
        val second = ExternalChatRequest("what is the capital of france", serial = 2)

        assertEquals(first, first.takeUnhandled(handledSerial = 0))
        assertEquals(second, second.takeUnhandled(handledSerial = 1))
    }

    @Test
    fun `a delivery already handled is not handled again`() {
        val handled = ExternalChatRequest("what is the capital of france", serial = 2)

        assertNull(handled.takeUnhandled(handledSerial = 2))
        assertNull(handled.takeUnhandled(handledSerial = 3))
    }

    @Test
    fun `different text is handled as before`() {
        val next = ExternalChatRequest("what time is it", serial = 3)

        assertEquals(next, next.takeUnhandled(handledSerial = 2))
    }

    @Test
    fun `no delivery or blank text opens nothing`() {
        val none: ExternalChatRequest? = null

        assertNull(none.takeUnhandled(handledSerial = 0))
        assertNull(ExternalChatRequest("   ", serial = 1).takeUnhandled(handledSerial = 0))
    }
}
