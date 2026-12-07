package com.kernel.ai.feature.settings

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareProfile
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.hardware.recommendedMaxTokensFor
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ModelSettingsScreenDraftComposeTest {
    @get:Rule val rule = createComposeRule()

    private val saved = mutableListOf<ModelSettingsEntity>()
    @Volatile private var resetCompleted = false

    private fun entity(modelId: String, ctx: Int) =
        ModelSettingsEntity(modelId = modelId, contextWindowSize = ctx, temperature = 1.0f, topP = 0.95f, topK = 64)

    /** resetMode: "immediate" (no suspension), "yield" (one main-looper hop), "delay" (completes after a frame). */
    private fun setUp(resetMode: String): ModelSettingsViewModel {
        val repo = mockk<ModelSettingsRepository>(relaxed = true)
        coEvery { repo.getSettings(any()) } answers { entity(firstArg(), 7000) }
        coEvery { repo.resetToDefaults(any()) } coAnswers {
            when (resetMode) {
                "yield" -> yield()
                "delay" -> delay(100)
            }
            resetCompleted = true
            entity(firstArg(), 7000)
        }
        // Throw so saveSettings never reaches restartApp (exitProcess) in the test JVM.
        coEvery { repo.saveSettings(any()) } answers { val e = firstArg<ModelSettingsEntity>(); saved += e; if (e.modelId == ModelSettingsViewModel.MODEL_ID_E4B) error("no restart in test") }
        val dm = mockk<ModelDownloadManager>(relaxed = true)
        every { dm.downloadStates } returns MutableStateFlow(emptyMap())
        every { dm.downloadSources } returns MutableStateFlow(emptyMap())
        val detector = mockk<HardwareProfileDetector> {
            every { profile } returns HardwareProfile(
                tier = HardwareTier.FLAGSHIP,
                totalRamBytes = 12L * 1024 * 1024 * 1024,
                socManufacturer = "",
                socModel = "",
                recommendedBackend = BackendType.GPU,
                recommendedMaxTokens = recommendedMaxTokensFor(HardwareTier.FLAGSHIP),
            )
        }
        val vm = ModelSettingsViewModel(dm, repo, detector)
        rule.setContent { ModelSettingsScreen(onBack = {}, viewModel = vm) }
        rule.waitForIdle()
        return vm
    }

    private fun e4bContextBox(): SemanticsNodeInteraction = rule.onAllNodes(hasSetTextAction())[4]
    private fun boxText(): String =
        e4bContextBox().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun sliderValue(): Float =
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[4]
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
    private fun ModelSettingsViewModel.e4bCtx() = uiState.value.e4bSettings!!.contextWindowSize

    private fun resetAfterPartialEntry(mode: String): Triple<Int, String, Float> {
        val vm = setUp(mode)
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("4")
        rule.waitForIdle()
        assertEquals("partial entry keeps the edit-start draft", 7000, vm.e4bCtx())
        rule.onAllNodesWithText("Reset to defaults")[1].performScrollTo().performClick()
        rule.waitForIdle()
        rule.waitUntil(timeoutMillis = 5_000) { resetCompleted }
        rule.waitForIdle()
        return Triple(vm.e4bCtx(), boxText(), sliderValue())
    }

    @Test fun reset_after_partial_entry_immediate_repo() {
        assertEquals(Triple(7000, "7000", 7000f), resetAfterPartialEntry("immediate"))
    }

    @Test fun reset_after_partial_entry_yield_repo() {
        assertEquals(Triple(7000, "7000", 7000f), resetAfterPartialEntry("yield"))
    }

    @Test fun reset_after_partial_entry_slow_repo() {
        assertEquals(Triple(7000, "7000", 7000f), resetAfterPartialEntry("delay"))
    }

    @Test fun typing_99999_keeps_text_and_drafts_max() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        for (t in listOf("9", "99", "999", "9999", "99999")) e4bContextBox().performTextReplacement(t)
        rule.waitForIdle()
        assertEquals(32000, vm.e4bCtx())
        assertEquals("99999", boxText())
        assertEquals(32000f, sliderValue())
    }

    @Test fun save_while_focused_persists_live_draft() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("99999")
        rule.waitForIdle()
        rule.onAllNodesWithText("Save & Restart App")[0].performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(32000, saved.single { it.modelId == ModelSettingsViewModel.MODEL_ID_E4B }.contextWindowSize)
        assertEquals("99999", boxText())
    }

    @Test fun done_commits_and_reformats() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("4100")
        e4bContextBox().performImeAction()
        rule.waitForIdle()
        assertEquals(4000, vm.e4bCtx())
        assertEquals("4000", boxText())
    }

    @Test fun external_cancel_while_unfocused_resyncs_box() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("5000")
        e4bContextBox().performImeAction()
        rule.waitForIdle()
        assertEquals("5000", boxText())
        rule.runOnUiThread { vm.cancelChanges() }
        rule.waitForIdle()
        assertEquals("7000", boxText())
    }

    private fun e4bSlider() = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[4]

    @Test fun round1_m1_sequence_done_slider_reset_stays_in_sync() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("7000")
        e4bContextBox().performImeAction()
        e4bSlider().performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(12000f) }
        rule.waitForIdle()
        assertEquals(12000, vm.e4bCtx())
        rule.onAllNodesWithText("Reset to defaults")[1].performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(Triple(7000, "7000", 7000f), Triple(vm.e4bCtx(), boxText(), sliderValue()))
    }

    @Test fun slider_change_while_box_focused_then_done() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("1")
        e4bSlider().performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(20000f) }
        rule.waitForIdle()
        assertEquals("20000", boxText())
        assertEquals(20000, vm.e4bCtx())
        e4bContextBox().performImeAction()
        rule.waitForIdle()
        assertEquals(Triple(20000, "20000", 20000f), Triple(vm.e4bCtx(), boxText(), sliderValue()))
    }

    @Test fun blank_then_back_and_save_keeps_edit_start() {
        val vm = setUp("immediate")
        e4bContextBox().performScrollTo().performClick()
        e4bContextBox().performTextReplacement("")
        rule.waitForIdle()
        assertEquals(7000, vm.e4bCtx())
        assertEquals(false, vm.uiState.value.hasUnsavedChanges)
    }
}
