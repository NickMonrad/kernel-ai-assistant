package com.kernel.ai.feature.chat

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.kernel.ai.feature.chat.model.ChatMessage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Chats welcome card that opens the intro chat (#2530). */
class AboutYouCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun introduceButtonIsEnabledOnceTheModelIsReady() {
        composeRule.setContent {
            AboutYouCard(prompt = AboutYouPromptState(modelReady = true), onIntroduce = {}, onDismiss = {})
        }

        composeRule.onNodeWithTag("about_you_introduce").assertIsEnabled()
        composeRule.onAllNodesWithTag("about_you_not_ready").assertCountEquals(0)
    }

    @Test
    fun introduceButtonIsDisabledWithAReasonBeforeTheModelIsReady() {
        composeRule.setContent {
            AboutYouCard(prompt = AboutYouPromptState(modelReady = false), onIntroduce = {}, onDismiss = {})
        }

        composeRule.onNodeWithTag("about_you_introduce").assertIsNotEnabled()
        composeRule.onNodeWithTag("about_you_not_ready").assertIsDisplayed()
    }

    @Test
    fun aDoubleTapOnIntroduceOpensOnlyOneChat() {
        var introduced = 0
        composeRule.setContent {
            AboutYouCard(prompt = AboutYouPromptState(modelReady = true), onIntroduce = { introduced++ }, onDismiss = {})
        }

        composeRule.onNodeWithTag("about_you_introduce").performClick()
        composeRule.onNodeWithTag("about_you_introduce").performClick()

        assertTrue(introduced == 1)
    }

    @Test
    fun introduceAndNotNowReportTheirTaps() {
        var introduced = 0
        var dismissed = 0
        composeRule.setContent {
            AboutYouCard(
                prompt = AboutYouPromptState(modelReady = true),
                onIntroduce = { introduced++ },
                onDismiss = { dismissed++ },
            )
        }

        composeRule.onNodeWithTag("about_you_introduce").performClick()
        composeRule.onNodeWithTag("about_you_dismiss").performClick()

        assertTrue(introduced == 1 && dismissed == 1)
    }
}

/** The "View profile" action under the intro chat's saved confirmation (#2530). */
class IntroConfirmationActionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun savedConfirmationShowsViewProfileAndTappingItOpensTheProfile() {
        var opened = 0
        composeRule.setContent {
            MessageBubble(
                message = ChatMessage(
                    id = "confirm",
                    role = ChatMessage.Role.ASSISTANT,
                    content = "Thanks, Test User — I've saved that to your profile.",
                    profileAction = true,
                ),
                onCopy = {},
                onReport = {},
                onOpenUserProfile = { opened++ },
            )
        }

        composeRule.onNodeWithTag("intro_view_profile").assertIsDisplayed().performClick()

        assertTrue(opened == 1)
    }

    @Test
    fun ordinaryReplyHasNoViewProfileAction() {
        composeRule.setContent {
            MessageBubble(
                message = ChatMessage(id = "plain", role = ChatMessage.Role.ASSISTANT, content = "Hello."),
                onCopy = {},
                onReport = {},
            )
        }

        composeRule.onAllNodesWithTag("intro_view_profile").assertCountEquals(0)
        composeRule.onAllNodesWithTag("undo_forget").assertCountEquals(0)
        composeRule.onAllNodesWithTag("delete_forgotten").assertCountEquals(0)
    }

    @Test
    fun theReplyToAForgetHasAnUndoButtonAndADeleteButton() {
        var undone = 0
        var deleted = 0
        composeRule.setContent {
            MessageBubble(
                message = ChatMessage(id = "forgot", role = ChatMessage.Role.ASSISTANT, content = "Forgotten: \"Biscuit\"."),
                onCopy = {},
                onReport = {},
                onUndoForget = { undone++ },
                onDeleteForgotten = { deleted++ },
            )
        }

        composeRule.onNodeWithTag("undo_forget").assertIsDisplayed().performClick()

        assertTrue(undone == 1 && deleted == 0)

        composeRule.onNodeWithTag("delete_forgotten").assertIsDisplayed().performClick()

        assertTrue(undone == 1 && deleted == 1)
    }
}
