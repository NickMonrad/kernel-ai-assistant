package com.kernel.ai.feature.chat

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pre-#2322 scanner, kept verbatim as the oracle for the equivalence tests. Its linear code-range lookup is
 * quadratic on span-dense text; it is used only to compare outputs, never in production.
 */
private object LegacySystemTagStrip {
    private val SYSTEM_TAG_PAIRED_REGEX = Regex(
        "<(think|thought|thinking|[a-z]+_[a-z_]*)(?:\\s[^>]*)?>.*?</\\1>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private val SYSTEM_TAG_SELF_CLOSING_REGEX = Regex("</?[a-z][a-z_]*/?>")

    /**
     * An inline code span: a backtick run closed by a run of the same length, within one paragraph.
     * Matched only inside a code-free segment of the text, so it never reaches into a fence.
     */
    private val INLINE_CODE_SPAN_PATTERN = Regex(
        "(?<!`)(`+)(?!`)(?:(?!\\n[ \\t]*\\n)[\\s\\S])+?(?<!`)\\1(?!`)",
    ).toPattern()

    /**
     * Index ranges of fenced code blocks in [text], ascending. A fence opens on a line with three or more
     * backticks after any indentation, followed only by an optional word and whitespace (the info string that
     * FENCED_START_REGEX accepts), so a line such as ```` ```<b>``` ```` is prose. It closes on a later line
     * whose backtick run is at least as long and is followed only by whitespace (FENCED_END_REGEX), so a ```
     * line inside a ```` fence does not close it. An unclosed fence runs to the end of [text].
     */
    private fun fencedCodeRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var fenceStart = 0
        var fenceTicks = 0
        var lineStart = 0
        while (lineStart < text.length) {
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            var runStart = lineStart
            while (runStart < lineEnd && (text[runStart] == ' ' || text[runStart] == '\t')) runStart++
            var runEnd = runStart
            while (runEnd < lineEnd && text[runEnd] == '`') runEnd++
            val ticks = runEnd - runStart
            if (fenceTicks == 0) {
                if (ticks >= 3 && isFenceInfo(text, runEnd, lineEnd)) {
                    fenceStart = lineStart
                    fenceTicks = ticks
                }
            } else if (ticks >= fenceTicks && isBlank(text, runEnd, lineEnd)) {
                ranges += fenceStart until lineEnd
                fenceTicks = 0
            }
            lineStart = lineEnd + 1
        }
        if (fenceTicks > 0) ranges += fenceStart until text.length
        return ranges
    }

    /** ASCII `\w`, the class FENCED_START_REGEX uses. Kotlin's default `Regex` is not Unicode-aware. */
    private fun isAsciiWordChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    /** Java `\s`: space, tab, line feed, vertical tab, form feed, carriage return. */
    private fun isRegexSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    /** Whether `text[from, to)` is `\w*\s*`, the rest of a fence opener line. */
    private fun isFenceInfo(text: String, from: Int, to: Int): Boolean {
        var i = from
        while (i < to && isAsciiWordChar(text[i])) i++
        while (i < to && isRegexSpace(text[i])) i++
        return i == to
    }

    /** Whether `text[from, to)` is only whitespace, the rest of a fence closer line. */
    private fun isBlank(text: String, from: Int, to: Int): Boolean = (from until to).all { isRegexSpace(text[it]) }

    /** Adds the inline code spans found in `text[from, to)` to [ranges]. */
    private fun addInlineCodeRanges(text: String, from: Int, to: Int, ranges: MutableList<IntRange>) {
        if (from >= to) return
        val matcher = INLINE_CODE_SPAN_PATTERN.matcher(text)
        matcher.region(from, to)
        while (matcher.find()) ranges += matcher.start() until matcher.end()
    }

