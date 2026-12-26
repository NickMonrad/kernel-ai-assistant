package com.kernel.ai.feature.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/**
 * The Quick Action sheet: open or closed, and the text it opens with. Every way out clears that text, so a sentence that was
 * only half heard can't come back later and be sent by mistake (#3127).
 */
internal class QuickActionSheetState(
    isOpen: Boolean = false,
    text: String = "",
    fromExternalApp: Boolean = false,
    isHeard: Boolean = false,
) {
    var isOpen by mutableStateOf(isOpen)
        private set
    var text by mutableStateOf(text)
        private set
    var fromExternalApp by mutableStateOf(fromExternalApp)
        private set

    /** The text is what was heard before speech recognition failed. */
    var isHeard by mutableStateOf(isHeard)
        private set

    fun open() {
        isOpen = true
    }

    fun openWithDraft(draft: String, fromExternalApp: Boolean) = show(draft, fromExternalApp = fromExternalApp, isHeard = false)

    fun openWithHeardText(heard: String) = show(heard, fromExternalApp = false, isHeard = true)

    fun dismiss() {
        isOpen = false
        text = ""
        fromExternalApp = false
        isHeard = false
    }

    fun submit(run: () -> Unit) {
        dismiss()
        run()
    }

    fun useMicrophone(startCapture: () -> Unit) {
        dismiss()
        startCapture()
    }

    private fun show(text: String, fromExternalApp: Boolean, isHeard: Boolean) {
        this.text = text
        this.fromExternalApp = fromExternalApp
        this.isHeard = isHeard
        isOpen = true
    }

    companion object {
        val Saver: Saver<QuickActionSheetState, Any> = listSaver(
            save = { listOf(it.isOpen, it.text, it.fromExternalApp, it.isHeard) },
            restore = { QuickActionSheetState(it[0] as Boolean, it[1] as String, it[2] as Boolean, it[3] as Boolean) },
        )
    }
}
