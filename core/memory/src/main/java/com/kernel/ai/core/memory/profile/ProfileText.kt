package com.kernel.ai.core.memory.profile

import java.util.concurrent.CopyOnWriteArrayList

/**
 * One sentence of the user profile (#3009), with everything around it that can change what it says. [text] has no bullet.
 * [label] is what it stands under: the text before a colon, on its own line or on the heading above, or null.
 * [isEnclosed]: a quote or bracket opened before it. [isTakenBack]: the next sentence may take it back ("Not any more.").
 */
data class ProfileSentence(val text: String, val label: String?, val isEnclosed: Boolean, val isTakenBack: Boolean, val cut: IntRange) {
    /** The same sentence in the same surroundings, wherever it stands. */
    internal fun isLike(other: ProfileSentence) = copy(cut = other.cut) == other
}

/** Splits and cuts the profile text without changing any other character of it (#3009). */
object ProfileText {
    /** The start of a line, with the bullet if it has one. */
    private val BULLET = Regex("^\\s*(?:[-*•–]|\\d{1,2}[.)])\\s+")
    private val STOP = Regex("[.!?]+(?=\\s|$)")

    /** "Dr. Patel", "J. Smith", "Smith Co. Ltd" and "6 a.m. Mondays" go on after the stop. */
    private val NO_STOP = Regex("(?:^|[\\s.])(?:dr|mr|mrs|ms|st|jr|sr|prof|co|ltd|inc|etc|approx|no|rd|ave|mt|\\p{L})$", RegexOption.IGNORE_CASE)
    private val COLON = Regex(":(?=\\s|$)")
    private val HEADING_END = Regex("\\s*[:\\u2013\\u2014-]$")
    private val HEADING_MARK = Regex("^\\s*(?:#+\\s+|\\*\\*(?=.*\\*\\*\\s*$))")

