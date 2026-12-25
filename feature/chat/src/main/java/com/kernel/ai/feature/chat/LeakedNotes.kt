package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.RawToolCallNames

// #3208: the model copies the app's own notes ("[System: toggle_flashlight_on — Flashlight turned on.]") into its reply.

/** Where a note in brackets starts, with the Markdown marks before it. "[System::Attribute]" in code is none. */
private val NOTE_START = Regex("([*_`]{0,3})\\[\\s*system(?:\\s+(?:note|message|context))?\\s*(?::(?!:)|[\u2014\u2013]|-\\s)", RegexOption.IGNORE_CASE)

private const val INTENT_NAME = "[a-z]+(?:_[a-z]+)+"

/** The same note without its brackets: a line that starts with "System:", a tool or intent name and a dash. */
private val BARE_NOTE = Regex(
    "(?m)^[ \\t*_>(]*[Ss]ystem:\\s*(?:${RawToolCallNames.all.sortedByDescending { it.length }.joinToString("|")}|$INTENT_NAME)" +
        "\\s*(?:failed\\s*)?[\u2014\u2013-][^\\n]*",
)

/** The end of a streamed text that may still become a note. */
private val NOTE_BEGINS = Regex("[*_`]{0,3}\\[\\s*([a-z]*)(?:\\s+[a-z]*)?\\s*$|(?:^|\\n)[ \\t*_>(]*(?:s|sy|sys|syst|syste|system|system:\\s*[a-z_]*\\s*(?:failed\\s*)?)$", RegexOption.IGNORE_CASE)

/** A note that tells the result of an action: a name, then a dash. */
private val RESULT_NOTE = Regex("system:?\\s*[A-Za-z_]+\\s*(?:failed\\s*)?[\u2014\u2013-]", RegexOption.IGNORE_CASE)

/**
 * [text] without the app's notes for the model. The rest of the reply stays; the same object when there is no note.
 * With [isStreaming] the text may stop inside a note, so what can still become one is held back too.
 */
internal fun withoutSystemNotes(text: String, isStreaming: Boolean = false): String {
    if (!text.contains("system", ignoreCase = true) && !(isStreaming && '[' in text)) {
        return if (isStreaming) withoutNoteBegin(text) else text
    }
    var rest = text
    while (true) {
        val start = NOTE_START.find(rest) ?: break
        val end = noteEnd(rest, start.range.last + 1, isStreaming)
        val marks = start.groupValues[1]
        rest = withoutRange(rest, start.range.first, if (marks.isNotEmpty() && rest.startsWith(marks, end)) end + marks.length else end)
    }
    while (true) {
        val note = BARE_NOTE.find(rest) ?: break
        rest = withoutRange(rest, note.range.first, note.range.last + 1)
    }
    return if (isStreaming) withoutNoteBegin(rest) else rest
}

private fun withoutNoteBegin(text: String): String {
    val begin = NOTE_BEGINS.find(text) ?: return text
    val word = begin.groupValues[1].lowercase()
    return if ('[' in begin.value && !"system".startsWith(word)) text else text.substring(0, begin.range.first).trimEnd()
}

/** The index after the note's last bracket. A note that is never closed ends with its line, or with the text while it streams. */
private fun noteEnd(text: String, from: Int, isStreaming: Boolean): Int {
    var depth = 1
    for (i in from until text.length) {
        if (text[i] == '[') depth++
        if (text[i] == ']' && --depth == 0) return i + 1
    }
    if (isStreaming) return text.length
    return text.indexOf('\n', from).let { if (it < 0) text.length else it }
}

private fun withoutRange(text: String, start: Int, end: Int): String {
    val before = text.substring(0, start)
    val after = text.substring(end)
    if (before.isBlank() || after.isBlank()) return (before.trimEnd() + after.trimStart()).trim()
    val gap = before.takeLastWhile { it.isWhitespace() } + after.takeWhile { it.isWhitespace() }
    return before.trimEnd() + (if ('\n' in gap) "\n\n" else " ") + after.trimStart()
}

/** True when [reply] holds a note that tells the result of an action. */
internal fun claimsResultInNote(reply: String): Boolean = withoutSystemNotes(reply).let { it != reply && RESULT_NOTE.containsMatchIn(reply) }

private val SENTENCE_END = Regex("(?<=[.!?\\n])")
private const val SMALL_TALK_LEAD = "^(?:(?:well|oh|ah|hmm|yeah|nah|no|ok|okay|actually|but|and|so|anyway|sorry)\\b[, ]*)*"

