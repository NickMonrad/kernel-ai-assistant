package com.kernel.ai.feature.settings

import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.kernel.ai.core.memory.entity.ListItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Captures the quick-entry states as PNGs for PR evidence. Runs only when the instrument argument
 * `quickEntryScreenshotDir` is set (a subdirectory name under the test package's external files dir),
 * so the normal suite skips it.
 */
class QuickEntryScreenshotCaptureTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun outputDir(): File {
        val name = InstrumentationRegistry.getArguments().getString("quickEntryScreenshotDir")
        Assume.assumeTrue("quickEntryScreenshotDir not set", name != null)
        val base = InstrumentationRegistry.getInstrumentation().context.getExternalFilesDir(null)
        checkNotNull(base) { "no external files dir for the test package" }
        return File(base, name!!).apply {
            check(isDirectory || mkdirs()) { "cannot create $this" }
        }
    }

    /** Host: a test list ("Groceries") behind the add sheet, so the captures show context. */
    private fun setHost(items: MutableList<String>) {
        composeTestRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
                    Text("Groceries", style = MaterialTheme.typography.headlineSmall)
                    items.forEach { entry ->
                        Text(entry, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 12.dp))
                    }
                }
                ItemDetailsSheet(
                    item = ListItemEntity(listId = 1L, text = ""),
                    title = "Add item",
                    primaryActionLabel = "Add",
                    canAddSubItem = false,
                    onAddSubItem = {},
                    quickEntry = ItemQuickEntry(
                        hintRetired = false,
                        onAddNext = { item, _ -> items += item.text },
                        onHintDismissed = {},
                    ),
                    onSave = {},
                    onDismiss = {},
                )
            }
        }
    }

    private fun capture(dir: File, name: String) {
        composeTestRule.waitForIdle()
        val full: Bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        // Drop the status bar (personal notification icons) and the navigation bar; the sheet and IME stay.
        val res = InstrumentationRegistry.getInstrumentation().targetContext.resources
        fun barPx(barName: String): Int =
            res.getIdentifier(barName, "dimen", "android").takeIf { it != 0 }?.let(res::getDimensionPixelSize) ?: 0
        val top = barPx("status_bar_height")
        val bitmap = Bitmap.createBitmap(full, 0, top, full.width, full.height - top - barPx("navigation_bar_height"))
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Waits up to [timeoutMs] for the default soft keyboard's window; the IME animates in after focus moves. */
    private fun keyboardShown(timeoutMs: Long = 5_000): Boolean {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ime = Settings.Secure.getString(instrumentation.targetContext.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/') ?: return false
        return UiDevice.getInstance(instrumentation).wait(Until.hasObject(By.pkg(ime)), timeoutMs)
    }

    @Test
    fun captureTypingBatchAndDescriptionStates() {
        val dir = outputDir()
        val items = mutableStateListOf("Pasta", "Rice")
        setHost(items)
        val field = composeTestRule.onNodeWithTag("list_item_details_title")

        field.performTextInput("milk")
        capture(dir, "1-hint-while-typing")

        field.performImeAction()
        field.performTextInput("eggs")
        field.performImeAction()
        field.performTextInput("bread")
        capture(dir, "2-counter-two-added")

        field.performImeAction()
        field.performTextInput("brisket")
        composeTestRule.onNodeWithTag("list_item_details_description").performClick()
        composeTestRule.onNodeWithTag("list_item_details_description")
            .performTextInput("Ask for the fatty end\nAbout 1.5 kg")
        capture(dir, "3-counter-description-focused")
    }

    @Test
    fun capturePasteSplitDialogAndAfterSplit() {
        val dir = outputDir()
        val items = mutableStateListOf("Pasta", "Rice")
        setHost(items)
        val raw = "- tacos\n• carnitas\n1. fried chicken\n2) wagyu brisket"

        composeTestRule.onNodeWithTag("list_item_details_title").performTextInput(raw)
        capture(dir, "4-paste-split-dialog")

        composeTestRule.onNodeWithTag("list_item_details_paste_split").performClick()
        assertEquals(listOf("Pasta", "Rice", "tacos", "carnitas", "fried chicken", "wagyu brisket"), items)
        composeTestRule.onNodeWithTag("list_item_details_title")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        capture(dir, "5-after-split")
    }

    @Test
    fun captureHardwareEnterAddsOnceAndKeepsKeyboard() {
        val dir = outputDir()
        val items = mutableStateListOf("Pasta", "Rice")
        setHost(items)

        composeTestRule.onNodeWithTag("list_item_details_title").performTextInput("milk")
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressEnter()
        composeTestRule.waitForIdle()

        assertEquals(listOf("Pasta", "Rice", "milk"), items)
        composeTestRule.onNodeWithTag("list_item_details_title")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        assertTrue("soft keyboard should stay up after hardware Enter", keyboardShown())
        capture(dir, "6-hardware-enter-keeps-keyboard")
    }
}
