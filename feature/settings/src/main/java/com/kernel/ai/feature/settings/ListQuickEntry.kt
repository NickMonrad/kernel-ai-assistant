package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity

/** Sheets with an Enter-add after which the quick-entry hint retires without a dismissal. */
internal const val QUICK_ENTRY_HINT_RETIRE_AFTER_SHEETS = 3

/** A pasted list is split into items only up to this many lines; longer lists stay one name. */
internal const val QUICK_ENTRY_MAX_SPLIT_LINES = 50

/** Idle time after which the quick-entry hint returns, since people forget; the occasion count restarts. */
internal const val QUICK_ENTRY_HINT_IDLE_RESET_MS = 30L * 24 * 60 * 60 * 1000

/** Hint shown under the item box before the first Enter-add. */
internal const val QUICK_ENTRY_HINT_TEXT = "Press Enter to add this and type the next one"

private val LIST_LINE_BREAK = Regex("\r\n|\r|\n")
private val LEADING_LIST_MARKER = Regex("^\\s*(?:[-*•·–]|\\d{1,3}[.)])\\s+")

/**
 * Add-flow behaviour for [ItemDetailsSheet]. Null for Edit, which keeps its multi-line name.
 *
 * [onAddNext] adds one item and leaves the sheet open. Its flag is true only for a sheet's first
 * Enter-add, the one occasion that counts toward hint retirement.
 */
internal data class ItemQuickEntry(
    val hintRetired: Boolean,
    val onAddNext: (ListItemEntity, countsAsOccasion: Boolean) -> Unit,
    val onHintDismissed: () -> Unit,
)

/**
 * Whether the Enter hint is hidden: dismissed, or Enter was used on enough sheets. The occasion
 * count comes from [activeQuickEntryOccasions], so an idle gap brings the hint back.
 */
internal fun quickEntryHintRetired(sheetsWithEnterAdd: Int, dismissed: Boolean): Boolean =
    dismissed || sheetsWithEnterAdd >= QUICK_ENTRY_HINT_RETIRE_AFTER_SHEETS

/** Occasions still counting toward retirement: none once quick entry has been idle for the reset period. */
internal fun activeQuickEntryOccasions(storedOccasions: Int, lastAddAtMs: Long?, nowMs: Long): Int =
    if (lastAddAtMs != null && nowMs - lastAddAtMs >= QUICK_ENTRY_HINT_IDLE_RESET_MS) 0 else storedOccasions

/** Occasion count to store after a quick-entry add. The idle reset applies first, so the count restarts. */
internal fun quickEntryOccasionsAfterAdd(
    storedOccasions: Int,
    lastAddAtMs: Long?,
    nowMs: Long,
    countsAsOccasion: Boolean,
): Int = activeQuickEntryOccasions(storedOccasions, lastAddAtMs, nowMs) + if (countsAsOccasion) 1 else 0

/** One entry per non-blank line of [raw], with leading bullet or number markers removed. */
internal fun splitPastedLines(raw: String): List<String> =
    raw.split(LIST_LINE_BREAK)
        .map { it.replace(LEADING_LIST_MARKER, "").trim() }
        .filter { it.isNotEmpty() }

/** Single-line form of a name: line breaks become spaces. */
internal fun collapseNameLineBreaks(raw: String): String = raw.replace(LIST_LINE_BREAK, " ")

/**
 * The full candidate list for a multi-line paste into the single-line name box, or null when
 * [newText] is ordinary typing. Splits the whole box text, so text already in the box becomes
 * part of the first line.
 *
 * A pasted line break reaches [newText] as a line break; the box does not turn it into a space.
 */
internal fun pastedNameLines(newText: String): List<String>? =
    if (LIST_LINE_BREAK.containsMatchIn(newText)) splitPastedLines(newText).takeIf { it.size >= 2 } else null

/** Whether a pasted list can be split into items at once; longer lists stay as one name. */
internal fun canSplitPaste(lines: List<String>): Boolean = lines.size in 2..QUICK_ENTRY_MAX_SPLIT_LINES

/** Counter under the item box once something has been added in this session. */
internal fun quickEntryCounterText(added: Int, descriptionFocused: Boolean): String {
    val nextHint = if (descriptionFocused) "tap Add & next to keep going" else "↵ for the next one"
    return "$added added · $nextHint"
}

/** Spoken form of [quickEntryCounterText]: TalkBack reads the words, not the ↵ symbol. */
internal fun quickEntryCounterSpokenText(added: Int, descriptionFocused: Boolean): String {
    val nextHint = if (descriptionFocused) "Tap Add and next to keep going" else "Press Enter for the next one"
    return "$added added. $nextHint"
}
