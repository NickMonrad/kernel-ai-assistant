package com.kernel.ai.feature.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** #3264: the composer of a chat that is already open while its model loads again. */
class ChatModelReloadTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val reloading = mutableStateOf(true)
    private val text = mutableStateOf("")
    private val voiceInputLevel = mutableFloatStateOf(0f)
    private val calls = mutableListOf<String>()

    private fun show() = composeTestRule.setContent {
        MaterialTheme {
            Column {
                if (reloading.value) ModelReloadingNotice()
                InputBar(
                    text = text.value,
                    textRevision = 0L,
                    replacementText = "",
                    isGenerating = false,
                    isReloadingModel = reloading.value,
                    voiceCaptureState = ChatViewModel.VoiceCaptureState.Idle,
                    voicePlaybackState = ChatViewModel.VoicePlaybackState.Idle,
                    voiceMode = null,
                    voiceInputLevel = voiceInputLevel,
                    micHintVisible = false,
                    mealPlannerActivity = null,
                    onTextChanged = { text.value = it },
                    onSmartReplySelected = {},
                    onSend = { calls += "send" },
                    onSendWhileGenerating = { calls += "generating" },
                    onSendWhileReloading = { calls += "reloading" },
                    onCancel = {},
                    onStartVoiceInput = {},
                    onStartBackAndForthVoiceInput = {},
                    onStopVoiceInput = {},
                    onStopVoiceOutput = {},
                    showAttachmentPicker = false,
                    onShowAttachmentPickerChange = {},
                )
            }
        }
    }

    private val saysWhy = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Waiting for the model to load")

    @Test
    fun sendWaitsWithAReasonAndTheDraftStays() {
        show()
        composeTestRule.onNodeWithText("Loading the model. You can read and type while you wait.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_voice_start").assertIsNotEnabled().assert(saysWhy)
        composeTestRule.onNodeWithTag("chat_voice_start_loop").assertIsNotEnabled().assert(saysWhy)

        composeTestRule.onNode(hasSetTextAction()).performTextInput("my draft")
        composeTestRule.onNodeWithTag("chat_send").assertIsNotEnabled().assert(saysWhy)
        composeTestRule.onNode(hasSetTextAction()).performImeAction()
        composeTestRule.runOnIdle { assertEquals(listOf("reloading"), calls) }

        composeTestRule.runOnIdle { reloading.value = false }
        composeTestRule.onNodeWithTag("chat_model_reloading").assertDoesNotExist()
        composeTestRule.onNodeWithText("my draft").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_send").assertIsEnabled().performClick()
        composeTestRule.runOnIdle { assertEquals(listOf("reloading", "send"), calls) }
    }
}
