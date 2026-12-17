package com.kernel.ai.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isToggleable
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose test for the lock-screen opt-in row (#2673). It renders the stateless row, so no Hilt graph is needed.
 *
 * Run: `./gradlew :feature:settings:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.kernel.ai.feature.settings.LockedActionSettingsRowTest`
 * (not run by CI, which only runs unit tests.)
 */
class LockedActionSettingsRowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setRow(enabled: Boolean, locked: Boolean = false, explain: Boolean = false, onOn: () -> Unit = {}, onOff: () -> Unit = {}) {
        composeTestRule.setContent {
            LockedActionSettingsRow(
                enabled = enabled,
                isLocked = { locked },
                needsExplanation = { explain },
                onTurnOn = onOn,
                onTurnOff = onOff,
            )
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun rendersTheTitleOffSummaryAndSwitchOff() {
        setRow(enabled = false)

        composeTestRule.onNodeWithText("Let Jandal do things while your phone is locked").assertIsDisplayed()
        composeTestRule.onNodeWithText("Off. On a locked phone, Jandal sets timers and saves things, but does not make calls, send messages or delete anything, and does not read personal details.").assertIsDisplayed()
        composeTestRule.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun turningOnAfterTheExplanationCallsTurnOn() {
        var turnedOn = 0
        setRow(enabled = false, explain = true, onOn = { turnedOn++ })

        composeTestRule.onNode(isToggleable()).performClick()
        composeTestRule.onNodeWithText("Let Jandal act while your phone is locked?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Turn on").performClick()
        composeTestRule.waitForIdle()

        assert(turnedOn == 1) { "turnOn should run once after the explanation, was $turnedOn" }
    }

    @Test
    fun turningOnWhileLockedShowsTheUnlockMessageAndDoesNotTurnOn() {
        var turnedOn = 0
        setRow(enabled = false, locked = true, onOn = { turnedOn++ })

        composeTestRule.onNode(isToggleable()).performClick()
        composeTestRule.onNodeWithText("Unlock your phone to turn this on.").assertIsDisplayed()
        assert(turnedOn == 0) { "turnOn must not run while locked" }
    }

    @Test
    fun turningOffCallsTurnOff() {
        var turnedOff = 0
        setRow(enabled = true, onOff = { turnedOff++ })

        composeTestRule.onNode(isToggleable()).performClick()
        composeTestRule.waitForIdle()

        assert(turnedOff == 1) { "turnOff should run once, was $turnedOff" }
    }
}
