package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.RawToolCallNames

// #3208: the model copies the app's own notes ("[System: toggle_flashlight_on — Flashlight turned on.]") and calls into its reply as text.
// Every repeat is bounded: a repeat without a limit overflows the stack on a long text.

/** Bold, or a quote around the leak. */
private const val MARKS = "[*_\"\u201C]{0,3}"
private val NOTE_NAMES = (RawToolCallNames.all + RawToolCallNames.intents + RawToolCallNames.intents.map(RawToolCallNames::snakeToCamel))
    .sortedByDescending { it.length }.joinToString("|")

/** How the app's instructions to the model start. A prompt that the user asked for starts in another way. */
private const val INSTRUCTIONS = "The user confirmed they want to run|The user may want to run the intent|Memory search is already complete|User wants to create a calendar event" +
    "|The user is asking about this conversation's history|The user did not ask for a calendar event|The user's command is dealt with|You cannot do anything on the phone in this reply" +
    "|Your previous response was blocked|You already loaded internal tool|You successfully loaded the required|This looks like a normal conversational|Do NOT start this reply with a greeting"

/** A note that says something is done with an alarm, a list or the like, as "Quest started" can be a story. Not a link, and not a prompt ("You are…"). */
private const val DONE_NOTE = "(?!You )(?=[^\\[\\])\\n]{0,120}\\b(?i:alarm|timer|reminder|list|note|memory|event)s?\\b|[^\\[\\])\\n]{0,120}\\b(?i:memories)\\b)(?:[\\p{L}\\p{N}:'\u2019]{1,20} ){1,10}(?:set|added|saved|created|cancelled|deleted|removed|scheduled|updated|changed|started|stopped|sent)\\b(?![^\\]\\n]{0,60}\\]\\()"

/** "System" with or without its bracket and colon, then a tool or intent name with a dash or a call, or one of the [INSTRUCTIONS], a bare "[System:]" tag, or a note of the model's own ("[System: I need to load the skill…", #3394; "[System: Alarms have been set.]", #3418). */
private val NOTE = Regex(
    "$MARKS(?:\\[ ?$MARKS[Ss]ystem$MARKS: ?$MARKS\\]|\\[ ?$MARKS[Ss]ystem$MARKS: ?$MARKS(?=I(?:['\u2019][a-z]{1,2})? |$DONE_NOTE)|(?:\\( ?$MARKS|(?<![\\p{L}\\p{N}_,] )(?<![\\p{L}\\p{N}_]))System$MARKS: ?$MARKS ?(?=$DONE_NOTE)|(?:[\\[(] ?$MARKS[Ss]ystem|(?<![\\p{L}\\p{N}_])System)$MARKS ?:?$MARKS ?(?:($NOTE_NAMES)(?: failed)? ?(?:[\u2014\u2013(]|- )|(?:$INSTRUCTIONS)))",
)

/** An action or a save as a call in a sentence, with values: "runIntent(intentName = …". "save_memory(content)" is prose about one. */
private val CALL = Regex("(?:\\( ?)?(?<![\\p{L}\\p{N}_])([Rr]un[_ ]?[Ii]ntent|save_?[Mm]emory)\\((?=[^()\\n]{0,60}[\"'{:=])")

/** The end of a streamed text that can still become a note or a call. */
private val BEGINS = Regex(
    "$MARKS(?:\\[ ?$MARKS(?:[Ss]|[Ss]y|[Ss]ys|[Ss]yst|[Ss]yste|[Ss]ystem[^\\]\\n]{0,60})?|\\( ?$MARKS(?:[Ss]y?)?|(?:\\( ?$MARKS)?(?<![\\p{L}\\p{N}_])(?:Sy|Sys|Syst|Syste|System[*_: ]{0,6}[A-Za-z_]{0,30} ?|System[*_]{0,3}: ?[*_]{0,3}[\\p{L}\\p{N}:'\u2019 ]{0,60}))$" +
        "|(?:\\( ?)?(?<![\\p{L}\\p{N}_])(?:run(?:_[a-z]{0,6}|I[a-z]{0,5})|save(?:_[a-z]{0,6}|M[a-z]{0,5})|[Rr]un intent)(?:\\([^()\\n]{0,60})?$",
)
private val SENTENCE_STOP = Regex("[.!?](?=[).,\"'\u201D\u2019*_]{0,3}(?:\\s|$))|\\n")
private const val MAX_LEAK = 800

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

/** The actions and saves that [text] holds as notes or calls: the name in lower case without "_", and what is said after it. */
internal fun leaksIn(text: String): List<Pair<String, String>> = buildList {
    for (leak in listOf(NOTE, CALL)) without(leak, text, isStreaming = false) { match, said ->
        if (match.groupValues[1].isNotEmpty()) add(match.groupValues[1].lowercase().replace("_", "").replace(" ", "") to said.removePrefix("content"))
    }
}

private fun without(leak: Regex, text: String, isStreaming: Boolean, onLeak: (MatchResult, String) -> Unit = { _, _ -> }): String {
    var rest = text
    while (true) {
        val match = leak.find(proseWithoutCode(rest)) ?: return rest
        val open = match.value.indexOfFirst { it == '[' || it == '(' }
        val from = match.range.last + 1
        val closed = if (open < 0) null else closing(rest, match.range.first + open)
        var end = closed ?: if (isStreaming && open >= 0) rest.length else SENTENCE_STOP.find(rest, from)?.let { it.range.last + if (it.value == "\n") 0 else 1 } ?: rest.length
        while (end < rest.length && end - (closed ?: end) < 3 && rest[end] in "*_\"\u201D") end++
        onLeak(match, rest.substring(from, end.coerceAtLeast(from)))
        rest = joined(rest.substring(0, match.range.first), rest.substring(end))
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