    /** A line without a stop that hands over to the next ones: "Things my sister says", "Pretend that". */
    private val LEADS_IN = Regex(
        "(?<![\\p{L}\\p{N}])(?:says?|said|saying|writes|wrote|written|told|tells|quote|example|pretend|imagine|suppose|if|that)(?![\\p{L}\\p{N}]).*(?<![.!?])$",
        RegexOption.IGNORE_CASE,
    )
    private val MARK = Regex("[.!?,;]")
    private val VERB = Regex(
        "(?<![\\p{L}\\p{N}])(?:i|im|we|am|is|are|was|has|have|had|like|love|hate|live|work|play|eat|drive|own|speak|take|need|want|enjoy|prefer|allergic)" +
            "s?(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_HEADING_WORDS = 4
    private val TAKES_BACK = Regex(
        "^\\s*(?:[-*•–]\\s+)?[(\"'\\u201C\\u2018]?(?:not|nope|never|until|till|formerly|had|was|were|i mean|rather|sorry|correction|once|maybe|or|but|except|unless|if|only|though|although|actually|well|" +
            "just|kidding|joking|for now|this|that|that['\\u2019]?s|it|it['\\u2019]?s|used to|no longer|no more|no[,.!])(?![\\p{L}\\p{N}])" +
            "|(?<![\\p{L}\\p{N}])(?:any\\s?more|no longer|used to|i mean|not true|joke|joking|kidding)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A sentence ends at a stop or at the end of its line, unless the text goes on in lower case: "I live in Dunedin" and
     * "but I'm moving" on the next line are one. A bullet always starts a new one.
     */
    fun sentences(text: String): List<ProfileSentence> {
        val ranges = rangesIn(text)
        var heading: String? = null
        return ranges.mapIndexed { n, r ->
            val lineStart = text.lastIndexOf('\n', r.first - 1) + 1
            val before = text.substring(lineStart, r.first)
            val said = text.substring(r)
            val own = COLON.findAll(before).lastOrNull()?.let { before.substring(0, it.range.first) }
            val isAlone = before.replace(BULLET, "").isBlank()
            val label = own ?: heading
            // A heading holds until the next one, also after an empty line.
            if (isAlone && HEADING_MARK.containsMatchIn(said)) heading = said.replace(HEADING_MARK, "").trim('*', ' ', ':')
            else if (HEADING_END.containsMatchIn(said) || (isAlone && LEADS_IN.containsMatchIn(said))) heading = said.replace(HEADING_END, "")
            else if (isAlone && isShortHeading(said, before, text, r.last)) heading = said
            val next = ranges.getOrNull(n + 1)?.let(text::substring)
            ProfileSentence(said, label, isOpen(before), next != null && (next.startsWith("(") || TAKES_BACK.containsMatchIn(next)), cutOf(text, ranges, n, lineStart))
        }
    }

    /** "Brother" or "My flatmate" on its own line with more below it. "I like tea" and "Allergic to nuts" say something themselves. */
    private fun isShortHeading(said: String, before: String, text: String, last: Int): Boolean =
        before.isBlank() && text.substring(last + 1).isNotBlank() && said.split(' ').size <= MAX_HEADING_WORDS &&
            !MARK.containsMatchIn(said) && !VERB.containsMatchIn(said)

    /** [text] without [cuts], which are sentences of this same text. The rest is as the user wrote it. */
    fun without(text: String, cuts: List<ProfileSentence>): String {
        val out = StringBuilder(text)
        cuts.map { it.cut }.distinct().sortedByDescending { it.first }.forEach { c ->
            if (c.first < out.length) out.delete(c.first, (c.last + 1).coerceAtMost(out.length))
        }
        return out.toString()
    }

    /** As [without], for a text that may differ from the one [removed] come from: only the same sentence in the same surroundings goes. */
    fun withoutLike(text: String, removed: List<ProfileSentence>): String =
        without(text, sentences(text).filter { s -> removed.any(s::isLike) })

    /** What goes with sentence [n]: the gap to the next one, or its whole line with the bullet when it stands alone on it. */
    private fun cutOf(text: String, ranges: List<IntRange>, n: Int, lineStart: Int): IntRange {
        val r = ranges[n]
        val lineEnd = text.indexOf('\n', r.last + 1).let { if (it < 0) text.length else it }
        val next = ranges.getOrNull(n + 1)?.takeIf { it.first < lineEnd }
        val previous = ranges.getOrNull(n - 1)?.takeIf { it.last >= lineStart }
        return when {
            next != null -> r.first until next.first
            previous != null -> previous.last + 1..r.last
            lineEnd < text.length -> lineStart..lineEnd
            else -> (lineStart - 1).coerceAtLeast(0) until lineEnd
        }
    }

    private fun rangesIn(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var start = -1
        var at = 0
        fun end(last: Int) {
            if (start in 0..last) ranges += start..last
            start = -1
        }
        for (line in text.split('\n')) {
            val bullet = BULLET.find(line)
            val first = bullet?.range?.last?.plus(1) ?: line.indexOfFirst { !it.isWhitespace() }
            if (line.isBlank() || first < 0 || first >= line.length) {
                if (start >= 0) end(text.lastNonBlankBefore(at))
            } else {
                // The line above ended without a stop, and this one goes on in lower case.
                if (start >= 0 && (bullet != null || !line[first].isLowerCase())) end(text.lastNonBlankBefore(at))
                if (start < 0) start = at + first
                for (stop in STOP.findAll(line, first)) {
                    val next = (stop.range.last + 1..line.lastIndex).firstOrNull { !line[it].isWhitespace() }
                    val isShort = stop.value == "." && NO_STOP.containsMatchIn(line.substring(0, stop.range.first))
                    if (next != null && (isShort || line[next].isLowerCase())) continue
                    end(at + stop.range.last)
                    if (next != null) start = at + next
                }
            }
            at += line.length + 1
        }
        if (start >= 0) end(text.lastNonBlankBefore(text.length))
        return ranges
    }

    private fun String.lastNonBlankBefore(end: Int): Int = (end - 1 downTo 0).firstOrNull { !this[it].isWhitespace() } ?: -1

    private fun isOpen(before: String): Boolean =
        before.count { it == '"' } % 2 == 1 || before.count { it == '\u201C' } > before.count { it == '\u201D' } ||
            before.count { it == '(' } > before.count { it == ')' }
}

/**
 * The sentences forgets removed from the profile in this process (#3009). A profile save runs the model for seconds, with
 * the text as it was before; it takes out what was removed meanwhile, so it cannot put the fact back.
 */
object ProfileRemovals {
    private val removed = CopyOnWriteArrayList<ProfileSentence>()

    fun count(): Int = removed.size

    fun since(count: Int): List<ProfileSentence> = removed.toList().drop(count)

    /** Called last in the forget's transaction. */
    internal fun add(sentences: List<ProfileSentence>) {
        removed.addAll(sentences)
    }
}