    /** Index ranges of all code in [text], ascending and disjoint: fenced blocks, then inline spans outside them. */
    private fun codeRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var segmentStart = 0
        for (fence in fencedCodeRanges(text)) {
            addInlineCodeRanges(text, segmentStart, fence.first, ranges)
            ranges += fence
            segmentStart = fence.last + 1
        }
        addInlineCodeRanges(text, segmentStart, text.length, ranges)
        return ranges
    }

    /**
     * Removes the paired routing blocks of [text], scanned on the raw text. A match that starts inside code
     * is skipped and the search resumes after that code. Any other match is removed through its lazy close.
     */
    private fun removePairedRoutingBlocks(text: String): String {
        val codeRanges = codeRanges(text)
        val kept = StringBuilder(text.length)
        var copied = 0
        var searchFrom = 0
        while (true) {
            val match = SYSTEM_TAG_PAIRED_REGEX.find(text, searchFrom) ?: break
            val code = codeRanges.firstOrNull { match.range.first in it }
            if (code != null) {
                searchFrom = code.last + 1
                continue
            }
            kept.append(text, copied, match.range.first)
            copied = match.range.last + 1
            searchFrom = copied
        }
        return kept.append(text, copied, text.length).toString()
    }

    /**
     * Strips routing artefacts from [text], skipping code on both passes. Lone self-closing or closing tags
     * are removed only outside code. The code ranges are recomputed after the paired removal, because
     * removing a block can join or split backtick runs. The result is trimmed last, as before code masking.
     */
    fun strip(text: String): String {
        val withoutBlocks = removePairedRoutingBlocks(text)
        val codeRanges = codeRanges(withoutBlocks)
        return SYSTEM_TAG_SELF_CLOSING_REGEX
            .replace(withoutBlocks) { tag -> if (codeRanges.any { tag.range.first in it }) tag.value else "" }
            .trim()
    }
}

/**
 * The #2322 rules as a naive scan, the oracle for inputs with a run of four or more backticks. Code is a per-index
 * mask rebuilt for every query. Its fence closer is the AND of two readings of a closing line: exactly three
 * backticks, and three or more. [exactCloserOnly] keeps only the exactly-three reading, the rule before the closer
 * fix. Fence roles are those of [stripSystemTags]: an opener is exactly three backticks followed by an optional word
 * and whitespace, and a closer is followed only by whitespace.
 */
private object ReferenceSystemTagStrip {
    private val PAIRED = Regex(
        "<(think|thought|thinking|[a-z]+_[a-z_]*)(?:\\s[^>]*)?>.*?</\\1>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private val SELF_CLOSING = Regex("</?[a-z][a-z_]*/?>")

    private val INFO = Regex("[A-Za-z0-9_]*[ \\t\\u000B\\u000C\\r]*")

    private val INLINE_SPAN = Regex("(?<!`)(`{1,3})(?!`)(?:(?!\\n[ \\t]*\\n)[\\s\\S])+?(?<!`)\\1(?!`)")

    private fun fenceRanges(text: String, exactCloserOnly: Boolean): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var open = -1
        var lineStart = 0
        for (line in text.split('\n')) {
            val lineEnd = lineStart + line.length
            val rest = line.trimStart(' ', '\t')
            val ticks = rest.takeWhile { it == '`' }.length
            val after = rest.substring(ticks)
            if (open < 0) {
                if (ticks == 3 && INFO.matches(after)) open = lineStart
            } else if ((if (exactCloserOnly) ticks == 3 else ticks >= 3) && after.all { it in " \t\u000B\u000C\r" }) {
                ranges += open until lineEnd
                open = -1
            }
            lineStart = lineEnd + 1
        }
        if (open >= 0) ranges += open until text.length
        return ranges
    }

    private fun spans(text: String, from: Int, to: Int): List<IntRange> =
        INLINE_SPAN.findAll(text.substring(from, to)).map { (from + it.range.first)..(from + it.range.last) }.toList()

    /** Code mask of one closing reading: its fenced blocks, then inline spans outside them. */
    private fun readingMask(text: String, exactCloserOnly: Boolean): BooleanArray {
        val mask = BooleanArray(text.length)
        var segmentStart = 0
        for (fence in fenceRanges(text, exactCloserOnly)) {
            spans(text, segmentStart, fence.first).forEach { span -> span.forEach { mask[it] = true } }
            fence.forEach { mask[it] = true }
            segmentStart = fence.last + 1
        }
        spans(text, segmentStart, text.length).forEach { span -> span.forEach { mask[it] = true } }
        return mask
    }

    /** Code mask of [text]: the AND of the exactly-three reading and, unless [exactCloserOnly], the wide reading. */
    private fun codeMask(text: String, exactCloserOnly: Boolean): BooleanArray {
        val narrow = readingMask(text, exactCloserOnly = true)
        if (exactCloserOnly) return narrow
        val wide = readingMask(text, exactCloserOnly = false)
        return BooleanArray(text.length) { narrow[it] && wide[it] }
    }

    fun strip(text: String, exactCloserOnly: Boolean = false): String {
        val kept = StringBuilder()
        var copied = 0
        var from = 0
        val mask = codeMask(text, exactCloserOnly)
        while (true) {
            val match = PAIRED.find(text, from) ?: break
            if (mask[match.range.first]) {
                from = match.range.first + 1
                continue
            }
            kept.append(text, copied, match.range.first)
            copied = match.range.last + 1
            from = copied
        }
        val stripped = kept.append(text, copied, text.length).toString()
        val code = codeMask(stripped, exactCloserOnly)
        return SELF_CLOSING.replace(stripped) { tag -> if (code[tag.range.first]) tag.value else "" }.trim()
    }
}

