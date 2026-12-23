package com.kernel.ai.core.memory.profile

import java.util.concurrent.CopyOnWriteArrayList

/**
 * One sentence of the user profile (#3009). [text] has no bullet. [label] is what the sentence stands under: the text before
 * a colon, on its own line or on the heading line above, or null. [isEnclosed]: a quote or bracket opened before it.
 */
data class ProfileSentence(val text: String, val label: String?, val isEnclosed: Boolean, internal val cut: IntRange)

/** Splits and cuts the profile text without changing any other character of it (#3009). */
object ProfileText {
    private val BULLET = Regex("^\\s*(?:[-*•–]|\\d{1,2}[.)])\\s+")

    /** A stop, then a space or the end. "Dr. Patel" and "J. Smith" do not end a sentence. */
    private val STOP = Regex("[.!?]+(?=\\s|$)")
    private val NO_STOP = Regex("(?:^|\\s)(?:dr|mr|mrs|ms|st|jr|sr|prof|\\p{L})$", RegexOption.IGNORE_CASE)
    private val COLON = Regex(":(?=\\s|$)")

    fun sentences(text: String): List<ProfileSentence> {
        val found = mutableListOf<ProfileSentence>()
        var lineStart = 0
        var heading: String? = null
        for (line in text.split('\n')) {
            val first = BULLET.find(line)?.range?.last?.plus(1) ?: line.indexOfFirst { !it.isWhitespace() }
            if (first < 0 || line.isBlank()) {
                heading = null
            } else {
                val ranges = rangesIn(line, first)
                for (r in ranges) {
                    val before = line.substring(first, r.first)
                    val own = COLON.findAll(before).lastOrNull()?.let { before.substring(0, it.range.first) }
                    // The only sentence of its line takes the whole line with it, so no empty bullet stays.
                    val cut = when {
                        ranges.size == 1 -> if (lineStart + line.length < text.length) 0..line.length else -1 until line.length
                        r == ranges.last() -> ranges[ranges.size - 2].last + 1..r.last
                        else -> r.first until ranges[ranges.indexOf(r) + 1].first
                    }
                    val start = (lineStart + cut.first).coerceAtLeast(0)
                    found += ProfileSentence(line.substring(r), own ?: heading, isOpen(before), start..lineStart + cut.last)
                }
                line.trimEnd().takeIf { it.endsWith(':') }?.let { heading = it.substring(first.coerceAtMost(it.length - 1), it.length - 1) }
            }
            lineStart += line.length + 1
        }
        return found
    }

    /** [text] without every sentence that is one of [sentences]. The rest is as the user wrote it. */
    fun without(text: String, sentences: Collection<String>): String {
        val out = StringBuilder(text)
        sentences(text).filter { it.text in sentences }.asReversed().forEach { s ->
            if (s.cut.first < out.length) out.delete(s.cut.first, (s.cut.last + 1).coerceAtMost(out.length))
        }
        return out.toString()
    }

    private fun rangesIn(line: String, first: Int): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var start = first
        for (stop in STOP.findAll(line, first)) {
            if (stop.value == "." && NO_STOP.containsMatchIn(line.substring(start, stop.range.first))) continue
            ranges += start..stop.range.last
            start = (stop.range.last + 1..line.lastIndex).firstOrNull { !line[it].isWhitespace() } ?: return ranges
        }
        ranges += start..line.trimEnd().lastIndex
        return ranges
    }

    private fun isOpen(before: String): Boolean =
        before.count { it == '"' } % 2 == 1 || before.count { it == '\u201C' } > before.count { it == '\u201D' } ||
            before.count { it == '(' } > before.count { it == ')' }
}

/**
 * The sentences forgets removed from the profile in this process (#3009). A profile save runs the model for seconds, with
 * the text as it was before; it takes out what was removed meanwhile, so it cannot put the fact back.
 */
object ProfileRemovals {
    private val removed = CopyOnWriteArrayList<String>()

    fun count(): Int = removed.size

    fun since(count: Int): List<String> = removed.toList().drop(count)

    /** Called last in the forget's transaction. */
    internal fun add(sentences: List<String>) {
        removed.addAll(sentences)
    }
}