/** Words that can ask for something wherever they stand. */
private val MAY_ASK = Regex(
    "\\bwants?\\b(?! to (?!(?:hear|listen|watch|see|know|talk|speak|go|get|be|have|leave|do|use|drive|travel|head|read|learn|convert|work|count|track|share|reply|print|take|sleep|exit|charge)\\b)[a-z])" +
        "|\\b(?:you|your|please|jandal|need|needs|wish|i'd|we'd|like to|let's|lets|let me|how about|what about|could|can|must|gotta|got to|have to|has to|again)\\b" +
        "|(?<!\\bi )(?<!\\bwe )\\bshould\\b|\\b(?:on|off|up|down|louder|quieter|brighter|dimmer|darker)\\W*$" +
        // Something the phone or the home can change, or that is missing: "It's too dark in here", "We're out of milk".
        "|\\bin here\\b|\\bout of\\b|\\b(?:too|so|very|really|getting|bit|it's|it is) (?:dark|dim|bright|cold|hot|warm|stuffy|loud|noisy|quiet)\\b",
)

/** A command verb. After "the", "a" or "my" it is a noun: "It is steep at the start". */
private val COMMAND_WORD = Regex(
    "(?<!\\b(?:the|a|an|my|our|your|his|her|its|this|that|their) )\\b(?:set|cancel|(?:start|stop)(?! (?:on|with|by) )|delete|remove|clear|dismiss|snooze|add|put|create|make|book|schedule|order|buy" +
        "|remind|text|send|call|ring|dial|message|email|play|pause|resume|skip|mute|turn|switch|enable|disable|connect|save|store|note|write|record|remember|forget|reset|open|launch" +
        "|navigate|wake|lock|unlock|tell|find|check|show|search|look up|google|translate|dim|raise|lower|increase|decrease|change)\\b",
)

/** Things the app acts on. */
private val APP_THING = Regex(
    "\\b(?:lights|lamp|torch|flashlight|music|songs?|playlist|radio|podcast|volume|brightness|wi-?fi|bluetooth|alarms?|timers?|reminders?|calendar|lists?|messages?|calls?|notes?|screen|phone|battery)\\b",
)
private const val SAID_VERB =
    "(?:is|are|was|were|has|have|had|[a-z]{3,}ed|took|went|made|got|came|felt|did|said|makes?|helps?|looks?|seems?|feels?|sounds?|works?|goes|gets?|tastes?)"
private val STATEMENT = Regex(
    "$SMALL_TALK_LEAD(?:(?:maybe|perhaps|probably|possibly|mostly|thanks|cheers)\\b" +
        "|(?:i|we|he|she|they|it|there)(?:'(?:m|re|ve|s|ll|d))?\\b\\s+\\S|(?:that|there)'s\\s+\\S" +
        "|(?:the|a|an|my|our|his|her|their|its|this|that|these|those|some|most)\\s+(?:\\S+\\s+){0,5}?$SAID_VERB\\b)",
)
private val PLAIN_QUESTION = Regex("$SMALL_TALK_LEAD(?:what|which|who|why|how|when|where|is|are|was|were|do|does|did|would|any)\\b")
private val OWN_THING = Regex("\\b(?:my|our|i|we|me|us)\\b")

/**
 * True when [message] clearly asks for no action: every sentence is a statement or a question about the world, and none answers a question
 * about an earlier request. A miss keeps the honest failure text, so whatever is unclear counts as a request.
 */
internal fun asksForNoAction(message: String, previousMessage: String? = null, previousReply: String? = null): Boolean {
    if (!isOnlyTalk(message)) return false
    // "Which list?" "Maybe the long one": the answer belongs to the request before it.
    return previousReply?.contains('?') != true || previousMessage == null || isOnlyTalk(previousMessage)
}

/** [asksForNoAction] without the questions: a question can need a lookup, so a guess of the classifier counts there (#3208). */
internal fun isPlainStatement(message: String, previousMessage: String?, previousReply: String?): Boolean =
    '?' !in message && !message.lowercase().replace('\u2019', '\'').split(SENTENCE_END).any { PLAIN_QUESTION.containsMatchIn(it.trim()) } &&
        asksForNoAction(message, previousMessage, previousReply)

private fun isOnlyTalk(message: String): Boolean {
    if (looksLikeToolQuery(message) || dataChangeRequestedInAnySentence(message) || asksForClock(message)) return false
    val sentences = message.lowercase().replace('\u2019', '\'').split(SENTENCE_END).map { it.trim() }.filter { it.any(Char::isLetterOrDigit) }
    return sentences.isNotEmpty() && sentences.all { sentence ->
        if (MAY_ASK.containsMatchIn(sentence) || COMMAND_WORD.containsMatchIn(sentence) || APP_THING.containsMatchIn(sentence)) return@all false
        if (sentence.endsWith('?')) PLAIN_QUESTION.containsMatchIn(sentence) && !OWN_THING.containsMatchIn(sentence) else STATEMENT.containsMatchIn(sentence)
    }
}
