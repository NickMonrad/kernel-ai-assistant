package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.rag.clipAtBoundary
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClipAtBoundaryTest {

    @Test
    fun `a short first sentence does not cut off a long second one`() {
        val content = "Ok. My door code is 48213977 " + "and more words to fill the line ".repeat(30)
        for (max in 40..300) {
            val out = clipAtBoundary(content, max)
            assertTrue(out.length <= max, "too long at $max: $out")
            assertTrue(out.startsWith("Ok. My door code is 48213977"), "start lost at $max: $out")
            assertFalse(out.startsWith("Ok.…"), "cut at the short sentence at $max: $out")
        }
    }

    @Test
    fun `a value is never cut in half`() {
        val content = "Lead text " + "x ".repeat(5) + "code 48213977 and then more text here ".repeat(10)
        for (max in 20..300) {
            val out = clipAtBoundary(content, max)
            assertTrue(out.length <= max, "too long at $max: $out")
            if (out.contains("48213977").not() && out.contains("4821")) error("value cut at $max: $out")
            if (out.contains("4821") && !out.contains("48213977")) error("value cut at $max: $out")
        }
    }
}
