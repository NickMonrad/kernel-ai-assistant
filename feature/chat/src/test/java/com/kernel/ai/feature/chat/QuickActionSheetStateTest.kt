package com.kernel.ai.feature.chat

import androidx.compose.runtime.saveable.SaverScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3127: a half-heard sentence or a draft is gone once the sheet closes, whichever way it closes. */
class QuickActionSheetStateTest {

    private val sheet = QuickActionSheetState()

    private fun assertShows(text: String, fromExternalApp: Boolean = false, isHeard: Boolean = false) {
        assertTrue(sheet.isOpen)
        assertEquals(Triple(text, fromExternalApp, isHeard), Triple(sheet.text, sheet.fromExternalApp, sheet.isHeard))
    }

    private fun assertOpensEmptyAgain() {
        assertFalse(sheet.isOpen)
        sheet.open()
        assertShows("")
    }

    @Test
    fun `it opens empty, with a draft or with heard words`() {
        sheet.open()
        assertShows("")
        sheet.openWithDraft("set a timer", fromExternalApp = true)
        assertShows("set a timer", fromExternalApp = true)
        sheet.openWithHeardText("remind me to")
        assertShows("remind me to", isHeard = true)
        sheet.openWithDraft("add milk", fromExternalApp = false)
        assertShows("add milk")
    }

    @Test
    fun `opening it again while a draft waits keeps the draft`() {
        sheet.openWithDraft("add milk", fromExternalApp = false)
        sheet.open()
        assertShows("add milk")
    }

    @Test
    fun `dismiss clears the heard words`() {
        sheet.openWithHeardText("remind me to")
        sheet.dismiss()
        assertOpensEmptyAgain()
    }

    @Test
    fun `submit runs once and clears the heard words`() {
        var runs = 0
        sheet.openWithHeardText("remind me to")
        sheet.submit { runs++ }
        assertEquals(1, runs)
        assertOpensEmptyAgain()
    }

    @Test
    fun `the microphone starts once and clears the heard words`() {
        var starts = 0
        sheet.openWithHeardText("remind me to")
        sheet.useMicrophone { starts++ }
        assertEquals(1, starts)
        assertOpensEmptyAgain()
    }

    @Test
    fun `the microphone clears an external draft too`() {
        sheet.openWithDraft("set a timer", fromExternalApp = true)
        sheet.useMicrophone {}
        assertOpensEmptyAgain()
    }

    @Test
    fun `it is saved and restored as it was`() {
        sheet.openWithHeardText("remind me to")
        val saved = with(QuickActionSheetState.Saver) { SaverScope { true }.save(sheet) }!!
        val restored = QuickActionSheetState.Saver.restore(saved)!!
        assertEquals(listOf(true, "remind me to", false, true), listOf(restored.isOpen, restored.text, restored.fromExternalApp, restored.isHeard))
    }
}
