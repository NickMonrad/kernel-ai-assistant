package com.kernel.ai.feature.chat

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ToolCallInfo
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented UI tests for the think bubble in [MessageBubble].
 *
 * The thinking text is closed by default, also while the reply streams (#3256). Only the
 * "Thinking…" chip shows until the user taps it.
 */
class ChatScreenThinkBubbleTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(message: ChatMessage, showThinkingProcess: Boolean = true) {
        composeTestRule.setContent {
            androidx.compose.material3.MaterialTheme {
                MessageBubble(
                    message = message,
                    onCopy = {},
                    onReport = {},
                    showThinkingProcess = showThinkingProcess,
                )
            }
        }
    }

    @Test
    fun thinkBubbleVisible_whenThinkingTextPresent() {
        val message = ChatMessage(
            id = "1",
            role = ChatMessage.Role.ASSISTANT,
            content = "Hello",
            thinkingText = "Reasoning about the answer…",
        )
        setContent(message)

        composeTestRule.onNodeWithTag("think_bubble").assertIsDisplayed()
    }

    @Test
    fun thinkBubbleNotVisible_whenThinkingTextNull() {
        val message = ChatMessage(
            id = "2",
            role = ChatMessage.Role.ASSISTANT,
            content = "Hello",
            thinkingText = null,
        )
        setContent(message)

        composeTestRule.onNodeWithTag("think_bubble").assertDoesNotExist()
    }

    @Test
    fun thinkBubbleNotVisible_whenThinkingTextBlank() {
        val message = ChatMessage(
            id = "3",
            role = ChatMessage.Role.ASSISTANT,
            content = "Hello",
            thinkingText = "   ",
        )
        setContent(message)

        composeTestRule.onNodeWithTag("think_bubble").assertDoesNotExist()
    }
    @Test
    fun thinkBubbleVisible_whileStreamingBeforeThinkingTextArrives() {
        val message = ChatMessage(
            id = "streaming",
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            isStreaming = true,
        )
        setContent(message)

        composeTestRule.onNodeWithTag("think_bubble").assertIsDisplayed()
        composeTestRule.onNodeWithText("Thinking…").assertIsDisplayed()
        composeTestRule.onNodeWithTag("think_bubble_content").assertDoesNotExist()
    }


    @Test
    fun tapBubble_expandsContent() {
        val thinkText = "Step 1: parse the query"
        val message = ChatMessage(
            id = "4",
            role = ChatMessage.Role.ASSISTANT,
            content = "Result",
            thinkingText = thinkText,
        )
        setContent(message)

        // Initially content is collapsed
        composeTestRule.onNodeWithTag("think_bubble_content").assertDoesNotExist()

        // Tap the completed "Thinking" label to expand
        composeTestRule.onNodeWithText("Thinking").performClick()

        // Content should now be visible
        composeTestRule.onNodeWithTag("think_bubble_content").assertIsDisplayed()
    }

    @Test
    fun tapBubbleTwice_collapsesContent() {
        val thinkText = "Step 1: parse the query"
        val message = ChatMessage(
            id = "5",
            role = ChatMessage.Role.ASSISTANT,
            content = "Result",
            thinkingText = thinkText,
        )
        setContent(message)

        // Expand
        composeTestRule.onNodeWithText("Thinking").performClick()
        composeTestRule.onNodeWithTag("think_bubble_content").assertIsDisplayed()

        // Collapse
        composeTestRule.onNodeWithText("Thinking").performClick()
        composeTestRule.onNodeWithTag("think_bubble_content").assertDoesNotExist()
    }

    @Test
    fun thinkBubbleContent_matchesThinkingText() {
        val thinkText = "I should look up the weather API"
        val message = ChatMessage(
            id = "6",
            role = ChatMessage.Role.ASSISTANT,
            content = "The weather is sunny.",
            thinkingText = thinkText,
        )
        setContent(message)

        // Expand to reveal content
        composeTestRule.onNodeWithText("Thinking").performClick()

        composeTestRule.onNodeWithTag("think_bubble_content")
            .assertIsDisplayed()
            .assertTextEquals(thinkText)
    }

    @Test
    fun streamingThinkingText_isClosedByDefault() {
        val message = ChatMessage(
            id = "stream-closed",
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            thinkingText = "Weighing the options",
            isStreaming = true,
        )
        setContent(message)

        composeTestRule.onNodeWithText("Thinking…").assertIsDisplayed()
        composeTestRule.onNodeWithTag("think_bubble_content").assertDoesNotExist()
    }

    @Test
    fun tapWhileStreaming_opensThinkingText() {
        val thinkText = "Weighing the options"
        val message = ChatMessage(
            id = "stream-open",
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            thinkingText = thinkText,
            isStreaming = true,
        )
        setContent(message)

        composeTestRule.onNodeWithText("Thinking…").performClick()

        composeTestRule.onNodeWithTag("think_bubble_content")
            .assertIsDisplayed()
            .assertTextEquals(thinkText)
    }

    @Test
    fun tapWhileStreaming_thenTapAgain_closesThinkingText() {
        val message = ChatMessage(
            id = "stream-toggle",
            role = ChatMessage.Role.ASSISTANT,
            content = "",
            thinkingText = "Weighing the options",
            isStreaming = true,
        )
        setContent(message)

        composeTestRule.onNodeWithText("Thinking…").performClick()
        composeTestRule.onNodeWithTag("think_bubble_content").assertIsDisplayed()

        composeTestRule.onNodeWithText("Thinking…").performClick()
        composeTestRule.onNodeWithTag("think_bubble_content").assertDoesNotExist()
    }

    @Test
    fun openedThinkingText_staysOpenAfterStreamingEnds() {
        var message by mutableStateOf(
            ChatMessage(
                id = "stream-finish",
                role = ChatMessage.Role.ASSISTANT,
                content = "",
                thinkingText = "Weighing the options",
                isStreaming = true,
            )
        )
        composeTestRule.setContent {
            androidx.compose.material3.MaterialTheme {
                MessageBubble(
                    message = message,
                    onCopy = {},
                    onReport = {},
                    showThinkingProcess = true,
                )
            }
        }

        composeTestRule.onNodeWithText("Thinking…").performClick()
        composeTestRule.onNodeWithTag("think_bubble_content").assertIsDisplayed()

        message = message.copy(content = "The answer", isStreaming = false)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("think_bubble_content").assertIsDisplayed()
    }

    @Test
    fun tapOnOneStreamingMessage_doesNotOpenAnother() {
        val messages = listOf(
            ChatMessage(
                id = "first",
                role = ChatMessage.Role.ASSISTANT,
                content = "",
                thinkingText = "First thoughts",
                isStreaming = true,
            ),
            ChatMessage(
                id = "second",
                role = ChatMessage.Role.ASSISTANT,
                content = "",
                thinkingText = "Second thoughts",
                isStreaming = true,
            ),
        )
        composeTestRule.setContent {
            androidx.compose.material3.MaterialTheme {
                LazyColumn {
                    items(messages, key = { it.id }) { message ->
                        MessageBubble(
                            message = message,
                            onCopy = {},
                            onReport = {},
                            showThinkingProcess = true,
                        )
                    }
                }
            }
        }

        composeTestRule.onAllNodesWithTag("thinking_chip")[0].performClick()

        composeTestRule.onAllNodesWithTag("think_bubble_content").assertCountEquals(1)
        composeTestRule.onNodeWithText("First thoughts").assertIsDisplayed()
    }
}
