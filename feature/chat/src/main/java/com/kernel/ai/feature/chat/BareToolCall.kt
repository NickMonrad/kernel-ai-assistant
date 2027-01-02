package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.RawToolCallNames

// #3404: the E-2B sometimes writes a correct call as text, without the marker that opens it: query_wikipedia{query:<|"|>…<|"|>}.
// Read by hand, without a regex, so the phone and the JVM cannot differ.

private const val OPEN_MARKER = "<|tool_call>"
private const val CLOSE_MARKER = "<tool_call|>"
private const val STRING_MARK = "<|\"|>"

/** A call as the model wrote it: the tool, and its arguments as text. */
internal data class BareToolCall(val name: String, val arguments: Map<String, String>)

/**
 * The call that [reply] is, when the whole reply is one complete call in the model's own form without its opening marker. Null for
 * everything else: words, quotes or code around it, a second call, a missing end, another way to write arguments, an unknown tool.
 */
internal fun bareToolCall(reply: String): BareToolCall? {
    val call = reply.trim().removeSuffix(CLOSE_MARKER).removePrefix("call:")
    val brace = call.indexOf('{')
    if (brace <= 0 || !call.endsWith('}')) return null
    val name = call.substring(0, brace).takeIf { it in RawToolCallNames.snakeCase } ?: return null
    return bareArguments(call.substring(brace + 1, call.length - 1))?.let { BareToolCall(name, it) }
}

/** `key:<|"|>text<|"|>` and `key:number`, with a comma between them. Null when anything else is there. */
private fun bareArguments(text: String): Map<String, String>? {
    val arguments = linkedMapOf<String, String>()
    if (text.isEmpty()) return arguments
    var at = 0
    while (true) {
        val colon = text.indexOf(':', at)
        if (colon <= at) return null
        val key = text.substring(at, colon)
        if (key in arguments || !key.all { it in 'a'..'z' || it == '_' }) return null
        at = colon + 1
        val value: String
        if (text.startsWith(STRING_MARK, at)) {
            val start = at + STRING_MARK.length
            val end = text.indexOf(STRING_MARK, start)
            if (end < 0) return null
            value = text.substring(start, end)
            // No call, marker or second line inside a value.
            if (value.any { it in "{}\r\n" } || "<|" in value || "|>" in value) return null
            at = end + STRING_MARK.length
        } else {
            value = text.substring(at).takeWhile { it in '0'..'9' || it == '.' || it == '-' }
            if (value.toDoubleOrNull() == null) return null
            at += value.length
        }
        arguments[key] = value
        if (at == text.length) return arguments
        if (text[at] != ',') return null
        at++
        while (at < text.length && text[at] == ' ') at++
    }
}

/**
 * True when [written] may be a copy and not the model's own call: somebody named its tool in the chat ([said]: what the user typed or
 * pasted, earlier replies, tool results), or the call stands in what the model was given ([given]: the prompt with found memories).
 */
internal fun isCopiedCall(call: BareToolCall, written: String, said: List<String>, given: List<String>): Boolean {
    val names = listOf(call.name, RawToolCallNames.snakeToCamel(call.name))
    if (said.any { text -> names.any { text.contains(it, ignoreCase = true) } }) return true
    val core = withoutSpaces(written).removeSuffix(CLOSE_MARKER).removePrefix("call:")
    return given.any { withoutSpaces(it).contains(core, ignoreCase = true) }
}

/**
 * What may be kept of a reply that ends while it is written or while its call runs: [text] without a call. Blank when it holds a finished
 * call, as the screen shows nothing then. A call that is still open goes with its line, also when only its name is there.
 */
internal fun withoutCallInProgress(text: String): String {
    if (looksLikeUnambiguousToolCall(text)) return ""
    val line = text.substringAfterLast('\n').trim().removePrefix("call:")
    val isOpenCall = RawToolCallNames.all.any { name ->
        if (line.length > name.length) line.startsWith(name) && line[name.length] in "({" else line == name || ('_' in line && name.startsWith(line))
    }
    return if (isOpenCall) text.substringBeforeLast('\n', "").trimEnd() else text
}

private fun withoutSpaces(text: String): String = text.filterNot { it.isWhitespace() }

/** For the log of a debug build: what a leaked call looks like, never its text. Null when [written] holds no call. */
internal fun leakedCallShape(written: String): String? {
    if (!looksLikeToolCallShape(written)) return null
    val text = written.trim()
    val tool = RawToolCallNames.snakeCase.sortedByDescending { it.length }
        .firstOrNull { it in text || RawToolCallNames.snakeToCamel(it) in text } ?: "unknown"
    val form = when {
        bareToolCall(text) != null -> "whole"
        text.removePrefix("call:").startsWith("$tool{") && !text.removeSuffix(CLOSE_MARKER).endsWith('}') -> "unclosed"
        else -> "other"
    }
    return "leaked_call_shape: marker=${if (OPEN_MARKER in text) "present" else "missing"} tool=$tool form=$form len=${written.length}"
}
