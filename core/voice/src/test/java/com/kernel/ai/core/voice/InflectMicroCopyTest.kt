package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.kokoro.KOKORO_SELECT_MAX_MEDIAN_RTF
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InflectMicroCopyTest {

    @Test
    fun `no chat model message names Inflect Micro and not Kokoro`() {
        assertTrue(INFLECT_NO_CHAT_MODEL_MESSAGE.contains("Inflect Micro"))
        assertFalse(INFLECT_NO_CHAT_MODEL_MESSAGE.contains("Kokoro"))
    }

    @Test
    fun `inflect select limit matches Kokoro's limit`() {
        assertEquals(KOKORO_SELECT_MAX_MEDIAN_RTF, INFLECT_SELECT_MAX_MEDIAN_RTF, 0.0)
    }
}
