package com.kernel.ai.feature.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ActionsSlotFillBottomSheetTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `advancing to the next slot recreates the bottom sheet state`() {
        val pendingSlot: MutableState<ActionsViewModel.PendingSlotState?> = mutableStateOf(contactSlot())
        setContent(pendingSlot)

        composeTestRule.onNodeWithText("Who would you like to email?").assertIsDisplayed()
        composeTestRule.onNodeWithTag(SLOT_INPUT).performTextInput("Nick")
        composeTestRule.onNodeWithTag(SLOT_SUBMIT).performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodesWithText("What's the subject of your email to Nick?")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithText("What's the subject of your email to Nick?").assertIsDisplayed()
    }

    // #2413: Quick Actions reminder time. Each miss re-asks with the same "Sorry…" prompt, so the second re-ask
    // repeats the first one. The sheet must still clear its field, accept Enter or Send, and close on the third miss.
    @Test
    fun `a re-ask that repeats the prompt clears the field and the third miss closes the sheet`() {
        val pendingSlot: MutableState<ActionsViewModel.PendingSlotState?> =
            mutableStateOf(timeSlot(misses = 0, primeId = 1L, prompt = TIME_PROMPT))
        val ranAsTurn = mutableStateOf<String?>(null)
        setTimeContent(pendingSlot, ranAsTurn)

        composeTestRule.onNodeWithText(TIME_PROMPT).assertIsDisplayed()

        // Miss 1: the prompt changes to the re-ask.
        composeTestRule.onNodeWithTag(SLOT_INPUT).performTextInput("Tell me a joke.")
        composeTestRule.onNodeWithTag(SLOT_SUBMIT).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) { pendingSlot.value?.primeId == 2L }
        composeTestRule.onNodeWithText(REASK_PROMPT).assertIsDisplayed()
        assertFieldEmpty()

        // Miss 2: same prompt as miss 1. Enter (IME Done) submits, so the field is used without Send.
        composeTestRule.onNodeWithTag(SLOT_INPUT).performTextInput("Banana.")
        composeTestRule.onNodeWithTag(SLOT_INPUT).performImeAction()
        composeTestRule.waitUntil(timeoutMillis = 5_000) { pendingSlot.value?.primeId == 3L }
        composeTestRule.onNodeWithText(REASK_PROMPT).assertIsDisplayed()
        assertFieldEmpty()

        // Miss 3: the slot ends, the sheet closes and the text runs as a normal turn.
        composeTestRule.onNodeWithTag(SLOT_INPUT).performTextInput("What is the capital of France.")
        composeTestRule.onNodeWithTag(SLOT_SUBMIT).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) { ranAsTurn.value != null }
        assertEquals("What is the capital of France.", ranAsTurn.value)
        composeTestRule.onNodeWithTag(SLOT_INPUT).assertDoesNotExist()
    }

    // L5: a silent re-ask is the same question with a new prime. The half-typed draft must survive it.
    @Test
    fun `a silence re-ask keeps the half-typed draft of the same question`() {
        val pendingSlot: MutableState<ActionsViewModel.PendingSlotState?> =
            mutableStateOf(timeSlot(misses = 0, primeId = 1L, prompt = TIME_PROMPT))
        setTimeContent(pendingSlot, mutableStateOf<String?>(null))

        composeTestRule.onNodeWithTag(SLOT_INPUT).performTextInput("half")
        pendingSlot.value = timeSlot(misses = 1, primeId = 2L, prompt = REASK_PROMPT).copy(questionId = 1L)

        composeTestRule.onNodeWithText(REASK_PROMPT).assertIsDisplayed()
        composeTestRule.onNodeWithTag(SLOT_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("half")),
        )
    }

    // #2413 review: a draft saved before process death must not reappear in a different question after restore.
    @Test
    fun `a draft restored after process death does not show in a new question`() {
        val pendingSlot: MutableState<ActionsViewModel.PendingSlotState?> =
            mutableStateOf(timeSlot(misses = 0, primeId = 1L, prompt = TIME_PROMPT))
        val restorer = StateRestorationTester(composeTestRule)
        // Process death tears the sheet down with its draft saved. The restored screen then opens another question
        // at the same prime, the case a draft restored under the prime alone would reach.
        restorer.setContent {
            SlotSheetHost(pendingSlot, onTornDown = {
                pendingSlot.value = timeSlot(misses = 0, primeId = 1L, prompt = NEW_QUESTION_PROMPT)
                    .copy(questionId = 2L)
            })
        }

        composeTestRule.onNodeWithTag(SLOT_INPUT).performTextInput("half")
        restorer.emulateSavedInstanceStateRestore()

        composeTestRule.onNodeWithText(NEW_QUESTION_PROMPT).assertIsDisplayed()
        assertFieldEmpty()
    }

    private fun assertFieldEmpty() {
        composeTestRule.onNodeWithTag(SLOT_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")),
        )
    }

    /** Mirrors the ViewModel contract for a non-answer: each miss re-asks with a new prime, the third ends the slot. */
    private fun setTimeContent(
        pendingSlot: MutableState<ActionsViewModel.PendingSlotState?>,
        ranAsTurn: MutableState<String?>,
    ) {
        composeTestRule.setContent {
            MaterialTheme {
                pendingSlot.value?.let { slot ->
                    PendingSlotBottomSheet(
                        slot = slot,
                        uiState = ActionsViewModel.UiState.Idle,
                        voiceCaptureState = ActionsViewModel.VoiceCaptureState.Idle,
                        onDismiss = { pendingSlot.value = null },
                        onSubmit = onSubmit@{ reply ->
                            val current = pendingSlot.value ?: return@onSubmit
                            if (current.request.misses >= 2) {
                                pendingSlot.value = null
                                ranAsTurn.value = reply
                            } else {
                                pendingSlot.value = timeSlot(
                                    misses = current.request.misses + 1,
                                    primeId = current.primeId + 1,
                                    prompt = REASK_PROMPT,
                                )
                            }
                        },
                        onVoiceReply = {},
                        onStopVoiceReply = {},
                    )
                }
            }
        }
    }

    private fun setContent(pendingSlot: MutableState<ActionsViewModel.PendingSlotState?>) {
        composeTestRule.setContent {
            MaterialTheme {
                pendingSlot.value?.let { slot ->
                    PendingSlotBottomSheet(
                        slot = slot,
                        uiState = ActionsViewModel.UiState.Idle,
                        voiceCaptureState = ActionsViewModel.VoiceCaptureState.Idle,
                        onDismiss = { pendingSlot.value = null },
                        onSubmit = onSubmit@{ reply ->
                            val current = pendingSlot.value ?: return@onSubmit
                            pendingSlot.value = when (current.request.missingSlot.name) {
                                "contact" -> subjectSlot(reply, current.primeId + 1)
                                "subject" -> bodySlot(current.request.existingParams + ("subject" to reply), current.primeId + 1)
                                else -> null
                            }
                        },
                        onVoiceReply = {},
                        onStopVoiceReply = {},
                    )
                }
            }
        }
    }

    private fun contactSlot() = ActionsViewModel.PendingSlotState(
        request = PendingSlotRequest(
            intentName = "send_email",
            existingParams = emptyMap(),
            missingSlot = SlotSpec(
                name = "contact",
                promptTemplate = "Who would you like to email?",
            ),
        ),
        originalQuery = "email my wife",
        inputMode = InputMode.Text,
        primeId = 1L,
        questionId = 1L,
    )

    private fun subjectSlot(contact: String, primeId: Long) = ActionsViewModel.PendingSlotState(
        request = PendingSlotRequest(
            intentName = "send_email",
            existingParams = mapOf("contact" to contact),
            missingSlot = SlotSpec(
                name = "subject",
                promptTemplate = "What's the subject of your email to {contact}?",
            ),
        ),
        originalQuery = "email my wife",
        inputMode = InputMode.Text,
        primeId = primeId,
        questionId = primeId,
    )

    private fun bodySlot(params: Map<String, String>, primeId: Long) = ActionsViewModel.PendingSlotState(
        request = PendingSlotRequest(
            intentName = "send_email",
            existingParams = params,
            missingSlot = SlotSpec(
                name = "body",
                promptTemplate = "What would you like the email to say?",
            ),
        ),
        originalQuery = "email my wife",
        inputMode = InputMode.Text,
        primeId = primeId,
        questionId = primeId,
    )

    private fun timeSlot(misses: Int, primeId: Long, prompt: String) = ActionsViewModel.PendingSlotState(
        request = PendingSlotRequest(
            intentName = "add_reminder",
            existingParams = mapOf("item" to "call the plumber", "day" to "tomorrow"),
            missingSlot = SlotSpec(
                name = "time",
                promptTemplate = prompt,
            ),
            misses = misses,
        ),
        originalQuery = "Remind me to call the plumber tomorrow",
        inputMode = InputMode.Text,
        primeId = primeId,
        questionId = primeId,
    )

    @Composable
    private fun SlotSheetHost(
        pendingSlot: MutableState<ActionsViewModel.PendingSlotState?>,
        onTornDown: () -> Unit,
    ) {
        DisposableEffect(Unit) { onDispose(onTornDown) }
        MaterialTheme {
            pendingSlot.value?.let { slot ->
                PendingSlotBottomSheet(
                    slot = slot,
                    uiState = ActionsViewModel.UiState.Idle,
                    voiceCaptureState = ActionsViewModel.VoiceCaptureState.Idle,
                    onDismiss = { pendingSlot.value = null },
                    onSubmit = {},
                    onVoiceReply = {},
                    onStopVoiceReply = {},
                )
            }
        }
    }

    private companion object {
        const val SLOT_INPUT = "slot_reply_input"
        const val SLOT_SUBMIT = "slot_reply_submit_button"
        const val TIME_PROMPT = "What time should I remind you to call the plumber?"
        const val REASK_PROMPT = "Sorry, I didn't understand that time. What time should I remind you?"
        const val NEW_QUESTION_PROMPT = "What time should I remind you about the dentist?"
    }
}