/**
 * Output of [stripSystemTags] must equal the pre-#2322 scanner for every input without a run of four or more
 * backticks. Inputs with such a run are checked against [ReferenceSystemTagStrip], the #2322 rules as a naive scan.
 */
class MarkdownSystemTagStripEquivalenceTest {
    private val representative = listOf(
        "Edmund Hillary <i>and</i> Tenzing Norgay summited Everest.",
        "<think>internal reasoning</think>Kia ora.",
        "<tool_call>call:set_timer{duration:5}</tool_call>Done.",
        "x<y and a>b, 2 < 3 and 5 > 4",
        "Use `</div>` to close and ``a `</b>` c``",
        "<think>plan</think>\n```\n</div>\n```\n<thought>x</thought>",
        "Para `one\n\nPara two <think>s</think> `x`",
        "```\n```\n<think>secret</think>Done\n```\nx\n```",
        "```<b>``` is bold html\n<think>secret</think>Answer",
        "- item\n  ```kotlin\n<think>secret</think>\n  ```\nAnswer",
        "```\na\n```kotlin\n<think>secret</think>\n```\nAnswer",
        "```\n<b>x</b>",
        "Use `<br>` and <br>",
        "a \uE0007\uE001 b <tool_call>x</tool_call>",
        "\n  trimmed  \n",
    )

    private val tokens = listOf(
        "`", "``", "```", "````", "<", ">", "</", "/>", "<think>", "</think>", "<thought>", "</thought>", "<b>", "</b>",
        "<i>", "</i>", "<br>", "<tool_call>", "</tool_call>", "<a_b>", "</a_b>", "\n", "\n\n", " ", "\t", "a", "x",
        "\uE000", "{", "}",
    )

    private fun fuzzInputs(seed: Long, count: Int): List<String> {
        val random = Random(seed)
        return List(count) {
            buildString { repeat(random.nextInt(1, 60)) { append(tokens[random.nextInt(tokens.size)]) } }
        }
    }

    private val lineTokens = listOf(
        "```", "```kotlin", "````", "`````", "````md", "<think>s</think>", "<b>x</b>", "a `b` c", "", "\t```",
    )

    private fun lineFuzzInputs(seed: Long, count: Int): List<String> {
        val random = Random(seed)
        return List(count) {
            val separator = if (random.nextBoolean()) "\n" else "\r\n"
            List(random.nextInt(1, 12)) { lineTokens[random.nextInt(lineTokens.size)] }.joinToString(separator)
        }
    }

    private fun spanDense(): String = buildString {
        for (i in 0 until 4_800) {
            append("ab `<b>xyz</b>` ")
            if (i % 500 == 0) append("<think>plan ").append(i).append("</think>")
        }
    }

    @Test
    fun `representative inputs match the pre-change scanner`() {
        representative.forEach { input ->
            assertEquals(LegacySystemTagStrip.strip(input), stripSystemTags(input), input)
        }
    }

    @Test
    fun `span-dense 80 KB reply matches the pre-change scanner`() {
        val input = spanDense()
        assertTrue(input.length in 60_000..100_000)
        assertEquals(LegacySystemTagStrip.strip(input), stripSystemTags(input))
    }

    @Test
    fun `seeded random inputs match the pre-change scanner`() {
        fuzzInputs(seed = 2322L, count = 3_000).filterNot { it.contains("````") }.forEach { input ->
            assertEquals(LegacySystemTagStrip.strip(input), stripSystemTags(input), "input=${input.replace("\n", "\\n")}")
        }
    }

    @Test
    fun `line-structured inputs with four-backtick closers match the #2322 reference rules`() {
        val inputs = lineFuzzInputs(seed = 2324L, count = 3_000)
        assertTrue(
            inputs.count { ReferenceSystemTagStrip.strip(it) != ReferenceSystemTagStrip.strip(it, exactCloserOnly = true) } > 100,
        )
        inputs.forEach { input ->
            assertEquals(ReferenceSystemTagStrip.strip(input), stripSystemTags(input), "input=${input.replace("\n", "\\n")}")
        }
    }

    @Test
    fun `text without a less-than sign is only trimmed`() {
        val code = "```\n`a` ``b``\n```"
        assertEquals(code, stripSystemTags(code))
        assertEquals(code, stripSystemTags("  $code \n"))
    }
}
