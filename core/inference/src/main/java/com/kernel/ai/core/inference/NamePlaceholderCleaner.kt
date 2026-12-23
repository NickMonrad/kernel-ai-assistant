package com.kernel.ai.core.inference

/**
 * Removes name placeholders the model writes when it does not know the user's name, such as
 * "That sounds good, [User's Name]." (#3055).
 *
 * ## The rule: prose or field?
 * A name placeholder ([NAME_PLACEHOLDER]) is removed when it sits in running prose. It is kept when it is a
 * layout field, which means either:
 * - it is alone on its line (nothing but spaces before it, and only an optional comma and spaces after it),
 *   and the line is not the first line of the reply. This is a signature or a form line such as "Kind regards,"
 *   with "[Your name]" on the next line; or
 * - it follows a letter opener or closer on the same line ("Dear", "Sincerely", "Regards", "Faithfully",
 *   "Yours") and ends the line, so "Dear [Name]," and "Sincerely, [Your name]" stay as written.
 * Any other bracket ("[Date]", "[Address]") is never touched, and neither is a markdown link.
 *
 * Removing a prose placeholder also removes the comma or space before it (or, at the start of a line, the
 * comma or full stop after it, and the next letter is capitalised). "Kia ora, [User's Name], how's it going?"
 * becomes "Kia ora, how's it going?".
 *
 * [strip] is the reference for the whole text. [NamePlaceholderStreamFilter] gives the same result when the text
 * arrives in pieces: a test checks every split point.
 */
object NamePlaceholderCleaner {

    /** Name placeholders, in any letter case, straight or curly apostrophe. Single bounded repeats, ICU-safe. */
    internal val NAME_PLACEHOLDER = Regex("""(?i)\[\s*(?:user['’]s\s+name|your\s+name|user\s+name|name|user)\s*\]""")

    /** The text after a placeholder up to the end of its line: optional comma and spaces, then a newline or the end. */
    private val EOL_AFTER = Regex("""^[ \t]*,?[ \t]*(?:\n|$)""")

    /** Letter opener or closer ending the text before a placeholder on the same line. */
    private val SIGN_OFF_BEFORE = Regex("""(?i)\b(?:dear|sincerely|regards|faithfully|yours)[ \t]*,?[ \t]*$""")

    /** Punctuation and spaces that follow a removed placeholder at the start of a line. */
    private val PUNCT_AFTER = Regex("""^[ \t]*[,.!?:;]*[ \t]*""")

    /** Characters that may sit between words and a placeholder: spaces, tabs and commas. */
    internal fun isRunChar(c: Char): Boolean = c == ' ' || c == '\t' || c == ','

    /** Removes prose name placeholders from a complete reply. Field placeholders and other brackets stay. */
    fun strip(text: String): String {
        if (!text.contains('[')) return text
        var s = text
        var pos = 0
        while (true) {
            val match = NAME_PLACEHOLDER.find(s, pos) ?: break
            val start = match.range.first
            val end = match.range.last + 1
            val lineStart = s.lastIndexOf('\n', start - 1).let { if (it < 0) 0 else it + 1 }
            val before = s.substring(lineStart, start)
            val rest = s.substring(end)
            val eol = EOL_AFTER.containsMatchIn(rest)
            val beforeBlank = before.isBlank()
            val field = eol && ((beforeBlank && lineStart > 0) || SIGN_OFF_BEFORE.containsMatchIn(before))
            if (field) {
                pos = end
                continue
            }
            if (beforeBlank) {
                val remainder = rest.replace(PUNCT_AFTER, "")
                val capitalised = if (remainder.isNotEmpty() && remainder[0].isLowerCase()) {
                    remainder[0].uppercaseChar() + remainder.substring(1)
                } else {
                    remainder
                }
                s = s.substring(0, lineStart) + before + capitalised
                pos = lineStart + before.length
            } else {
                val keep = before.trimEnd(' ', '\t', ',')
                s = s.substring(0, lineStart) + keep + rest
                pos = lineStart + keep.length
            }
        }
        return s
    }
}

/**
 * Applies [NamePlaceholderCleaner] to a reply that arrives in pieces. [push] returns the text that is now safe to
 * show and speak. Text is held back only while a bracket could still turn into a name placeholder, or while the
 * spaces and commas before a bracket could still be removed with it. [flush] releases what is left at the end.
 *
 * The output of all [push] calls plus [flush] equals [NamePlaceholderCleaner.strip] of the whole reply.
 */
class NamePlaceholderStreamFilter {

    private val raw = StringBuilder()
    private var emittedLength = 0
    private var sawBracket = false

    /** Adds [delta] and returns the cleaned text that can be released now. */
    fun push(delta: String): String {
        if (delta.isEmpty()) return ""
        raw.append(delta)
        if (!sawBracket && delta.indexOf('[') < 0) {
            // Fast path: until a bracket appears, cleaning changes nothing; only the held run at the end waits.
            val cut = safeCut()
            if (cut <= emittedLength) return ""
            val out = raw.substring(emittedLength, cut)
            emittedLength = cut
            return out
        }
        sawBracket = true
        return release(safeCut())
    }

    /** Releases everything still held. Call once, when the reply is complete. */
    fun flush(): String = release(raw.length)

    private fun release(cut: Int): String {
        val cleaned = NamePlaceholderCleaner.strip(raw.substring(0, cut))
        if (cleaned.length <= emittedLength) return ""
        val out = cleaned.substring(emittedLength)
        emittedLength = cleaned.length
        return out
    }

    /** Index up to which the raw text is settled: no later text can change what is before it. */
    private fun safeCut(): Int {
        val end = raw.length
        var trailing = end
        while (trailing > 0 && NamePlaceholderCleaner.isRunChar(raw[trailing - 1])) trailing--
        val bracket = raw.lastIndexOf("[")
        if (bracket < 0) return trailing
        val closing = raw.indexOf("]", bracket)
        val holdFrom = when {
            // An open bracket short enough to still become a name placeholder.
            closing < 0 -> if (end - bracket <= MAX_HOLD_CHARS) bracket else -1
            // A closed name placeholder with only spaces or commas after it: its line is not known yet.
            trailing == closing + 1 &&
                NamePlaceholderCleaner.NAME_PLACEHOLDER.matches(raw.substring(bracket, closing + 1)) -> bracket
            else -> -1
        }
        if (holdFrom < 0) return trailing
        var from = holdFrom
        while (from > 0 && NamePlaceholderCleaner.isRunChar(raw[from - 1])) from--
        return minOf(trailing, from)
    }

    private companion object {
        /** Longest name placeholder with spaces inside the brackets is well under this. */
        const val MAX_HOLD_CHARS = 40
    }
}
