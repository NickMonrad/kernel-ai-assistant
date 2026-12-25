package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.RawToolCallNames

// #3208: the model copies the app's own notes ("[System: toggle_flashlight_on — Flashlight turned on.]") and calls into its reply as text.
// Every repeat is bounded: a repeat without a limit overflows the stack on a long text.

private const val MARKS = "[*_]{0,3}"
private val NOTE_NAMES = (RawToolCallNames.all + RawToolCallNames.intents + RawToolCallNames.intents.map(RawToolCallNames::snakeToCamel))
    .sortedByDescending { it.length }.joinToString("|")

/** How the app's instructions to the model start. A prompt that the user asked for starts in another way. */
private const val INSTRUCTIONS = "The user confirmed they want to run|The user may want to run the intent|Memory search is already complete|User wants to create a calendar event" +
    "|The user is asking about this conversation's history|The user did not ask for a calendar event|The user's command is dealt with|You cannot do anything on the phone in this reply" +
    "|Your previous response was blocked|You already loaded internal tool|You successfully loaded the required|This looks like a normal conversational|Do NOT start this reply with a greeting"

/** "System" with or without its bracket and colon, then a tool or intent name with a dash or a call, or one of the [INSTRUCTIONS]. */
private val NOTE = Regex(
    "$MARKS(?:[\\[(] ?$MARKS[Ss]ystem|(?<![\\p{L}\\p{N}_])System)$MARKS ?:?$MARKS ?(?:($NOTE_NAMES)(?: failed)? ?(?:[\u2014\u2013(]|- )|(?:$INSTRUCTIONS))",
)

/** An action or a save as a call in a sentence, with values: "runIntent(intentName = …". "save_memory(content)" is prose about one. */
private val CALL = Regex("(?<![\\p{L}\\p{N}_])(?:[Rr]un[_ ]?[Ii]ntent|save_?[Mm]emory)\\((?=[^()\\n]{0,60}[\"'{:=])")

/** The end of a streamed text that can still become a note or a call. */
private val BEGINS = Regex(
    "$MARKS(?:\\[ ?$MARKS(?:[Ss]|[Ss]y|[Ss]ys|[Ss]yst|[Ss]yste|[Ss]ystem[^\\]\\n]{0,60})?|\\( ?$MARKS(?:[Ss]y?)?|(?:\\( ?$MARKS)?(?<![\\p{L}\\p{N}_])(?:Sy|Sys|Syst|Syste|System[*_: ]{0,6}[A-Za-z_]{0,30} ?))$" +
        "|(?<![\\p{L}\\p{N}_])(?:run(?:_[a-z]{0,6}|I[a-z]{0,5})|save(?:_[a-z]{0,6}|M[a-z]{0,5})|[Rr]un intent)(?:\\([^()\\n]{0,60})?$",
)
private val SENTENCE_STOP = Regex("[.!?](?=[).,\"'\u201D\u2019*_]{0,3}(?:\\s|$))|\\n")
private const val MAX_LEAK = 800
private val WRAPS = setOf("()", "\"\"", "''", "\u201C\u201D", "\u2018\u2019")

/** [text] without the app's notes, outside code. The rest stays, also on the same line; the same object when there is no note. */
internal fun withoutLeakedNotes(text: String, isStreaming: Boolean = false): String = if ("ystem" in text) without(NOTE, text, isStreaming) else text

/** [text] without calls of an action or a save in a sentence, outside code. */
internal fun withoutLeakedCalls(text: String, isStreaming: Boolean = false): String = if ('(' in text) without(CALL, text, isStreaming) else text

/** What of a [streamed] text can be shown: no note, no call, and nothing that can still become one. */
internal fun withoutStreamedLeaks(streamed: String): String {
    val shown = withoutLeakedCalls(withoutLeakedNotes(streamed, isStreaming = true), isStreaming = true)
    val begin = BEGINS.find(shown.takeLast(120)) ?: return shown
    return shown.dropLast(shown.length.coerceAtMost(120) - begin.range.first).trimEnd()
}

/** [text] holds a note or a call of an action. A save has its own report. */
internal fun holdsLeakedAction(text: String): Boolean = leakedNames(text).any { !it.startsWith("savememory") }

/** [text] holds a save as a note or a call. */
internal fun holdsLeakedSave(text: String): Boolean = leakedNames(text).any { it.startsWith("savememory") }

private fun leakedNames(text: String): List<String> = proseWithoutCode(text).let { prose ->
    (NOTE.findAll(prose).map { it.groupValues[1] } + CALL.findAll(prose).map { it.value }).filter { it.isNotEmpty() }.map { it.lowercase().replace("_", "") }.toList()
}

private fun without(leak: Regex, text: String, isStreaming: Boolean): String {
    var rest = text
    while (true) {
        val match = leak.find(proseWithoutCode(rest)) ?: return rest
        val open = match.value.indexOfFirst { it == '[' || it == '(' }
        val from = match.range.last + 1
        val closed = if (open < 0) null else closing(rest, match.range.first + open)
        var end = closed ?: if (isStreaming && open >= 0) rest.length else SENTENCE_STOP.find(rest, from)?.let { it.range.last + if (it.value == "\n") 0 else 1 } ?: rest.length
        while (end < rest.length && end - (closed ?: end) < 3 && rest[end] in "*_") end++
        // A bracket or a quote around the leak goes with it.
        val isWrapped = match.range.first > 0 && end < rest.length && rest.substring(match.range.first - 1, match.range.first) + rest[end] in WRAPS
        rest = if (isWrapped) joined(rest.substring(0, match.range.first - 1), rest.substring(end + 1)) else joined(rest.substring(0, match.range.first), rest.substring(end))
    }
}

/** The index after the bracket that closes the one at [open], or null when it is not closed near it. */
private fun closing(text: String, open: Int): Int? {
    val close = if (text[open] == '[') ']' else ')'
    var depth = 0
    for (i in open until minOf(text.length, open + MAX_LEAK)) {
        if (text[i] == text[open]) depth++ else if (text[i] == close && --depth == 0) return i + 1
    }
    return null
}

private fun joined(before: String, after: String): String {
    if (before.isBlank() || after.isBlank()) return (before.trimEnd() + after.trimStart()).trim()
    val gap = before.takeLastWhile { it.isWhitespace() } + after.takeWhile { it.isWhitespace() }
    return before.trimEnd() + (if ('\n' in gap) gap.filter { it == '\n' }.take(2) else if (after.trimStart()[0] in ".,;:!?)") "" else " ") + after.trimStart()
}
