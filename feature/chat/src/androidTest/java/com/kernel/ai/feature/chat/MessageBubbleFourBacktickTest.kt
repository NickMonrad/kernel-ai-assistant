package com.kernel.ai.feature.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.kernel.ai.feature.chat.model.ChatMessage
import org.junit.Rule
import org.junit.Test

/**
 * Bubble-level check for #2322: a routing block inside a four-backtick line is prose, so it is stripped before
 * the bubble renders, as the renderer treats the line. Compose UI tests do not run on the S23U (InputManager
 * NoSuchMethodException), so this file is compiled in CI and run only on an emulator.
 */
class MessageBubbleFourBacktickTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(content: String) {
        composeTestRule.setContent {
            androidx.compose.material3.MaterialTheme {
                MessageBubble(
                    message = ChatMessage(
                        id = "four-backtick",
                        role = ChatMessage.Role.ASSISTANT,
                        content = content,
                    ),
                    onCopy = {},
                    onReport = {},
                    showThinkingProcess = true,
                )
            }
        }
    }

    @Test
    fun routingBlockInsideFourBacktickLine_isNotShownInBubble() {
        setContent("````\n<think>secret plan</think>\n````\nDone")

        composeTestRule.onNodeWithText("Done", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("secret plan", substring = true, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun unclosedFenceClosedByFourBackticks_hidesRoutingBlockAfterIt() {
        setContent("```\nfoo\n````\n<think>secret</think>Done")

        composeTestRule.onNodeWithText("Done", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("secret", substring = true, useUnmergedTree = true)
            .assertDoesNotExist()
    }
}
