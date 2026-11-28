package com.kernel.ai.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val NOW = 1_700_000_000_000L
private const val HOUR_MS = 60L * 60 * 1000
private const val DAY_MS = 24L * HOUR_MS

class ListQuickEntryTest {

    @Test
    fun pastedBulletsAndNumbersAreStrippedAndBlankLinesDropped() {
        val lines = splitPastedLines("- tacos\n\n• carnitas\n1. fried chicken\r\n2) wagyu brisket\n  ")

        assertEquals(listOf("tacos", "carnitas", "fried chicken", "wagyu brisket"), lines)
    }

    @Test
    fun singleLineTextIsNotTreatedAsAPaste() {
        assertNull(pastedNameLines(newText = "tacos carnitas"))
    }

    @Test
    fun newlineReachingTheNameFieldIsAPasteOfSeveralItems() {
        assertEquals(listOf("tacos", "carnitas"), pastedNameLines(newText = "tacos\ncarnitas"))
    }

    @Test
    fun newlineLeavingOnlyOneItemIsNotAPaste() {
        assertNull(pastedNameLines(newText = "tacos\n\n  "))
    }

    @Test
    fun splitIsOfferedOnlyUpToTheLineCap() {
        assertFalse(canSplitPaste(listOf("tacos")))
        assertTrue(canSplitPaste(listOf("tacos", "carnitas")))
        assertTrue(canSplitPaste(List(QUICK_ENTRY_MAX_SPLIT_LINES) { "item $it" }))
        assertFalse(canSplitPaste(List(QUICK_ENTRY_MAX_SPLIT_LINES + 1) { "item $it" }))
    }

    @Test
    fun hintRetiresAfterThreeSheetsWithEnterAddOrOnDismiss() {
        assertFalse(quickEntryHintRetired(sheetsWithEnterAdd = 0, dismissed = false))
        assertFalse(quickEntryHintRetired(sheetsWithEnterAdd = 2, dismissed = false))
        assertTrue(quickEntryHintRetired(sheetsWithEnterAdd = 3, dismissed = false))
        assertTrue(quickEntryHintRetired(sheetsWithEnterAdd = 0, dismissed = true))
    }

    @Test
    fun retiredHintStaysHiddenWhileQuickEntryIsRecent() {
        val occasions = activeQuickEntryOccasions(storedOccasions = 3, lastUsedMs = NOW - DAY_MS, nowMs = NOW)

        assertTrue(quickEntryHintRetired(occasions, dismissed = false))
    }

    @Test
    fun retiredHintComesBackAfterThirtyOneDaysIdle() {
        val occasions = activeQuickEntryOccasions(storedOccasions = 3, lastUsedMs = NOW - 31 * DAY_MS, nowMs = NOW)

        assertFalse(quickEntryHintRetired(occasions, dismissed = false))
    }

    @Test
    fun dismissalHidesTheHintUntilQuickEntryIsIdleForThirtyOneDays() {
        assertTrue(activeQuickEntryDismissed(storedDismissed = true, lastUsedMs = NOW - DAY_MS, nowMs = NOW))
        assertFalse(activeQuickEntryDismissed(storedDismissed = true, lastUsedMs = NOW - 31 * DAY_MS, nowMs = NOW))
        assertFalse(activeQuickEntryDismissed(storedDismissed = false, lastUsedMs = NOW - DAY_MS, nowMs = NOW))
    }

    @Test
    fun dismissalWithoutAnyRecordedUseStaysHidden() {
        assertTrue(activeQuickEntryDismissed(storedDismissed = true, lastUsedMs = null, nowMs = NOW))
    }

    @Test
    fun idleResetStartsAtExactlyThirtyDays() {
        assertEquals(0, activeQuickEntryOccasions(3, NOW - QUICK_ENTRY_HINT_IDLE_RESET_MS, NOW))
        assertEquals(3, activeQuickEntryOccasions(3, NOW - QUICK_ENTRY_HINT_IDLE_RESET_MS + 1, NOW))
    }

    @Test
    fun occasionCountRestartsAfterTheHintComesBack() {
        val first = quickEntryOccasionsAfterAdd(3, NOW - 31 * DAY_MS, NOW, countsAsOccasion = true)
        val second = quickEntryOccasionsAfterAdd(first, NOW, NOW + HOUR_MS, countsAsOccasion = true)
        val third = quickEntryOccasionsAfterAdd(second, NOW + HOUR_MS, NOW + 2 * HOUR_MS, countsAsOccasion = true)

        assertEquals(1, first)
        assertFalse(quickEntryHintRetired(first, dismissed = false))
        assertEquals(3, third)
        assertTrue(quickEntryHintRetired(third, dismissed = false))
    }

    @Test
    fun addWithoutAnEnterOccasionDoesNotCountTowardRetirement() {
        assertEquals(1, quickEntryOccasionsAfterAdd(1, NOW - DAY_MS, NOW, countsAsOccasion = false))
    }

    @Test
    fun counterTextChangesWhenDescriptionHasFocus() {
        assertEquals("1 added · ↵ for the next one", quickEntryCounterText(added = 1, descriptionFocused = false))
        assertEquals("3 added · tap Add & next to keep going", quickEntryCounterText(added = 3, descriptionFocused = true))
    }

    @Test
    fun spokenCounterSaysWordsNotTheReturnSymbol() {
        assertEquals("1 added. Press Enter for the next one", quickEntryCounterSpokenText(added = 1, descriptionFocused = false))
        assertEquals("3 added. Tap Add and next to keep going", quickEntryCounterSpokenText(added = 3, descriptionFocused = true))
        assertFalse(quickEntryCounterSpokenText(added = 2, descriptionFocused = false).contains("↵"))
    }
}
