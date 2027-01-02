package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.CalendarEventRequest
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.STATE_NOT_KEPT
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.PlayAsChat
import com.kernel.ai.core.skills.WeatherRemark
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.skills.natives.MoreOfTheSame
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.voice.SpeechLinkText
import com.kernel.ai.core.voice.SpeechCardText
import com.kernel.ai.core.voice.SpeechTerminalPunctuation
import com.kernel.ai.core.skills.RawToolCallNames
import com.kernel.ai.core.skills.isFactualWikipediaQuestion
import com.kernel.ai.core.voice.PronunciationWords
import com.kernel.ai.feature.chat.model.ToolCallInfo
import java.text.Normalizer
import java.util.regex.Pattern

/**
 * Converts LaTeX expressions to Unicode and strips Markdown syntax,
 * producing clean plain text suitable for clipboard output.
 */
internal fun stripMarkdownForClipboard(text: String): String =
    stripMarkdown(convertLatexToUnicode(text))

/**
 * Formats a conversation for the clipboard ("Copy conversation"). User/assistant message content
 * is markdown-stripped for readability. When [includeThinking] / [includeToolCalls] are enabled
 * (#1024), the assistant's thinking blocks and tool-call request/result payloads are appended
 * verbatim (NOT markdown-stripped — debugging needs the raw text/JSON). With both flags off the
 * output is identical to the plain transcript.
 */
internal fun formatConversationForClipboard(
    messages: List<ChatMessage>,
    includeThinking: Boolean,
    includeToolCalls: Boolean,
): String = messages.joinToString("\n") { msg ->
    when (msg.role) {
        ChatMessage.Role.USER -> "You: ${stripMarkdownForClipboard(msg.content)}"
        ChatMessage.Role.ASSISTANT -> {
            val blocks = mutableListOf<String>()
            if (includeThinking && !msg.thinkingText.isNullOrBlank()) {
                blocks += "[Thinking]\n${msg.thinkingText.trim()}\n[End Thinking]"
            }
            if (includeToolCalls && msg.toolCall != null) {
                blocks += formatToolCallForClipboard(msg.toolCall)
            }
            if (blocks.isEmpty()) {
                "Jandal: ${stripMarkdownForClipboard(msg.content)}"
            } else {
                buildString {
                    append("Jandal:")
                    blocks.forEach { append('\n').append(it) }
                    if (msg.content.isNotBlank()) {
                        append('\n').append(stripMarkdownForClipboard(msg.content))
                    }
                }
            }
        }
    }
}

private fun formatToolCallForClipboard(toolCall: ToolCallInfo): String = buildString {
    val status = if (toolCall.isSuccess) "success" else "failed"
    append("[Tool Call: ${toolCall.skillName} — $status]")
    if (toolCall.requestJson.isNotBlank()) append("\nRequest: ${toolCall.requestJson.trim()}")
    if (toolCall.resultText.isNotBlank()) append("\nResult: ${toolCall.resultText.trim()}")
    append("\n[End Tool Call]")
}

/**
 * Returns [text] truncated to at most [maxSentences] sentences (split at `.`, `!`, `?`).
 * If [maxSentences] is 0 or negative the full [text] is returned unchanged (unlimited).
 * If [text] contains fewer than [maxSentences] sentence-ending boundaries the full text
 * is returned so short responses are never cut off.
 */
private val KNOWN_ABBREV = setOf(
    "dr", "mr", "mrs", "ms", "prof", "jr", "sr", "vs", "etc",
    // NZ/AU street and place forms: "Mt. Ruapehu", "Great North Rd. Ponsonby".
    "st", "rd", "ave", "pl", "cres", "hwy", "tce", "ln", "blvd", "ct", "rte", "pde", "cct", "ste", "mt",
)
private val INITIALS_REGEX = Regex("""([A-Za-z]\.)+""")  // matches "U.S.", "e.g.", "i.e."
private val CAPITAL_INITIALS_REGEX = Regex("""([A-Z]\.)+""")  // "B.", "U.S."; not "e.g."

// Quotes and brackets can open a token: "(Dr." and "\"Mt." are still the abbreviation.
private fun isAbbreviationFragment(fragment: String): Boolean {
    val trimmed = fragment.trim().trimStart('(', '[', '"', '\'')
    if (trimmed.contains(' ')) return false          // multi-word — never an abbreviation fragment
    val withoutTrailingPunct = trimmed.trimEnd('.', '!', '?', '"', '\'', ')')
    return withoutTrailingPunct.lowercase() in KNOWN_ABBREV ||
           INITIALS_REGEX.matches(withoutTrailingPunct + ".")
}

/** True when the `.` at [periodIndex] closes a known abbreviation (`a.m.`, `Dr.`, `e.g.`), not a sentence. */
private fun endsWithAbbreviation(text: String, periodIndex: Int): Boolean {
    var start = periodIndex
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    return isAbbreviationFragment(text.substring(start, periodIndex + 1))
}

/**
 * True when the `.` at [periodIndex] ends a capital initial (`option B.`, `the U.S.`) that
 * closes a sentence: the next word starts with a capital and is not an initial, and the word
 * before the initial is not an initial (`J. R. R. Tolkien` never splits inside the name).
 * Limitation: a name such as "John F. Kennedy" splits after "F." because "Kennedy" looks like a new sentence.
 */
private fun endsInitialSentence(text: String, periodIndex: Int): Boolean {
    var start = periodIndex
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    val token = text.substring(start, periodIndex + 1).trimStart('(', '[', '"', '\'')
    if (!CAPITAL_INITIALS_REGEX.matches(token)) return false

    val nextWord = Regex("""\S+""").find(text, periodIndex + 1)?.takeIf { match ->
        match.range.first > periodIndex + 1      // a whitespace must separate the period and the word
    }?.value ?: return false
    if (!nextWord[0].isUpperCase() || Regex("""[A-Z]\.""").matches(nextWord.take(2))) return false

    var prevEnd = start
    while (prevEnd > 0 && text[prevEnd - 1].isWhitespace()) prevEnd--
    var prevStart = prevEnd
    while (prevStart > 0 && !text[prevStart - 1].isWhitespace()) prevStart--
    val prev = text.substring(prevStart, prevEnd).trimStart('(', '[', '"', '\'')
    return !INITIALS_REGEX.matches(prev)
}

internal fun truncateForSpeech(text: String, maxSentences: Int): String {
    if (maxSentences <= 0) return text
    val sentenceRegex = Regex("""[^.!?]*[.!?]["')]*""")
    val fragments = sentenceRegex.findAll(text).map { it.value }.toList()
    // Only merge fragments that are known abbreviations (Dr., Mr., e.g., U.S.) forward into
    // the next fragment. Single-word complete sentences like "Sure." or "Yes." are real
    // sentence boundaries and must NOT be merged.
    val sentences = buildList {
        var pending = ""
        for (fragment in fragments) {
            if (isAbbreviationFragment(fragment)) {
                pending += fragment
            } else {
                add(pending + fragment)
                pending = ""
            }
        }
        // Any trailing pending text (abbreviation at very end of input) is its own entry.
        if (pending.isNotEmpty()) add(pending)
    }
    if (sentences.isEmpty() || sentences.size <= maxSentences) return text
    return sentences.take(maxSentences).joinToString("").trimEnd()
}

internal fun normalizeChatTextForSpeech(text: String): String =
    stripMarkdownForClipboard(SpeechLinkText.strip(text))
        .replace(Regex("""(?m)^\s*[-*_]{1,3}\s*$"""), "")  // thematic break / standalone dividers (***, ---, *, lone *)
        .replace(Regex("""\r?\n\s*\d+\.\s+"""), ". ")   // numbered list item boundary → sentence break
        .replace(Regex("""(?m)^\s*\d+\.\s+"""), "")      // strip leading numbered marker at start
        .replace(Regex("""(?m)^\s*[-*•]\s*"""), "")       // strip bullet markers at line start (lone * has no trailing ws)
        .let(SpeechCardText::speakable)                   // card separators (incl. spaced ·) and line breaks, before the bullet rule drops ·
        .replace(Regex("""[•‣◦∙⋅]\s*"""), "")           // strip any remaining inline bullet chars
        .let(::normalizeFractionsForSpeech)               // expand fractions/units before pronunciation overrides
        .replace(Regex("""(?<!\d):(?!\d)(?!//)\s*"""), ". ")   // non-numeric colons → sentence break (preserves ://)
        .replace(Regex("""(?<=\d)\s*[–—]\s*(?=\d)"""), "–")    // number ranges (1–7, 1—7) keep an en dash for Sherpa's numberRange
        .replace(Regex("""\s*(?:(?<!\d)[—–]|[—–](?!\d))\s*"""), ", ")   // other em/en dashes → natural comma pause
        .replace(Regex("""\s*(?:\r?\n){2,}\s*"""), ". ")
        .replace(Regex("""\s*\r?\n\s*"""), ". ")
        .replace(Regex("""\s+"""), " ")
        .replace(Regex("""\.{2,}"""), ".")    // collapse consecutive dots (.., ...) from compound transforms
        .replace(Regex("""\.\s+\."""), ".")   // collapse ". ." spaced artifacts from compound transforms
        .let(::applySpeechPronunciationOverrides)
        .trimStart('.')   // strip leading period artifacts (read by espeak as "dot")
        .trim()

internal fun finalizeChatTextForSpeech(text: String): String =
    shapeSpeechChunkForPlayback(
        text = normalizeChatTextForSpeech(text),
        boundaryType = SpeechChunkBoundaryType.FORCED,
    )

internal fun popNextStreamingSpeechChunk(
    buffer: StringBuilder,
    minChunkLength: Int = 72,
    preferredChunkLength: Int = 180,
    force: Boolean = false,
): String? {
    if (buffer.isEmpty()) return null
    val raw = buffer.toString()
    val boundary = findSpeechChunkBoundary(
        text = raw,
        minChunkLength = minChunkLength,
        preferredChunkLength = preferredChunkLength,
        force = force,
    )
    if (boundary == null || boundary.index <= 0) return null

    val chunk = raw.substring(0, boundary.index)
    buffer.delete(0, boundary.index)
    return normalizeChatTextForSpeech(chunk)
        .takeIf { it.isNotBlank() }
        ?.let { shapeSpeechChunkForPlayback(it, boundary.type) }
        ?.takeIf { it.isNotBlank() }
}

private data class SpeechChunkBoundary(
    val index: Int,
    val type: SpeechChunkBoundaryType,
)

internal enum class SpeechChunkBoundaryType {
    STRONG,
    SOFT,
    WHITESPACE,
    FORCED,
}

private data class SpeechPronunciationRule(
    val pattern: Regex,
    val replacement: String,
)

// Contractions first — must precede bare \bI\b to avoid partial substitution.
private val PRONOUN_LITERAL_RULES: List<Pair<Regex, String>> = listOf(
    Regex("""\bI'm\b""") to "you're",
    Regex("""\bI've\b""") to "you've",
    Regex("""\bI'll\b""") to "you'll",
    Regex("""\bI'd\b""") to "you'd",
    Regex("""\bI\b""") to "you",
)

// Case-preserving rules: "My" → "Your", "MY" → "YOUR", "my" → "your".
private val PRONOUN_CASE_PRESERVING_RULES: List<Pair<Regex, String>> = listOf(
    Regex("""\bmy\b""", RegexOption.IGNORE_CASE) to "your",
    Regex("""\bmine\b""", RegexOption.IGNORE_CASE) to "yours",
    Regex("""\bmyself\b""", RegexOption.IGNORE_CASE) to "yourself",
)

/**
 * Converts first-person pronouns to second-person so echoed user phrases sound natural
 * when spoken back by TTS (e.g. "my wife" → "your wife", "I" → "you").
 *
 * Apply only to the TTS path — never to displayed text.
 */
internal fun normalisePronounsForTts(text: String): String {
    val afterLiteral = PRONOUN_LITERAL_RULES.fold(text) { current, (pattern, replacement) ->
        pattern.replace(current, replacement)
    }
    return PRONOUN_CASE_PRESERVING_RULES.fold(afterLiteral) { current, (pattern, replacement) ->
        pattern.replace(current) { match -> matchCase(match.value, replacement) }
    }
}

private val speechPronunciationRules = listOf(
    SpeechPronunciationRule(
        pattern = Regex("""\bkia\s+ora\b""", RegexOption.IGNORE_CASE),
        replacement = "keeorah",
    ),
    SpeechPronunciationRule(
        pattern = Regex("""\bm(?:ō|o)rena\b""", RegexOption.IGNORE_CASE),
        replacement = "moh-reh-nah",
    ),
    SpeechPronunciationRule(
        pattern = Regex("""(?<![a-zA-Z-])aye(?![a-zA-Z-])""", RegexOption.IGNORE_CASE),
        replacement = "A",
    ),
)

private fun findSpeechChunkBoundary(
    text: String,
    minChunkLength: Int,
    preferredChunkLength: Int,
    force: Boolean,
): SpeechChunkBoundary? {
    if (text.isBlank()) {
        return if (force) {
            SpeechChunkBoundary(index = text.length, type = SpeechChunkBoundaryType.FORCED)
        } else {
            null
        }
    }
    if (force) {
        return SpeechChunkBoundary(index = text.length, type = SpeechChunkBoundaryType.FORCED)
    }

    // Scan forward and return at the FIRST suitable boundary rather than the last.
    // The previous forEachIndexed approach kept overwriting boundary positions and returned
    // the last sentence end in the buffer — causing the entire text (e.g. 3000+ chars) to
    // be returned as one chunk instead of the first sentence (~150 chars).
    var softBoundary = -1
    var whitespaceBoundary = -1

    for (index in text.indices) {
        val char = text[index]

        // Boundaries that would cut a time, price or number in two are skipped, so the chunk falls
        // back to an earlier boundary (usually the whitespace before the value) or waits for more text.
        if (char.isWhitespace() && !splitsStructuredValue(text, index + 1)) {
            whitespaceBoundary = index + 1
        }
        when (char) {
            '.', '!', '?' -> {
                val next = text.getOrNull(index + 1)
                if (next == null || next.isWhitespace() || next == '"' || next == '\'' || next == ')') {
                    val boundary = index + 1
                    if (boundary >= minChunkLength && !splitsStructuredValue(text, boundary) &&
                        !(char == '.' && endsWithAbbreviation(text, index) && !endsInitialSentence(text, index))
                    ) {
                        return SpeechChunkBoundary(index = boundary, type = SpeechChunkBoundaryType.STRONG)
                    }
                }
            }
            '\n' -> {
                val boundary = index + 1
                if (boundary >= minChunkLength) {
                    return SpeechChunkBoundary(index = boundary, type = SpeechChunkBoundaryType.STRONG)
                }
            }
            ',', ';', ':' -> {
                if (!splitsStructuredValue(text, index + 1)) {
                    softBoundary = index + 1
                }
            }
        }

        // Past preferred length: accept the best soft or whitespace boundary we have so far.
        // Prefer SOFT only if it's at least as recent as the last whitespace; otherwise a stale
        // early comma would be chosen over a whitespace boundary much closer to preferredChunkLength.
        if (index + 1 >= preferredChunkLength) {
            if (softBoundary >= minChunkLength && softBoundary >= whitespaceBoundary) {
                return SpeechChunkBoundary(index = softBoundary, type = SpeechChunkBoundaryType.SOFT)
            }
            if (whitespaceBoundary >= minChunkLength) {
                return SpeechChunkBoundary(index = whitespaceBoundary, type = SpeechChunkBoundaryType.WHITESPACE)
            }
            if (softBoundary >= minChunkLength) {
                return SpeechChunkBoundary(index = softBoundary, type = SpeechChunkBoundaryType.SOFT)
            }
        }
    }

    return null
}

// A digit followed by a separator that may continue the number: "8:" | "00", "$1," | "200", "$49." | "95".
private val NUMBER_SEPARATOR_TAIL: Pattern = Pattern.compile("""\d[.,:]$""")
// A clock time that an am/pm suffix may still follow: "7:30" | "a.m.".
private val CLOCK_TIME_TAIL: Pattern = Pattern.compile("""\d:\d{2}\s*$""")
// A clock time with a partial meridiem: "7:30 a." | "m.".
private val CLOCK_TIME_PARTIAL_MERIDIEM_TAIL: Pattern =
    Pattern.compile("""\d:\d{2}\s*[ap]\.?\s?$""", Pattern.CASE_INSENSITIVE)
// A meridiem after a clock time (am, pm, a.m., p.m.), or its start at the end of the buffer ("a.").
private val MERIDIEM_HEAD: Pattern =
    Pattern.compile("""(?:[ap]\.?\s?m(?![a-z])|[ap]\.?$)""", Pattern.CASE_INSENSITIVE)
// The rest of a meridiem after "a." / "p.".
private val MERIDIEM_REST_HEAD: Pattern = Pattern.compile("""m(?![a-z])""", Pattern.CASE_INSENSITIVE)
private const val STRUCTURED_VALUE_LOOKBEHIND = 16

/**
 * True when splitting [text] at [boundary] would cut a clock time (`H:MM` with optional am/pm),
 * a currency amount (`$`, `NZ$`, `US$`, `A$`) or a decimal/comma-grouped number in two.
 *
 * Speech normalisation downstream only reads these values correctly when they arrive whole. A
 * boundary at the very end of a streaming buffer that may still be mid-value is unsafe too: the
 * chunker then falls back to an earlier boundary or waits for more text.
 */
private fun splitsStructuredValue(text: String, boundary: Int): Boolean {
    if (boundary <= 0) return false
    val beforeStart = maxOf(0, boundary - STRUCTURED_VALUE_LOOKBEHIND)
    fun beforeEndsWith(pattern: Pattern): Boolean =
        pattern.matcher(text).region(beforeStart, boundary).find()

    if (beforeEndsWith(NUMBER_SEPARATOR_TAIL) && (boundary >= text.length || text[boundary].isDigit())) {
        return true
    }

    var next = boundary
    while (next < text.length && text[next].isWhitespace()) next++
    val restPending = next >= text.length
    fun restStartsWith(pattern: Pattern): Boolean =
        pattern.matcher(text).region(next, text.length).lookingAt()

    if (beforeEndsWith(CLOCK_TIME_TAIL) && (restPending || restStartsWith(MERIDIEM_HEAD))) return true
    return beforeEndsWith(CLOCK_TIME_PARTIAL_MERIDIEM_TAIL) && (restPending || restStartsWith(MERIDIEM_REST_HEAD))
}

/**
 * Expands common cooking fractions and unit abbreviations to spoken words so TTS does not
 * read "1/4 tsp" as "one slash four tee ess pee".
 *
 * Order of substitutions:
 * 1. Unicode fraction characters (½ ¼ ¾ ⅓ ⅔ ⅛)
 * 2. Mixed numbers — must run BEFORE simple fractions so "1 1/2" → "one and a half",
 *    not "1 half" via two separate replacements.
 * 3. Simple ASCII fractions (1/2, 1/4, 3/4, 1/3, 2/3, 1/8, 3/8, 1/16)
 * 4. Cooking unit abbreviations (tsp, tbsp) — whole-word, case-insensitive.
 *
 * Unknown fractions (e.g. 5/7, dates written as 15/3) are left untouched to avoid
 * false positives.
 */
private val MIXED_NUMBER_FRACTION_RULES: List<Pair<Regex, String>> = listOf(
    Regex("""\b(\d+)\s+1/2\b""") to "$1 and a half",
    Regex("""\b(\d+)\s+1/4\b""") to "$1 and a quarter",
    Regex("""\b(\d+)\s+3/4\b""") to "$1 and three quarters",
    Regex("""\b(\d+)\s+1/3\b""") to "$1 and one third",
    Regex("""\b(\d+)\s+2/3\b""") to "$1 and two thirds",
    Regex("""\b(\d+)\s+1/8\b""") to "$1 and one eighth",
    Regex("""\b(\d+)\s+3/8\b""") to "$1 and three eighths",
)

// Negative lookahead to prevent matching date-format strings (e.g. "2/3 May", "1/2/2024").
// Rejects: followed by "/" (full date like 2/3/2024) or a digit, or a space + month name.
private val DATE_GUARD = """(?![/\d]|\s+(?i:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\b)"""

private val SIMPLE_FRACTION_RULES: List<Pair<Regex, String>> = listOf(
    Regex("""\b1/2${DATE_GUARD}""") to "half",
    Regex("""\b1/4${DATE_GUARD}""") to "quarter",
    Regex("""\b3/4${DATE_GUARD}""") to "three quarters",
    Regex("""\b1/3${DATE_GUARD}""") to "one third",
    Regex("""\b2/3${DATE_GUARD}""") to "two thirds",
    Regex("""\b1/8${DATE_GUARD}""") to "one eighth",
    Regex("""\b3/8${DATE_GUARD}""") to "three eighths",
    Regex("""\b1/16${DATE_GUARD}""") to "one sixteenth",
)

private val UNIT_ABBREV_RULES: List<Pair<Regex, String>> = listOf(
    Regex("""\b[Tt]bsp\b""") to "tablespoon",
    Regex("""\b[Tt]sp\b""") to "teaspoon",
)

private fun normalizeFractionsForSpeech(text: String): String {
    // Step 1: Unicode fraction characters
    var result = text
        .replace("½", "half")
        .replace("¼", "quarter")
        .replace("¾", "three quarters")
        .replace("⅓", "one third")
        .replace("⅔", "two thirds")
        .replace("⅛", "one eighth")

    // Step 2: Mixed numbers (must precede simple fractions)
    result = MIXED_NUMBER_FRACTION_RULES.fold(result) { current, (pattern, replacement) ->
        pattern.replace(current, replacement)
    }

    // Step 3: Simple ASCII fractions
    result = SIMPLE_FRACTION_RULES.fold(result) { current, (pattern, replacement) ->
        pattern.replace(current, replacement)
    }

    // Step 4: Unit abbreviations
    result = UNIT_ABBREV_RULES.fold(result) { current, (pattern, replacement) ->
        pattern.replace(current, replacement)
    }

    return result
}

private fun applySpeechPronunciationOverrides(text: String): String =
    speechPronunciationRules.fold(text) { current, rule ->
        rule.pattern.replace(current) { match ->
            matchCase(match.value, rule.replacement)
        }
    }

private fun matchCase(source: String, replacement: String): String {
    val firstLetter = source.firstOrNull { it.isLetter() }
    return when {
        source.any { it.isLetter() } && source.filter(Char::isLetter).all(Char::isUpperCase) ->
            replacement.uppercase()
        firstLetter?.isUpperCase() == true ->
            replacement.replaceFirstChar { it.uppercase() }
        else -> replacement
    }
}

internal fun shapeSpeechChunkForPlayback(
    text: String,
    boundaryType: SpeechChunkBoundaryType,
): String {
    val normalized = text.trim()
    if (normalized.isBlank()) return ""
    if (hasTerminalPause(normalized)) return normalized

    return when (boundaryType) {
        SpeechChunkBoundaryType.WHITESPACE -> appendSpeechPause(normalized, ",")
        SpeechChunkBoundaryType.FORCED -> appendSpeechPause(normalized, ".")
        SpeechChunkBoundaryType.STRONG,
        SpeechChunkBoundaryType.SOFT -> normalized
    }
}

private fun hasTerminalPause(text: String): Boolean =
    SpeechTerminalPunctuation.endsWith(text, ".!?,;:")

private fun appendSpeechPause(text: String, punctuation: String): String {
    val trailingClosers = text.takeLastWhile { it in SpeechTerminalPunctuation.CLOSERS }
    if (trailingClosers.isEmpty()) return text + punctuation
    return text.removeSuffix(trailingClosers) + punctuation + trailingClosers
}

/**
 * Strips common Markdown syntax from text for plain-text clipboard output.
 */
internal fun stripMarkdown(text: String): String {
    return text
        .replace(Regex("""\*\*(.+?)\*\*"""), "$1")             // bold
        .replace(Regex("""\*(.+?)\*"""), "$1")                  // italic
        .replace(Regex("""`{1,3}([\s\S]*?)`{1,3}"""), "$1")    // code blocks/inline (preserves content)
        .replace(Regex("""#{1,6}\s"""), "")                      // headers
        .replace(Regex("""\[(.+?)\]\(.+?\)"""), "$1")           // links
        .trim()
}

private val RECALL_QUESTION_REGEX = Regex(
    """\bwhat\s+did\s+i\s+(?:say|ask|tell|mention)\b|\bwhat\s+(?:do\s+you\s+remember|did\s+we\s+(?:say|discuss|talk\s+about))\b|\b(?:do|did)\s+you\s+(?:still\s+)?remember\b|\bcan\s+you\s+recall\b""",
)
private val REMEMBER_ACTION_REGEX = Regex("""\bremember\b""")
private val NEGATED_CALL_REGEX =
    Regex("""\b(?:do\s+not|don't|never|cannot|can't|should\s+not|shouldn't|not\s+to)\s+call\b""")
private val CALL_ACTION_REGEX = Regex("""\bcall\s+""")
// Only verbs that start a command count: at the start, after "and/then/also/please", or after
// "can/could/would you". "What did I order last time?" and "my favourite game to play" are
// questions, not actions.
private const val TOOL_ACTION_VERBS =
    """(?:add|put|save|store|create|make|remove|delete|set|send|turn|toggle|open|play|navigate|remind|plan|order|book|buy|cancel|check)"""
private val EXPLICIT_TOOL_ACTION_VERB_REGEX = Regex(
    """(?:^|\b(?:and|then|also|please|kindly|ok|okay|now|(?:can|could|would|will)\s+you|let\s+me|""" +
        """i\s+(?:need|want)\s+you\s+to|hey\s+jandal)\s+)(?:please\s+)?$TOOL_ACTION_VERBS\b""",
    RegexOption.IGNORE_CASE,
)
private val CLAUSE_SPLIT_REGEX = Regex("""[.,;:!?\u2014\u2013]|\s-\s""")

internal fun containsExplicitToolActionVerb(query: String): Boolean {
    val clauses = query.split(CLAUSE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
    if (clauses.isEmpty()) return false
    // In every clause the verb must start a command: "…? Ok add them to my list" and
    // "— add it to my list" are requests; "the one I order at the cafe" is not.
    return clauses.any { EXPLICIT_TOOL_ACTION_VERB_REGEX.containsMatchIn(it) }
}

/**
 * Weather wording that routes to get_weather when the phrase classifier has no best guess (cold start).
 *
 * Three tiers keep knowledge, music, idiom and creative uses of the same words non-tool:
 * - [WEATHER_STRONG_REGEX]: "weather" or "forecast" in a weather frame. "under the weather",
 *   "weather the storm" and "sales forecast" do not count.
 * - [WEATHER_FRAME_REGEX]: "will/is/was it rain|snow|sunny|hotter|...".
 * - [WEATHER_AMBIGUOUS_REGEX] (rain, snow, temperature, umbrella, the wind, ...) counts only with a
 *   time anchor ([WEATHER_TIME_ANCHOR_REGEX]). Without one, "Purple Rain", "Snow White" and
 *   "cooking temperature" stay non-tool.
 *
 * Input is lowercased by the caller. Word-bounded ICU-safe constructs only (see #1968).
 */
private val WEATHER_STRONG_REGEX = Regex(
    """\b(?<!under the )weather\b(?!\s+(?:the|out)\s+(?:storm|crisis|challenges?|bad|rough|tough|hard|tricky|difficult)\b)|\bforecast\s+(?=(?:for|in|at|on|tomorrow|today|tonight|this|next|over)\b)""",
)
private val WEATHER_FRAME_REGEX = Regex(
    """\b(?:will|is|was|would)\s+it\s+(?:going\s+to\s+|gonna\s+)?(?:be\s+)?(?:rain|raining|snow|snowing|sunny|windy|humid|hot|hotter|cold|colder|cooler|warm|warmer)\b""",
)
private val WEATHER_AMBIGUOUS_REGEX = Regex(
    """\b(?:rain(?:y|ing|fall)?|snow(?:y|ing)?|temperature|hotter|colder|umbrella|humidity|sunny|windy|wind\s+(?:speed|chill|gusts?)|the\s+wind)\b""",
)
private val WEATHER_TIME_ANCHOR_REGEX = Regex(
    """\b(?:today|tomorrow|tonight|this\s+(?:week|weekend|morning|afternoon|evening)|right\s+now|later|outside)\b""",
)

private fun looksLikeWeatherQuery(lower: String): Boolean =
    WEATHER_STRONG_REGEX.containsMatchIn(lower) ||
        WEATHER_FRAME_REGEX.containsMatchIn(lower) ||
        (WEATHER_AMBIGUOUS_REGEX.containsMatchIn(lower) && WEATHER_TIME_ANCHOR_REGEX.containsMatchIn(lower))

/** Requests that are a tool turn in any sentence, also in a question about the user's own things. Whole words only (#3059). */
private val TOOL_REQUEST_REGEX = Regex(
    listOf(
        """what's on my""", """show my""",
        """meal plan(?:s|ner|ners|ning)?""", """plan (?:my )?meals""", """weekly meals""",
        """plan a meal""", """plan dinners?""", """sort dinners""", """sort meals""",
        """shopping lists?""", """ingredients lists?""",
        """wikipedia""", """system info""", """device info""",
        """what time (?:is it|it is|is sunset|is sunrise|zone am i in)""", """what timers?""", """what's the timer?""",
        """how (?:do|can) (?:i|we) (?:get directions|navigate) to""",
        // Media-listening intent — indirect playback requests without the verb "play"
        // Matches "I want to listen to...", "I want the entire...record by...",
        // "I'd like to hear/listen...", "can I listen to..." but NOT
        // informational queries like "tell me about" or "what are the lyrics".
        """want\s+to\s+listen\s+to""", """want\s+(?:the\s+)?entire\s+.+\brecord""",
        """can\s+(?:i|we|you)\s+listen\s+to""", """would\s+like\s+to\s+(?:hear|listen\s+to)""",
        """want\s+to\s+hear""", """want\s+some\s+music""",
    ).joinToString("|", prefix = """\b(?:""", postfix = """)\b|'d\s+like\s+to\s+(?:hear|listen\s+to)\b"""),
)

/** Questions about the phone's own battery, not a drill's or a car's. They stay a tool turn in any sentence. */
private val PHONE_BATTERY_REGEX = Regex(
    listOf(
        """how much (?:battery|charge)""", """battery (?:level|life|percentage|status|left)""",
        """phone(?:'s)? battery(?! (?:charger|type|model|size))""",
        """(?:what(?:'?s| is| percent(?:age)? is)|how(?:'?s| is)) (?:my|the) battery(?! (?:charger|type|model|size|supplier|brand))""",
        """will (?:my|the) battery (?:last|run out|die|go flat)""", """where(?:'?s| is) my battery at""",
        """(?:is|why is) (?:my|the) battery (?:low|ok|okay|full|flat|dead|dying|charged|charging|draining|getting|running)""",
        """charge my battery""", """(?:low on|out of|short of) (?:battery|charge)""", """apps? (?:use|using|drain|draining|eat|eating) (?:up )?my battery""",
    ).joinToString("|", prefix = """\b(?:""", postfix = """)\b"""),
)

/** Words that name a tool action but are also everyday words: they don't count in a question about the user's own things. */
private val TOOL_KEYWORDS = listOf(
    """note that""", """don't forget""", """add to""", """put on""", """put in""",
    """add .+ to .+ lists?""", """create .+ lists?""", """make .+ lists?""", """read my .+ lists?""",
    """remove from""", """delete from""",
    """set alarms?""", """set a timer""", """set timers?""", """remind me""",
    """send emails?""", """send sms""", """send a text""",
    """look up""", """turn on""", """turn off""", """toggle""", """open (?:the )?apps?""", """open the play store""",
    """(?:re)?play(?=\s)""", """navigate to""", """directions to""", """what time""",
)
private val TOOL_KEYWORD_REGEX = Regex((TOOL_KEYWORDS + "battery").joinToString("|", prefix = """\b(?:""", postfix = """)\b"""))

/**
 * App data that only a tool can read. With one of [TOOL_KEYWORDS], or "what times", a question about it stays a tool turn.
 * A smoke alarm or a kitchen timer is not app data.
 */
private val TOOL_DATA_REGEX = Regex(
    """(?<!smoke )(?<!fire )(?<!car )(?<!house )(?<!burglar )(?<!kitchen )(?<!oven )""" +
        """\b(?:alarms?|timers?|reminders?|calendar|appointments?|meetings?|events?|schedule)\b""",
)
private val TOOL_DATA_KEYWORD_REGEX = Regex((TOOL_KEYWORDS + "what times").joinToString("|", prefix = """\b(?:""", postfix = """)\b"""))

/** Greetings, fillers and polite words that can come before a command or a question. Bounded: `(…)*` overflows the stack. */
private const val COMMAND_OPENING =
    """(?:(?:hey|hi there|hi|hiya|hello|kia ora|morena|good (?:morning|afternoon|evening)|jandal|mate|bro|""" +
        """what's up|how are you|how's it going|quick question|by the way|sorry|um|uh|ah|er|hmm|oh|well|""" +
        """ok|okay|yes|yep|yup|yeah|no|nah|cool|great|good|awesome|perfect|sweet as|sweet|nice one|nice|right|righto|alright|""" +
        """all right|thanks|thank you|cheers|so|and|then|also|but|now|just|actually|go ahead|please|pls|plz|kindly)\s+){0,8}"""
private const val ASK_YOU = """(?:can|could|would|will)\s+(?:you|u|ya)"""
private const val POLITE = """(?:(?:please|pls|plz|just|also|then|kindly)\s+){0,3}"""
private const val OBJECT_PRONOUN = """(?:it|this|that|these|those|them)"""

/**
 * "save" and "store" count only as a command (#3059): at the start of a clause, after a request opening, or as the second part
 * of a joined request. "Where is it stored" and "the store is closed" are not commands. See [hasPronounCommand] for "save that".
 */
private val SAVE_COMMAND_REGEX = Regex(
    """(?:^$COMMAND_OPENING|\b(?:and|then|also|please|pls|plz|kindly|$ASK_YOU|let\s+me|let's|lets|wanna|make\s+sure\s+(?:to|you)|""" +
        """(?:want|need|like|love)\s+(?:you\s+)?to|why\s+(?:not|don't\s+(?:you|we))|(?:how|what)\s+about\s+(?:you|we|i))\s+$POLITE)(?:save|store)\b|""" +
        """\b(?:can|could|may)\s+(?:i|we)\s+$POLITE(?:save|store)\s+(?:$OBJECT_PRONOUN|my|our)\b|""" +
        """\b(?:get|need|want)\s+(?:$OBJECT_PRONOUN|my(?:\s+\S+){1,3})\s+(?:saved|stored)\b""",
)

/** "add … to the shopping", "put … in my notes", "add tomorrow's appointment". A bare "add milk" is a list item for the router (#2850). */
private val ADD_TO_TARGET_REGEX = Regex(
    """^$COMMAND_OPENING(?:$ASK_YOU\s+)?$POLITE(?:(?:add|put)\s+.*\S\s+(?:to|on|onto|in|into)\s+(?:\S+\s+){0,3}(?:lists?|shopping|groceries|notes?|calendar|diary|schedule|reminders?|contacts)\b|""" +
        """add\s.*\b(?:alarm|timer|reminder|appointment|meeting|event)\b)""",
)

private const val JOINED_VERBS =
    """(?:$TOOL_ACTION_VERBS|remember|call|text|email|look\s+up|note|(?:give|get|show|take)\s+me)"""

/** A command with a pronoun for its object: "save that", "navigate to it", "call her". It can follow anything, as speech has no commas. */
private val PRONOUN_COMMAND_REGEX = Regex("""\b$JOINED_VERBS(?:\s+(?:to|on|off))?\s+(?:it|this|that|these|those|them|her|him)\b""")

/**
 * What can stand before a verb that is not a command: a negation ("don't save that"), a question to Jandal about the past
 * ("why did you save that"), "how to", or the verb's own subject ("where do I store it", "what does my nana call her").
 */
private val NOT_A_COMMAND_BEFORE_REGEX = Regex(
    """(?:\b(?:don't|do not|never|not|cannot|can't|won't|didn't|shouldn't)\s+(?!mind\b)(?:(?!you\b)\w+\s+){0,2}|""" +
        """\b(?:did|do|have|had)\s+(?:you|u|ya)\s+(?:\w+\s+){0,2}|\bhow\s+to\s+(?:\w+\s+){0,2}|""" +
        """(?<!can )(?<!could )(?<!may )\b(?:i|we|they|he|she|who|people)\s+|""" +
        """\b(?:do|does|did)\s+(?:my|our|the|his|her|your|their)\s+(?:\S+'s\s+)?\S+\s+)$""",
)
private val HOW_DO_I_REGEX = Regex("""\bhow\s+(?:do|can|could|should|would|did)\s+(?:i|we|you)\b""")

private fun hasPronounCommand(clause: String, commands: Regex = PRONOUN_COMMAND_REGEX): Boolean =
    commands.findAll(clause).any { command ->
        val before = clause.substring(maxOf(0, command.range.first - 100), command.range.first)
        !HOW_DO_I_REGEX.containsMatchIn(before) && !NOT_A_COMMAND_BEFORE_REGEX.containsMatchIn(before)
    }
private val SAVE_PRONOUN_REGEX = Regex("""\b(?:save|store)\s+$OBJECT_PRONOUN\b""")

/** Asks for something the user knows or once told: "tell me …", "do you know …", "I can't remember …". Any word order can follow. */
private const val INDIRECT_QUESTION =
    """(?:(?:$ASK_YOU\s+)?$POLITE(?:tell\s+me|let\s+me\s+know)(?:\s+again)?|do\s+you\s+(?:know|remember)|""" +
        """i\s+(?:need|want|would\s+like)\s+to\s+know|i'd\s+like\s+to\s+know|i\s+(?:wonder|forgot|forget|don't\s+know|can't\s+remember)|""" +
        """(?:(?:have\s+you\s+)?got\s+)?any\s+idea)\s+"""
private const val PREPOSITION = """(?:(?:at|in|on|from|to|for|with|under|of)\s+)?"""

/**
 * A question, also after an opening ("hey Jandal, …") or asked indirectly. A direct one needs a question's word order: "when I
 * get home, turn off the heater", "what I need is …" and "which reminds me …" are not questions. Nor are suggestions and
 * exclamations ("why don't you play …", "how about …", "what a day …").
 */
private val QUESTION_START_REGEX = Regex(
    "^" + COMMAND_OPENING + "(?:" +
        INDIRECT_QUESTION + PREPOSITION + """(?:who|what|where|when|which|how|why|whose)(?:'?s)?\b|""" +
        """when(?:'?s\b|\s+(?:is|are|was|were|do|does|did|will|would|should|can|could|must|has|have|had)\b)|""" +
        "(?!what's up|how are you|how's it going)" + PREPOSITION + """(?:who|what|where|which|how|why|whose)(?:'?s\b|\b(?!\s+(?:i|we|you|my|our|it|a|an|about|""" +
        """reminds|means|don't|not|good|nice|do\s+you\s+say)\b))|""" +
        """(?:is|are|was|were|am|do|does|did|have|has|had)\s+(?:i|we|my|our)\b)""",
)

/** "Remind me where my passport is" asks for a fact. With a time or a condition ("… when I get home") it is a reminder. */
private val REMIND_ME_QUESTION_REGEX = Regex(
    "^" + COMMAND_OPENING + """(?:$ASK_YOU\s+)?${POLITE}remind\s+me\s+(?:again\s+)?(?:who|what|where|which|how|whose)(?:'?s)?\b""",
)
private val REMINDER_TIME_REGEX = Regex("""\b(?:when|before|after|at\s+\d|in\s+\d+|in\s+an?|at\s+noon|today|tomorrow|tonight|this\s+(?:morning|afternoon|evening|week|weekend)|later|every)\b""")
private val OWN_REFERENCE_REGEX = Regex("""\b(?:my|mine|our|ours|i|we)\b""")

/**
 * The second part of a joined request inside a question: "what's my address and navigate to my mum's". Everyday chains of what
 * the user does ("how do I store and label my seeds", "where do I buy and store wine") are not: after "do I", "should we" and
 * the like, the second verb needs a pronoun ([hasPronounCommand]) or its own opening ("and then", "can you").
 */
private val JOINED_COMMAND_REGEX = Regex("""\band\s+$JOINED_VERBS\s""")
private val JOINED_OPENED_COMMAND_REGEX = Regex(
    """\b(?:and\s+(?:then|please|also)|then|(?<!what )(?<!how )(?<!where )$ASK_YOU|you\s+to)\s+$POLITE$JOINED_VERBS\s""",
)
private val USER_DOES_REGEX = Regex("""\b(?:do|did|should|can|could|would|will|must)\s+(?:i|we)\b""")

/** A command with a noun for its object. After "to" the verb is part of the question: "when do I need to call my dentist". */
private val NOUN_COMMAND_REGEX = Regex(
    """(?<!\bto\s)\b(?:(?:add|put)\s+(?:\S+\s+){1,4}(?:to|on|in)\s+(?:my|the|our)\s+(?:\S+\s+){0,2}(?:lists?|shopping|notes?|calendar)|""" +
        """call\s+(?:my|mum|dad)|navigate\s+to|send\s+an?\s+(?:text|email))\b""",
)

private fun hasJoinedCommand(clause: String): Boolean =
    hasPronounCommand(clause) || hasPronounCommand(clause, NOUN_COMMAND_REGEX) || JOINED_OPENED_COMMAND_REGEX.containsMatchIn(clause) ||
        (!USER_DOES_REGEX.containsMatchIn(clause) && JOINED_COMMAND_REGEX.containsMatchIn(clause))

/** True for a clause that asks about the user's own things and gives no command. */
private fun isOwnThingsQuestion(clause: String): Boolean {
    if (REMIND_ME_QUESTION_REGEX.containsMatchIn(clause)) return !REMINDER_TIME_REGEX.containsMatchIn(clause)
    if (!OWN_REFERENCE_REGEX.containsMatchIn(clause)) return false
    return QUESTION_START_REGEX.containsMatchIn(clause) && !hasJoinedCommand(clause)
}

/**
 * Returns true if [query] looks like it involves a device-native tool action
 * (alarm, list, toggle, memory, etc.) rather than a pure LLM question.
 *
 * A tool turn gets the tool rules and no memory search. A question about the user's own things ("where is my kayak
 * stored") therefore needs more than an everyday keyword to be one (#3059). Keywords match as whole words.
 */
internal fun looksLikeToolQuery(query: String): Boolean {
    // #2938: "I play netball on Tuesdays" and "it was windy at the beach" ask for no tool.
    val lower = PlayAsChat.withoutPlayWords(query).lowercase().trim().replace('’', '\'')
    val isRecallQuestion = RECALL_QUESTION_REGEX.containsMatchIn(lower)
    if (!isRecallQuestion && looksLikeWeatherQuery(lower) && !WeatherRemark.isRemark(query)) return true
    if (TOOL_REQUEST_REGEX.containsMatchIn(lower) || PHONE_BATTERY_REGEX.containsMatchIn(lower)) return true
    if (TOOL_DATA_REGEX.containsMatchIn(lower) && TOOL_DATA_KEYWORD_REGEX.containsMatchIn(lower)) return true
    if (ADD_TO_TARGET_REGEX.containsMatchIn(lower)) return true

    val clauses = lower.split(CLAUSE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
    val others = clauses.filterNot(::isOwnThingsQuestion)
    // Without such a question the whole text is read at once: a list request can run over commas.
    val parts = if (others.size == clauses.size) listOf(lower) else others
    return parts.any { part ->
        (!isRecallQuestion && REMEMBER_ACTION_REGEX.containsMatchIn(part)) ||
            (!NEGATED_CALL_REGEX.containsMatchIn(lower) && CALL_ACTION_REGEX.containsMatchIn(part)) ||
            TOOL_KEYWORD_REGEX.containsMatchIn(part)
    } || others.any { clause ->
        SAVE_COMMAND_REGEX.containsMatchIn(clause) || hasPronounCommand(clause, SAVE_PRONOUN_REGEX) ||
            ADD_TO_TARGET_REGEX.containsMatchIn(clause)
    }
}

/**
 * Returns true if [text] contains an anaphoric reference — i.e. the user says "that",
 * "this", "it", "the above", or similar, implying they need the previous turn's content
 * to resolve the referent.
 *
 * Used alongside [looksLikeToolQuery] to decide whether to inject the last conversation
 * pair as lightweight context even when full RAG is stripped.
 */
internal fun looksLikeAnaphora(text: String): Boolean {
    val lower = text.lowercase().trim()
    return Regex(
        """^(save|remember|store|add|note|keep)\s+(that|this|it)\b|
           \b(look|search|find|check)\s+(that|it|this)\s+(up|out)\b|
           ^(what|how|why|when|where)\s+(is|was|were|did)\s+(that|it|this)\b|
           \bthat\b|\bthe\s+above\b|\bthe\s+previous\b""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS),
    ).containsMatchIn(lower)
}

internal fun prefersImmediateConversationContext(text: String): Boolean {
    val lower = text.lowercase().trim()
    if (lower.length > 80) return false
    if (Regex("""^what\s+(?:time|date|day)\s+is\s+(?:it|today)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
        return false
    }
    return Regex(
        """^(?:what|who|how|why|when|where|which)\b.*\b(?:it|they|them|that|this|those|these)\b""",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(lower)
}

private val CULTURAL_CONTEXT_CUE_REGEX = Regex(
    """\b(?:new\s+zealand|aotearoa|kiwi|kiwis|m[āa]ori|te\s+reo|n\.?z\.?)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * Returns true when [text] references New Zealand / Māori culture (e.g. "what's it called in
 * New Zealand?", "the Māori name", "in NZ"). Used to decide whether an otherwise
 * immediate-context follow-up should still pull the NZ cultural corpus (#kumara recall).
 */
internal fun hasCulturalContextCue(text: String): Boolean =
    CULTURAL_CONTEXT_CUE_REGEX.containsMatchIn(text)

private val BARE_WIKIPEDIA_ANAPHORA_REGEX = Regex(
    """^(?:it|this|that|these|those|him|her|them|there)\b(?:\s+(?:please|thanks))?$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Query for the explicit "look up X on Wikipedia" fast path, which renders the article summary
 * without the model. Question-shaped requests ("Search Wikipedia for is X Jewish") return null so
 * the model answers the question from Wikipedia evidence instead (#1689).
 */
internal fun extractExplicitWikipediaQuery(text: String): String? {
    val patterns = listOf(
        Regex("""^\s*(?:look\s+up|search)\s+wikipedia\s+(?:for\s+)?(.+?)\s*[?!.]*$""", RegexOption.IGNORE_CASE),
        Regex("""^\s*(?:look\s+up|search)\s+(.+?)\s+on\s+wikipedia\s*[?!.]*$""", RegexOption.IGNORE_CASE),
        Regex("""^\s*wikipedia\s+(.+?)\s*[?!.]*$""", RegexOption.IGNORE_CASE),
    )
    return patterns.firstNotNullOfOrNull { regex ->
        regex.matchEntire(text)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf {
                it.isNotBlank() && !BARE_WIKIPEDIA_ANAPHORA_REGEX.matches(it) && !isFactualWikipediaQuestion(it)
            }
    }
}

/**
 * Returns true if [text] is a short follow-up like "yes", "continue", or "ok let's do it"
 * and the immediately previous exchange was already in a tool-driven flow.
 */
internal fun looksLikeToolFollowUp(
    text: String,
    previousUser: String?,
    previousAssistant: String?,
): Boolean {
    val lower = text.lowercase().trim()
    val isContinuation = Regex(
        """^(yes|yeah|yep|yup|ok|okay|ok lets do it|okay lets do it|let'?s do it|do it|continue|carry on|go on|keep going|sounds good)\b""",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(lower)
    val isContextualFollowUp = listOf(
        Regex("""\b(?:discuss|change|review)\s+(?:the\s+)?preferences?\b""", RegexOption.IGNORE_CASE),
        Regex("""\blet'?s\s+discuss\s+preferences?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bwhat(?:'s| is| are)?\s+(?:the\s+)?(?:meals?|recipes?|plan)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bshow\s+(?:me\s+)?(?:the\s+)?(?:meals?|recipes?|plan)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:dietary restrictions?|protein preferences?)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:full recipes?|cooking steps|ingredients|shopping list)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:day\s+\d+|day\s+one|day\s+two|day\s+three|day\s+four|day\s+five|first day|next day)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:start over|try again|go back)\b""", RegexOption.IGNORE_CASE),
    ).any { it.containsMatchIn(lower) }
    if (!isContinuation && !isContextualFollowUp) return false

    val context = listOfNotNull(previousUser, previousAssistant)
        .joinToString("\n")
        .lowercase()
    if (context.isBlank()) return false

    return looksLikeToolQuery(previousUser.orEmpty()) ||
        listOf(
            "meal plan",
            "recipe",
            "recipes",
            "dietary restrictions",
            "how many people",
            "how many days",
            "protein preferences",
            "full recipes",
            "cooking steps",
            "shopping list",
            "ingredients",
        ).any { context.contains(it) }
}

internal fun toolTurnInstruction(isFirstReply: Boolean): String? =
    if (isFirstReply) {
        null
    } else {
        "Do NOT start this reply with a greeting. This is a follow-up tool turn, so answer directly with the tool result."
    }

/** Claims that read the same in an offer: "I set an alarm" and "I can set an alarm". */
private val BASE_FORM_ACTION = Regex("set an alarm|put that in your calendar|put it on your calendar")

/**
 * Words directly before a [BASE_FORM_ACTION] that make it an offer or advice (#3139), with at most one filler between them. No
 * quote mark or colon may stand before them in the sentence: they can be a title or someone's words.
 */
private val OFFER_LEAD = Regex(
    """(?:^|[.!?\n])(?:(?!\B'|'\B)[^.!?\n:"“”‘])*""" +
        """\b(?:(?:if you(?:'d)?|(?:would|do|did) you) (?:like|want|need) me to|(?:i'd|i'll|would) be happy to|""" +
        """(?:shall|should|can|could) i|(?<!\b(?:said|told you|so|glad|since|that) )i can|""" +
        """you (?:can|could|should|might want to)|(?<!did )remember to|don't forget to) (?:(?:also|quickly|just|easily) )?$""",
)

/**
 * Returns true if [response] looks like the model confirmed a tool action without
 * actually calling any tool — the classic Gemma-4 hallucination pattern.
 *
 * Matches phrases the model uses when it believes it completed an action:
 * "I've saved that", "Added milk to your list", "Done!", "Memory saved" etc.
 * Only checked when no tool was actually called to avoid false positives. An offer such as "I can set an alarm" is no claim.
 *
 * On a positive match the caller should replace the response with an honest
 * failure message rather than surfacing fabricated confirmation to the user.
 *
 * [savedMemory]: the words of a memory really stored this turn, so "I've saved that" is true (see [withoutMemoryClaims]).
 * [onlyDone]: "Put a note on the fridge." is advice, not a claim.
 */
internal fun looksLikeToolConfirmation(response: String, savedMemory: String? = null, onlyDone: Boolean = false): Boolean {
    val lower = (savedMemory?.let { withoutMemoryClaims(response, it) } ?: response).lowercase().replace('\u2019', '\'')
    val actionPhrases = listOf(
        "i've saved", "i have saved", "saved that", "saved to memory", "saved to your memory",
        "memory saved", "noted that", "i'll remember", "i've noted",
        "added to your", "added that to", "added it to",
        "i've added", "i have added", "item added",
        "created your", "i've created", "list created", "created a new",
        "alarm set", "timer set", "i've set",
        "turned on", "turned off", "toggled",
        // Catch "I've turned X on/off" where object sits between "turned" and "on/off"
        "i've turned", "i have turned",
        // Kiwi/casual action verbs — "I've flicked the flashlight on", "flicked it on"
        "i've flicked", "i have flicked", "flicked it on", "flicked it off",
        "switched on", "switched off",
        // Calendar/diary hallucinations — specific phrases only, not generic "put that in"
        "i've put that in the diary", "i have put that in the diary",
        "i've put it in your calendar", "i have put it in your calendar",
        // Torch/light state claims — "the light's on", "flashlight is on", etc.
        "the light's on", "the light's off", "lights are on", "lights are off",
        "torch is on", "torch is off", "flashlight is on", "flashlight is off",
        "i've lit", "i have lit",
        "done!", "all done", "got it, i've", "sure thing",
    )
    return actionPhrases.any { lower.contains(it) } || (!onlyDone && BASE_FORM_ACTION.findAll(lower).any { !OFFER_LEAD.containsMatchIn(lower.substring(0, it.range.first)) })
}

/** "I've saved that", "Got it, I've noted your gate code", "Saved to memory", "Noted.": the claim words only (#2956). */
private val MEMORY_CLAIM = Regex(
    """(?:\bgot it[,.!]?\s+)?\bi(?:['\u2019]ve|\s+have)\s+(?:(?:already|also|now)\s+)?(?:saved|noted)\b(?:\s+(?:that|it|this|your|to\s+(?:your\s+)?memory)\b)?""" +
        """|\bsaved\s+(?:that|to\s+(?:your\s+)?memory)\b|\bmemory\s+saved\b|\bnoted(?:\s+that\b|(?=\s*[.!,]))""",
    RegexOption.IGNORE_CASE,
)

/** Things that are kept somewhere other than memory. "Contact 111" and "contact a neighbour" are advice, not a contact. */
private const val KEPT_ELSEWHERE =
    "(?:(?:calendar|appointment|event|reminder|alarm|timer|list|note)s?|contacts?(?!\\s+(?:\\d|(?:a|an|the|your|someone|somebody)\\b)))\\b"

/** Words that end the name of the saved thing: "I've saved your gate code in case you need to contact someone". */
private const val NOT_IN_A_NAME =
    "(?:to|in|on|into|onto|under|as|at|for|if|so|now|then|please|you|i|we|is|are|was|has|have|can|should|must|when|while|but|or|because)\\b"

/** "your reminder", "Tama's contact details", "your 5 p.m. appointment", straight after "I've saved". */
private val SAVED_THING = Regex("^\\s*(?:(?!$NOT_IN_A_NAME)\\S+\\s+){0,5}?$KEPT_ELSEWHERE", RegexOption.IGNORE_CASE)

/** "to your calendar", "in your contacts", "as a reminder". "In the event of pain" is not a place. */
private val SAVED_PLACE = Regex(
    "\\b(?:to|in|on|into|onto|under|as)\\s+(?!the\\s+event\\b)(?:(?!$NOT_IN_A_NAME)\\S+\\s+){0,4}?$KEPT_ELSEWHERE",
    RegexOption.IGNORE_CASE,
)
private val KEPT_ELSEWHERE_WORD = Regex("\\b(calendar|appointment|event|reminder|alarm|timer|list|contact|note)s?\\b", RegexOption.IGNORE_CASE)

/** Where the claim ends: what follows a comma, a dash or "and" is about something else, except a [SAVED_THING_TOO]. */
private val CLAIM_END = Regex("[.!?](?=\\s|$)|\\n|[,;:](?=\\s)|\\s-+\\s|[\\u2013\\u2014]|\\sand\\b", RegexOption.IGNORE_CASE)

/**
 * "and a reminder for 5pm", ", your 5 p.m. appointment.": a second saved thing straight after the claim. The words after it
 * must fit an object, so "and your list of medicines will help the paramedics" is not one. A contact is left out: it can help.
 */
private val SAVED_THING_TOO = Regex(
    "^(?:,|\\s+and\\b)(?:\\s+and\\b)?\\s+(?:also\\s+)?(?:an?|the|your|that)\\s+(?:(?!$NOT_IN_A_NAME)\\S+\\s+){0,2}?" +
        "(?:reminder|alarm|timer|event|appointment|calendar\\s+entry|list|note)s?" +
        "(?=\\s*(?:[.!?,;]|$)|\\s+(?:for|at|to|on|in|about|and|too|as\\s+well)\\b)",
    RegexOption.IGNORE_CASE,
)
private val AM_PM = Regex("\\b([ap])\\.m\\.", RegexOption.IGNORE_CASE)

/**
 * [response] without its claims of a memory save (#2956). Used only when [savedMemory] was really stored this turn. Every other
 * claim in the reply stays, so "I've saved that and turned on the heater" is still caught. A claim that something kept
 * elsewhere was saved stays too, in the one form the checks know: "I've also saved your contact details." It goes when the
 * stored memory names that thing: "I've saved your emergency contact" is true after "my emergency contact is Tama".
 */
private fun withoutMemoryClaims(response: String, savedMemory: String): String {
    // The stops in "5 p.m." end no sentence. The length stays the same, so the ranges match.
    val text = AM_PM.replace(response) { "${it.groupValues[1]}_m_" }
    val named = keptElsewhere(savedMemory)
    return MEMORY_CLAIM.replace(text) { claim ->
        // The claim's own "that", "it" or "your" is read again, because it may start the name of the saved thing.
        val from = claim.range.first + maxOf(claim.value.lastIndexOf("saved", ignoreCase = true), claim.value.lastIndexOf("noted", ignoreCase = true)) + "saved".length
        val end = CLAIM_END.find(text, from)?.range?.first ?: text.length
        val said = text.substring(from, end)
        val things = listOfNotNull(SAVED_THING.find(said), SAVED_THING_TOO.find(text.substring(end))) + SAVED_PLACE.findAll(said)
        if (things.any { !named.containsAll(keptElsewhere(it.value)) }) "i've saved" else " "
    }
}

private fun keptElsewhere(text: String): Set<String> =
    KEPT_ELSEWHERE_WORD.findAll(text).mapTo(mutableSetOf()) { it.groupValues[1].lowercase() }

/** A forget request at the start of a clause, after an optional polite lead. */
private val FORGET_REQUEST = Regex(
    """(?:^|[.,;!?\n])\s*(?:(?:please|jandal|can you|i want you to)[, ]+)*""" +
        """(?:forget(?![\w-])|(?:delete|remove|erase|wipe) (?:what i told you|what i said|the memory)\b)""",
)
private val SAVE_WORD = Regex("""\b(?:remember|save|note)\b""")

/**
 * True when [userText] asks Jandal to forget something it was told (#2988). Narrow on purpose: a wrong match leaves the
 * message out of the index for good, while a missed request is indexed only by a full rebuild and a later forget finds it.
 */
internal fun asksToForget(userText: String): Boolean {
    val text = userText.lowercase()
    return !SAVE_WORD.containsMatchIn(text) && FORGET_REQUEST.containsMatchIn(text)
}

/** A change to the user's data that a reply claims was made (#2864). Each kind has its own honest reply. */
internal enum class UnexecutedDataChange(val honestReply: String) {
    FORGET("I haven't changed anything yet. Want me to forget that?"),

    /**
     * A request to forget something about the user that reached the model, which cannot forget (#3040). It is no offer: a
     * "yes" would go to the model again.
     */
    FORGET_REQUEST(
        "I haven't forgotten or deleted anything. Tell me the whole thing, like 'forget that my dog is called Biscuit', or " +
            "delete it on the Memory screen in Settings.",
    ),
    SAVE("I haven't saved that yet. Want me to remember it?"),
    ADD("I haven't added that yet. Want me to add it?"),
    SET("I haven't set that yet. Want me to set it?"),

    /** A removal or a cancel of something the phone or Jandal keeps (#2920). No offer: a "yes" would go to the model again. */
    REMOVE(
        "I haven't removed or cancelled anything. Say which one, like 'cancel my 7am alarm' or 'delete the reminder to call the vet'. " +
            "Calendar events can only be deleted in your calendar app.",
    ),

    /** A short follow-up to an action ("and eggs too") that nothing was done for (#3422). No offer: a "yes" would not say what to do. */
    NOT_DONE("I haven't done that yet. Please say the whole thing, like 'add eggs to my shopping list' or 'set a timer for 10 minutes'."),

    /** A removal and another change, both claimed and neither made (#2920): the user must not count on the reminder. */
    NOTHING_DONE("I haven't removed, saved or set anything. Please ask me for one thing at a time."),
}

/** A day of the month as a number or a word ("14th", "the fourteenth", "twelfth"), then "of month" optional. */
private const val DAY_OF_MONTH =
    "(?:\\d|(?:the )?(?:\\d+(?:st|nd|rd|th)|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|" +
        "(?:thir|four|fif|six|seven|eigh|nine)teenth|twentieth|(?:twenty|thirty)[- ]?(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth)?|" +
        "thirtieth)\\b|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)"

/** Nouns for the user's own data. Callers add their own word boundary. */
private const val DATA_NOUN =
    "(?:records?|notes?|reminders?|alarms?|timers?|lists?|calendar|diary|facts?|names?|birthdays?|anniversar(?:y|ies)|" +
        "memory|memories|preferences?|contacts?|tasks?)"

/**
 * Gate (#2864): only a turn whose user message asked for a data change is checked. Without this, ordinary answers
 * that mention saving, removing or adding are never rewritten.
 */
private val DATA_CHANGE_REQUEST = listOf(
    // forget, delete or remove a memory: the verb takes the memory noun directly, not across a prepositional phrase
    Regex("""^(?!.*\?).*\b(?:forget|delete|remove|erase)\b (?:(?:the|my|your|that|this|it|all|any) )?(?:(?!from |in |of |on |to |at |for |with |about |below )[a-z]+(?:'s)? ){0,2}(?:memory|memories|remember|fact|name|birthday|anniversary|note|notes|record|records|reminder|reminders|detail|details)\b"""),
    // remember, note or save a fact, as an imperative or request to Jandal
    Regex("""^(?!.*\?)(?:please,? |ok,? |okay,? |jandal,? |can you |could you |will you |would you |i need you to |i want you to |i'd like you to )?(?:remember|note|save)\b (?:that|it|this|my|your|i'm|i am|i)\b"""),
    // add to a list
    Regex("""^(?!.*\?).*\badd\b.*\b(?:to|on|onto)\b.*\b(?:list|lists|shopping|grocery|calendar|diary|notes?|reminders?|tasks?|todo)\b"""),
    // set or make a reminder, alarm or timer, or ask to be reminded or woken
    Regex("""^(?!.*\?)(?:please,? |can you |could you |will you |jandal,? )?(?:set|create|add|make)\b.*\b(?:reminder|alarm|timer)s?\b|^(?!.*\?).*\b(?:remind me|wake me)\b"""),
    // a birthday or anniversary date statement ("X's birthday is 5 January"), not a mention of a birthday
    Regex("""^(?!.*\?).*\b(?:birthday|anniversary)s?\b.*\bis (?:on )?$DAY_OF_MONTH"""),
)

/**
 * True when the user's message is a yes to an honest offer: the previous assistant reply was one of the honest replies
 * (#2864), and this message is only an affirmative such as "yes please" or "yeah do it".
 */
internal fun isAffirmativeToHonestOffer(userText: String, previousAssistantReply: String?): Boolean {
    if (previousAssistantReply == null) return false
    if (UnexecutedDataChange.values().none { it.honestReply == previousAssistantReply }) return false
    return AFFIRMATIVE_REPLY.containsMatchIn(userText.lowercase().replace('\u2019', '\'').trim())
}

private val AFFIRMATIVE_REPLY = Regex(
    """^(?:yes|yeah|yep|yup|sure|ok|okay|please|go on|go ahead|do it)(?:[ ,.!]+(?:please|do it|go on|go ahead|thanks|thank you|now))*[ ,.!]*$""",
)

/** Whether a turn's user message asked for a data change, directly or as a yes to an honest offer (#2864). */
internal fun userAskedForDataChange(userText: String, previousAssistantReply: String?): Boolean =
    (dataChangeRequested(userText) && !editsText(userText)) ||
        isAffirmativeToHonestOffer(userText, previousAssistantReply) ||
        bareObjectDeleteRequested(userText, previousAssistantReply)

/**
 * True when [route] took back every command of [userText] and the model only answers the rest (#3007). The hand-off has lost "Set an
 * alarm", so the whole text says whether a claim of a change must be checked.
 */
internal fun takenBackDataChange(route: QuickIntentRouter.RouteResult.Clauses, userText: String): Boolean =
    route.handOff?.frame != null && route.clauses.isEmpty() && route.takenBack == null && route.skipped.isNotEmpty() &&
        dataChangeRequestedInAnySentence(userText)

/** The same for a turn of which the router ran nothing: "My boat code is 5160. Set a timer for 5 minutes." asks in its second sentence. */
internal fun dataChangeRequestedInAnySentence(userText: String): Boolean = userText.split(SENTENCE_BOUNDARY).any { dataChangeRequested(it.trim()) }

/**
 * "Delete it" or "remove that" with nothing after the object opens the gate only when the previous assistant reply
 * read back something kept for the user (#2864), not after a text or list that Jandal made up (#2892). "Delete this paragraph and tighten the rest" is an editing request.
 */
private val BARE_OBJECT_DELETE = Regex("""^(?!.*\?).*\b(?:forget|delete|remove|erase)\b (?:that|it|this)(?:[ ,]+(?:please|thanks|thank you))*\s*[.!]?\s*$""")

private fun bareObjectDeleteRequested(userText: String, previousAssistantReply: String?): Boolean {
    if (previousAssistantReply == null || !readsBackOwnData(previousAssistantReply)) return false
    return BARE_OBJECT_DELETE.containsMatchIn(userText.lowercase().replace('\u2019', '\''))
}

/** True when the user's own message asked for a data change (forget, remember or save, add to a list, set a reminder). */
internal fun dataChangeRequested(userText: String): Boolean {
    val text = userText.lowercase().replace('’', '\'')
    return DATA_CHANGE_REQUEST.any { it.containsMatchIn(text) }
}

/**
 * Claims that a change was completed, matched per sentence. Only checked when the user asked for a change (see
 * [dataChangeRequested]). Future-tense forms ("I'll remember that") count here, because the user asked and nothing ran.
 */
private val UNEXECUTED_CHANGE_CLAIMS: List<Pair<UnexecutedDataChange, Regex>> = listOf(
    // forget / delete
    UnexecutedDataChange.FORGET to Regex("""\bi(?:'ve| have| will|'ll)? (?:forgotten|forget|deleted|removed|erased|wiped|cleared) (?:(?:the|your|my|this|that|all|any|those|these) )?(?:(?!from |in |of |on |to |at |for |with |about |below )[a-z]+(?:'s)? ){0,2}(?:$DATA_NOUN\b|that\b(?! up)|it\b(?! up)|this\b(?! up))"""),
    UnexecutedDataChange.FORGET to Regex("""\b(?:done[, ]+)?(?:it|that|this)(?:'s| is| has been) (?:gone|deleted|removed|forgotten)\b"""),
    UnexecutedDataChange.FORGET to Regex("""\b(?:your|my)\b.*\b$DATA_NOUN\b.*\b(?:is|are|was|were|has been|have been|'s)\s(?:gone|forgotten|deleted|removed|erased)\b"""),
    UnexecutedDataChange.FORGET to Regex("""\bno longer (?:in|on|part of) (?:my|your)\b.*\b(?:records?|memory|memories|notes?|lists?|calendar|diary|saved)\b"""),
    UnexecutedDataChange.FORGET to Regex("""\bconsider (?:it|that|this) (?:forgotten|saved|done|deleted|removed|noted|set|gone)\b"""),
    UnexecutedDataChange.FORGET to Regex("""\bi (?:won't|will not) (?:remember|forget|store|save|record)\b|\bi (?:won't|will not) keep (?:that|it|this)\b"""),
    // save / remember / note / update
    UnexecutedDataChange.SAVE to Regex("""\bi(?:'ve| have| will|'ll) (?:remember|remembered|save|saved|store|stored|note|noted|record|recorded|log|logged) (?:that|it|this|your|my)(?![a-z])"""),
    UnexecutedDataChange.SAVE to Regex("""\bi (?:remembered|saved|stored|noted|recorded|logged) (?:that|it|this|your|my)(?![a-z])"""),
    // "Your birthday is 12 March" after "Got it!": a date statement about the user's own birthday or anniversary
    UnexecutedDataChange.SAVE to Regex("""^(?:your|my) (?:[a-z]+(?:'s)? )?(?:birthday|anniversary)s? is (?:on )?$DAY_OF_MONTH"""),
    UnexecutedDataChange.SAVE to Regex("""\bi(?:'ll| will|'ve| have)? (?:make|made) a note\b"""),
    UnexecutedDataChange.SAVE to Regex("""^noted\b"""),
    UnexecutedDataChange.SAVE to Regex("""\bi(?:'ve| have)? (?:saved|stored|noted|updated) .*\b$DATA_NOUN\b"""),
    UnexecutedDataChange.SAVE to Regex("""\bmemory saved\b|\bsaved to (?:your |my )?(?:memory|memories|records?|notes?)\b"""),
    UnexecutedDataChange.SAVE to Regex("""^(?=.*\b(?:now|done|i've|i have)\b).*\b(?:your|my)\b.*\b$DATA_NOUN\b.*\b(?:is|are|was|were|has been|have been|'s)\s(?:saved|stored|noted|recorded|remembered|updated)\b"""),
    // add to a list
    UnexecutedDataChange.ADD to Regex("""\bi(?:'ve| have| will|'ll)? (?:added|add|put|placed) .*\b(?:to|on|onto) (?:your|my) (?:[a-z]+ )?(?:lists?|calendar|diary|notes?|reminders?|tasks?|todo)\b"""),
    UnexecutedDataChange.ADD to Regex("""^added\b.*\bto (?:your|my) (?:[a-z]+ )?(?:lists?|calendar|diary|notes?|reminders?|tasks?|todo)\b|\bitem added\b"""),
    UnexecutedDataChange.ADD to Regex("""\bi(?:'ve| have)? added (?:that|it|this)(?![a-z])"""),
    UnexecutedDataChange.ADD to Regex("""\b(?:has been|have been|was) added (?:to|on) (?:your|my) (?:[a-z]+ )?(?:lists?|calendar|diary|notes?|reminders?|tasks?|todo)\b"""),
    // set a reminder, alarm or timer
    UnexecutedDataChange.SET to Regex("""\bi(?:'ve| have| will|'ll)? set (?:up )?(?:a |an |the |your |my )?(?:[a-z0-9-]+ ){0,2}(?:reminder|alarm|timer)s?\b"""),
    UnexecutedDataChange.SET to Regex("""\b(?:your|my)\b.*\b(?:reminder|alarm|timer)s?\b.*\b(?:is|are|has been|have been)\sset\b"""),
    UnexecutedDataChange.SET to Regex("""^(?:reminder|alarm|timer)s? (?:is |was |has been )?set\b"""),
    UnexecutedDataChange.SET to Regex("""\bi(?:'ll| will) (?:remind you|(?:get|give|send|create|make|add|have) (?:you )?(?:a |an |the |that |your )(?:[a-z]+ )?(?:reminder|alarm|timer)s?)\b"""),
)

private const val FOLLOW_UP_LEAD = "^(?:(?:right|righto|right then|okay|ok|sure|sure thing|yes|yep|no worries|no problem|got it|done|all done|too easy|sweet as|sweet|great|perfect|so)[,.! ]+)*"

/**
 * More claims that are false after a short follow-up to an action when nothing ran (#3422). "And eggs too" told Jandal nothing, so thanks for
 * it and "I'll keep that in mind" are claims too. In any other turn they can be true or harmless, and nothing is checked.
 */
private val FOLLOW_UP_CLAIMS = listOf(
    Regex("""$FOLLOW_UP_LEAD(?:i(?:'ve| have)? )?(?:added|popped|put|chucked|stuck) .*\b(?:to|on|onto|in) (?:the|your|my) (?:[a-z]+ )?(?:lists?|calendar|diary|notes?|reminders?|tasks?)\b"""),
    Regex("""$FOLLOW_UP_LEAD[^.!?]{1,40}\b(?:is|are|'s) (?:now |also )?(?:on|added to) (?:the|your|my) (?:[a-z]+ )?list\b"""),
    Regex("""\b(?:reminder|alarm|timer)s?(?:'s| is| are| has been)?(?: now| all)? set (?:for|to)\b"""),
    Regex("""\b(?:thanks|thank you|cheers) for (?:letting me know|telling me|sharing that|the heads[- ]up)\b"""),
    Regex("""\bi(?:'ll| will) (?:keep|bear) (?:that|this|it|those|them|your .*) in mind\b"""),
)

/**
 * [userText] only makes sense as more of the action before it (#3422): "and eggs too", "cancel the pasta one". The caller knows that an
 * action came before. Thanks and ordinary chat ("and how are you?") are none.
 */
internal fun asksForMoreOfAction(userText: String): Boolean = MoreOfTheSame.isMore(userText) || MoreOfTheSame.isChange(userText)

private val CANCEL_FOLLOW_UP = Regex("""\b(?:cancel|delete|remove|stop)\b""")

/** [asked], or [RemovalAsked.OUTRIGHT] for a follow-up like "cancel the pasta one", which does not say what kind of thing that is (#3422). */
internal fun removalAskedAfterAction(asked: RemovalAsked, userText: String): RemovalAsked =
    if (asked == RemovalAsked.ORDINARY && MoreOfTheSame.isChange(userText) && CANCEL_FOLLOW_UP.containsMatchIn(userText.lowercase())) RemovalAsked.OUTRIGHT else asked

/** "So I've got that saved", "I've made a note in your preferences that …": a finished save (#3422). Not "a note of the chords" or "your profile text". */
private val KEPT_CLAIMS = listOf(
    Regex("""\bi(?:'ve| have)(?: now| just)? got (?:that|this|it|those|them|(?:that|your) (?:[a-z'-]+ ){1,3}?)(?: all| safely)? ?(?:saved|stored|recorded|logged|noted|written down)\b(?! (?:as|from|since|by|under)\b)"""),
    Regex("""$FOLLOW_UP_LEAD(?:that|it)(?:'s| is|'s been| has been)(?: all| now)? (?:saved|stored|recorded|noted)[.!]*$"""),
    Regex("""\bi(?:'ve| have)? (?:made|taken) (?:a|another) (?:quick |little )?note(?: of (?:that|this|it|your)\b| (?:that|in|to)\b|[.!]*$)"""),
    Regex("""\bi(?:'ve| have) updated (?:your|my) (?:preferences|profile|memory|memories)(?=[.!,]|$| (?:to|with|so|and|that|now|accordingly)\b)"""),
)

/** A kept thing that is named: "your peanut allergy noted", "a note that you don't eat eggs", "a note of the chords". */
private val NAMES_KEPT = Regex("""\bgot (?:that|your) (?:[a-z'-]+ ){1,3}?(?:saved|stored|recorded|logged|noted|written down)\b|\b(?:that|how) (?:you|your)\b|\bnote (?:of|about) (?:your|the|these|those|a|an|some|all)\b""")

/** Where something was put, and that it was: these words say nothing about what it was. */
private val PLACE_AND_DEED = Regex("""\b(?:added|add|put|popped|pop|chucked|chuck|stuck|set|remind|reminders?|alarms?|timers?|(?:(?:the|your|my) )?(?:[a-z]+ )?lists?|calendar|notes?|noted|got)\b""")
private val JUST_SET = Regex("""\b(?:reminder|alarm|timer)s? set\b""")
private val LEAVES = Regex("""^\W*(?:(?:ok|okay|sweet|sweet as|great|awesome|cool|perfect|nice|good|right|righto|yep|yeah|all good|no|oh|choice|mean)[,.! ]+)*(?:thanks|thank you|thankyou|thx|cheers|ta|bye|goodbye|good ?night|night|nighty night|see ya|see you|catch ya|catch you|hooray|ka kite|talk later|later)\b""")
private const val MAX_LEAVING_WORDS = 7

/** [message] is only thanks or a goodbye. */
private fun onlyThanksOrLeaves(message: String): Boolean = onlyAcknowledges(message) || (LEAVES.containsMatchIn(message.lowercase()) && message.trim().split(' ').size <= MAX_LEAVING_WORDS)

/**
 * What came before [message], to tell a claim about this turn from a true one about an earlier (#3422): "Milk is on your shopping list" after
 * "and eggs too", or "I've got that saved" when [savedEarlier] and the turn does not go on with an action.
 */
internal class TurnTalk(
    private val message: String,
    /** What the user said before. */
    private val before: String = "",
    private val savedEarlier: Boolean = false,
    /** The message only asks for more of the action before it ([asksForMoreOfAction]), so a claim of a change is about that. */
    val followsAction: Boolean = false,
) {
    /** The sentences of [reply] that can be about this turn. */
    fun about(reply: String): List<String> = reply.split(SENTENCE_BOUNDARY).filter { it.isNotBlank() && isAbout(it, reply) }

    private fun isAbout(sentence: String, reply: String): Boolean {
        fun named(text: String) = text.lowercase().replace('\u2019', '\'').replace(PLACE_AND_DEED, " ")
        val text = sentence.lowercase().replace('\u2019', '\'')
        if (MoreOfTheSame.sharesWord(named(text), named(message))) return true
        val isOfBefore = MoreOfTheSame.sharesWord(named(text), named(before))
        if (isOfBefore) return !followsAction || JUST_SET.containsMatchIn(text)
        if (NAMES_KEPT.containsMatchIn(text)) return false
        return followsAction || !savedEarlier || !KEEPS_IT.containsMatchIn(text) || MoreOfTheSame.sharesWord(named(reply), named(message))
    }

    /** [reply] says that something from this turn was kept. After a question, thanks or a goodbye it is about something else. */
    fun claimsKept(reply: String): Boolean {
        if (message.trim().endsWith("?") || isOrdinaryQuestion(message) || onlyThanksOrLeaves(message)) return false
        return about(reply).any { isClaim(it, KEPT_CLAIMS) }
    }
}

/** [sentence] makes one of [claims]. Only the words up to the claim can take it back: "I've made a note that you don't eat eggs" is one. */
private fun isClaim(sentence: String, claims: List<Regex>): Boolean {
    val text = sentence.lowercase().replace('\u2019', '\'').replace(Regex("[*_]"), "").let(::withoutSoftWords).trim()
    return !text.endsWith("?") && !QUOTED_TEXT.containsMatchIn(text) &&
        claims.any { claim -> claim.find(text)?.let { !UNEXECUTED_CHANGE_EXCLUSIONS.containsMatchIn(text.substring(0, it.range.last + 1)) } == true }
}

/**
 * How a turn asks to forget something about the user (#3040): the user's own words, or a yes. A yes repeats the message
 * before it. It is also a request when Jandal's last message offered to forget something ([ForgetWording.offersToForget]) or
 * was the fixed forget line. So is any answer to "Whose is it?".
 */
internal fun forgetAsked(userText: String, previousAssistantReply: String?, previousUserText: String? = null): ForgetWording.Asked {
    if (previousAssistantReply == ForgetMemoryReplies.WHOSE_DAY && !ForgetMemoryReplies.isNegation(userText)) return ForgetWording.Asked.OUTRIGHT
    if (!AFFIRMATIVE_REPLY.containsMatchIn(userText.lowercase().replace('\u2019', '\'').trim())) return ForgetWording.asked(userText)
    val isOffered = previousAssistantReply == UnexecutedDataChange.FORGET_REQUEST.honestReply || ForgetWording.offersToForget(previousAssistantReply.orEmpty())
    return if (isOffered) ForgetWording.Asked.OUTRIGHT
    else ForgetWording.asked(previousUserText.orEmpty())
}

private const val GONE = "(?:forgotten|forgot|disregarded|deleted|removed|erased|wiped|cleared|discarded|dropped)"
private const val SOFTLY = "(?:(?:gone ahead and|went ahead and|now|just|already|also|all|completely|successfully) )*"
private const val HAS_BEEN = "(?:is|are|'s|has been|have been) $SOFTLY"

/** What Jandal says first: "Okay, done. ", "Yeah, got it, ". */
private const val CLAIM_LEAD =
    "^(?:(?:okay|ok|sure|sure thing|alright|right|yes|yeah|yep|got it|no worries|no problem|done|all|all done|understood)[,.! ]+)*"

/** Jandal's store of what it knows. */
private const val MY_MEMORY = "(?:my|your) (?:[a-z]+ )?(?:memory|memories|records?|mind)"

/**
 * Claims that Jandal forgot, or will forget, checked on every turn that holds a request to forget ([forgetAsked]). They are
 * in the first person, or name Jandal's memory. "The moa were all gone by 1445" is a story, not a claim.
 */
private val FORGET_CLAIMS = listOf(
    Regex("""\bi(?:'ve| have) $SOFTLY(?:forgotten|disregarded)\b"""),
    Regex("""\bi(?:'ve| have)? $SOFTLY$GONE\b.*\b(?:from|in) $MY_MEMORY\b"""),
    Regex("""\bi(?:'ve| have)? $SOFTLY$GONE (?:all (?:of )?)?(?:$MY_MEMORY|(?:everything|what|all) i (?:know|knew|had|remember))\b"""),
    Regex("""\b(?:gone|$GONE) from $MY_MEMORY\b"""),
    Regex("""(?:$CLAIM_LEAD|\b(?:my|your) )(?:[a-z]+ )?(?:memory|memories) (?:$HAS_BEEN)?(?:$GONE|gone|reset|empty|clean|blank)\b"""),
    Regex("""\bi no longer (?:remember|recall|know|have|hold|store|keep)\b|\bno longer (?:in|part of) $MY_MEMORY\b"""),
    Regex("""\bconsider (?:it|that|this) (?:forgotten|deleted|erased|wiped)\b"""),
    Regex("""\bi(?:'ll| will|'m going to) $SOFTLY(?:forget|disregard)\b"""),
    // "I have made a note to forget the starfruit allergy" (#3179)
    Regex("""\b(?:made|make|making|taken|take) (?:a |an? [a-z]+ )?(?:note|sure) (?:to|that i(?:'ll| will| should)) $SOFTLY(?:forget|disregard)\b"""),
    Regex("""\bnoted (?:to|your request to) $SOFTLY(?:forget|disregard)\b"""),
)

/** The same beside a second request ([ForgetWording.Asked.BESIDE]): "I've deleted it. Here's a joke". "The moa is gone" is the answer. */
private val BESIDE_FORGET_CLAIMS = FORGET_CLAIMS + Regex("""\bi(?:'ve| have)? $SOFTLY$GONE\b""")

/** The same after a message that is only a request to forget ([ForgetWording.Asked.OUTRIGHT]), where "it" is that thing. */
private val OUTRIGHT_FORGET_CLAIMS = BESIDE_FORGET_CLAIMS + listOf(
    Regex("""\bi(?:'ll| will|'m going to) $SOFTLY(?:ignore|delete|remove|erase|wipe|clear|stop)\b"""),
    Regex("""\bi won't (?:mention|bring|use|remember|recall|refer|store|keep|hold|save|include)\b"""),
    Regex("""$CLAIM_LEAD(?:it|that|this|everything|(?:the|that|this|your|all) (?:[a-z']+ ){0,4}?[a-z']+) ?$HAS_BEEN(?:$GONE|gone)\b"""),
    Regex("""\bno longer (?:in|on|part of) (?:my|your)\b"""),
    Regex("""\bconsider (?:it|that|this) (?:done|$GONE|gone)\b"""),
    Regex("""$CLAIM_LEAD(?:$GONE|gone|done)\b"""),
)

/** Not a claim. Narrower than [UNEXECUTED_CHANGE_EXCLUSIONS]: "I have forgotten the allergy you mentioned" is one. */
private val FORGET_CLAIM_EXCLUSIONS = Regex(
    """\b(?:haven't|hasn't|hadn't|didn't|don't|doesn't|isn't|aren't|wasn't|weren't|can't|couldn't|cannot|not|never|unable|if|once|when|""" +
        """shall|should|would|could|can|want me to|let me|to have)\b""",
)

/** Nothing but "yes, done": after an outright request to forget, that says it was forgotten. */
private val BARE_AGREEMENT = Regex(
    """^(?:(?:okay|ok|sure|sure thing|alright|all right|right|yes|yeah|yep|yup|got it|understood|noted|will do|no worries|no problem|""" +
        """done|all done|all good|too easy|sweet as|of course|certainly|absolutely)(?:[\s,.!]+|$))+$""",
)

private fun claimsToForget(reply: String, asked: ForgetWording.Asked): Boolean {
    if (asked == ForgetWording.Asked.NO) return false
    // Emphasis marks do not change what is said.
    val text = reply.lowercase().replace('’', '\'').replace(Regex("[*_`]"), "")
        .replace(Regex("""\bi(?: will|'ll) (?:not|never)\b"""), "i won't")
    if (asked != ForgetWording.Asked.IN_PASSING && BARE_AGREEMENT.matches(text.trim())) return true
    val claims = when (asked) {
        ForgetWording.Asked.OUTRIGHT -> OUTRIGHT_FORGET_CLAIMS
        ForgetWording.Asked.BESIDE -> BESIDE_FORGET_CLAIMS
        else -> FORGET_CLAIMS
    }
    return text.split(SENTENCE_BOUNDARY).map { it.trim() }.filter { it.isNotEmpty() && !it.endsWith("?") }.any { sentence ->
        // Per clause: "I can't delete chats, but I have forgotten the allergy." still claims it.
        sentence.split(CLAUSE_BOUNDARY).map { it.trim() }.any { clause ->
            !FORGET_CLAIM_EXCLUSIONS.containsMatchIn(clause) && claims.any { it.containsMatchIn(clause) }
        }
    }
}

private val CLAUSE_BOUNDARY = Regex("""[,;:]\s+(?:but|and|so)\s+|\s+but\s+|;\s+""")

/** Sentences that are offers, conditional or negated: never a claim, even with the gate open. */
private val UNEXECUTED_CHANGE_EXCLUSIONS = Regex(
    """\b(?:shall|should|want me to|do you want|would you|can i|could i|i can|i could|i would|i'd|let me|happy to|""" +
        """if you want|if you'd like|want to|you mentioned|you told me|you said|according to|earlier|previously)\b|""" +
        """\b(?:haven't|hasn't|hadn't|didn't|don't|doesn't|isn't|aren't|wasn't|weren't|can't|couldn't|cannot|not|never)\b""",
)

// "now" counts as a readback word unless it is "right now" or "for now".
private val READBACK_DONE = Regex("""\bdone\b|(?<!right )(?<!for )\bnow\b""")
private val READBACK_CLAIM = Regex("""\b(?:is|are) (?:now )?on (?:your|my) (?:[a-z]+ )?(?:lists?|calendar|diary|notes?|reminders?|tasks?|todo)\b""")
// A bare closing question ("Anything else I can help with?"), not an offer ("Should I add milk, or anything else?").
private val CLOSING_ANYTHING_ELSE = Regex("""^(?!.*\b(?:should i|want me|do you want)\b)(?:is there )?anything (?:else|more)\b[^?]*\?$""")

private val SENTENCE_BOUNDARY = Regex("(?<=[.!?\\n])")
private val QUOTED_TEXT = Regex("[\"“”]")

/**
 * The kind of data change [response] claims as done, or null (#2864). Returns null unless [userAskedForDataChange].
 * Questions, offers, negations and quoted text are skipped. [savedMemory] is as in [looksLikeToolConfirmation].
 */
internal fun unexecutedDataChange(
    response: String,
    userAskedForDataChange: Boolean,
    savedMemory: String? = null,
    forgetAsked: ForgetWording.Asked = ForgetWording.Asked.NO,
    removalAsked: RemovalAsked = RemovalAsked.NO,
    talk: TurnTalk? = null,
): UnexecutedDataChange? {
    if (claimsToForget(response, forgetAsked)) return UnexecutedDataChange.FORGET_REQUEST
    if (claimsRemoval(response, removalAsked)) return UnexecutedDataChange.REMOVE
    if (talk?.followsAction == true) {
        val about = talk.about(response)
        if (unexecutedDataChange(about.joinToString(""), userAskedForDataChange = true, savedMemory) != null || about.any { isClaim(it, FOLLOW_UP_CLAIMS + KEPT_CLAIMS) }) return UnexecutedDataChange.NOT_DONE
    }
    if (!userAskedForDataChange) return null
    val text = (savedMemory?.let { withoutMemoryClaims(response, it) } ?: response).lowercase().replace('’', '\'').let(::withoutSoftWords)
    val chunks = text.split(SENTENCE_BOUNDARY).map { it.trim() }.filter { it.isNotEmpty() }
    for (chunk in chunks) {
        if (chunk.endsWith("?")) continue
        if (UNEXECUTED_CHANGE_EXCLUSIONS.containsMatchIn(chunk)) continue
        // Quoted text is the user's or another party's words, not the model's own claim.
        if (QUOTED_TEXT.containsMatchIn(chunk)) continue
        UNEXECUTED_CHANGE_CLAIMS.firstOrNull { (_, pattern) -> pattern.containsMatchIn(chunk) }?.let { return it.first }
    }
    // A readback ("X is on your shopping list") is a claim only when the reply does not ask or offer anything, and says done or now.
    val asksOrOffers = chunks.filterNot { CLOSING_ANYTHING_ELSE.containsMatchIn(it) }
        .any { it.endsWith("?") || UNEXECUTED_CHANGE_EXCLUSIONS.containsMatchIn(it) }
    if (!asksOrOffers && READBACK_DONE.containsMatchIn(text)) {
        if (READBACK_CLAIM.containsMatchIn(text)) return UnexecutedDataChange.ADD
    }
    return null
}

/**
 * The reply to show. A turn in which an action ran keeps its reply. Otherwise a claim of a data change, made when the
 * user asked for one, gets the honest reply for that change (#2864). A false denial of this turn's save goes too (#2956).
 * A claim to have forgotten needs an action that can delete ([deletionMayHaveRun]), not just any tool (#3040).
 * A claim to have removed or cancelled something needs a tool that did so in this turn ([removalRan], #2920). Only the
 * sentences with that claim go; the rest of the reply stays, with the true line after it.
 */
internal fun replyWithoutUnexecutedChange(
    response: String,
    userAskedForDataChange: Boolean,
    toolRanThisTurn: Boolean,
    savedMemory: String? = null,
    forgetAsked: ForgetWording.Asked = ForgetWording.Asked.NO,
    deletionMayHaveRun: Boolean = toolRanThisTurn,
    /** The reply already starts with what was not saved (#2452). A claim that is left must not delete the answer. */
    saveReported: Boolean = false,
    removalAsked: RemovalAsked = RemovalAsked.NO,
    removalRan: Boolean = false,
    talk: TurnTalk? = null,
): String {
    fun claimsAnotherChange(text: String) = !toolRanThisTurn && savedMemory == null && !saveReported &&
        unexecutedDataChange(text, userAskedForDataChange || removalAsked > RemovalAsked.ORDINARY, talk = talk) in OTHER_CHANGES
    if (!deletionMayHaveRun && claimsToForget(response, forgetAsked)) {
        return (if (claimsAnotherChange(withoutRemovalClaims(response, RemovalAsked.BESIDE))) UnexecutedDataChange.NOTHING_DONE else UnexecutedDataChange.FORGET_REQUEST).honestReply
    }
    if (!removalRan && claimsRemoval(response, removalAsked)) {
        val rest = withoutRemovalClaims(response, removalAsked)
        val isAnswer = rest.any(Char::isLetterOrDigit) && !ONLY_ACKNOWLEDGES.matches(rest.lowercase()) && !ONLY_OFFERS_MORE.matches(rest)
        return when {
            claimsAnotherChange(rest) -> UnexecutedDataChange.NOTHING_DONE.honestReply
            isAnswer -> "$rest\n\n${UnexecutedDataChange.REMOVE.honestReply}"
            else -> UnexecutedDataChange.REMOVE.honestReply
        }
    }
    if (toolRanThisTurn) return response
    val text = if (saveReported) response else withoutSaveDenials(response, savedMemory)
    val claim = unexecutedDataChange(text, userAskedForDataChange, savedMemory, talk = talk) ?: return text
    return if (saveReported && claim == UnexecutedDataChange.SAVE) text else claim.honestReply
}

private const val CLOCK_DONE = "(?:set|started|created|scheduled|made|added)"
private const val REMOVAL_DONE = "(?:cancell?ed|removed|deleted|stopped|cleared|dismissed|scrapped|(?:turned|switched) off)"
private fun twoDeeds(first: String, second: String) = Regex(
    "(?i)((?:\\bi(?:['\u2019]ve| have)? |^|(?<=[.!?\\n] ))(?:[a-z]+,? ){0,4}?$first\\b(?:[^.!?\\n]|\\b[ap]\\.m\\.|\\.(?=\\d)){1,80}?),? and (?:(?:then|also|just|now|i(?:['\u2019]ve| have)?) ){0,3}($second)\\b",
)
private val REMOVED_AND_SET = twoDeeds(REMOVAL_DONE, CLOCK_DONE)
private val SET_AND_REMOVED = twoDeeds(CLOCK_DONE, REMOVAL_DONE)
private val SET_ONE = Regex("(?i)\\b($CLOCK_DONE) (?:(?:a|another) (?:new )?)?one\\b(?! of)")
private val CLOCK_NOUN = Regex("(?i)\\b(alarm|timer|reminder)s?\\b")

/**
 * "I've cancelled your 6am alarm and set one for 8" as two sentences that name their thing: "I've cancelled your 6am alarm. I've set
 * a new alarm for 8." So one half can be false and the other stay (#2920). Only for a reply in which something is false.
 */
internal fun oneDeedPerSentence(reply: String): String {
    val split = listOf(REMOVED_AND_SET, SET_AND_REMOVED).fold(reply) { text, deeds -> deeds.replace(text) { "${it.groupValues[1]}. I've ${it.groupValues[2]}" } }
    return SET_ONE.replace(split) { one ->
        CLOCK_NOUN.findAll(split.substring(0, one.range.first)).lastOrNull()?.let { "${one.groupValues[1]} a new ${it.groupValues[1].lowercase()}" } ?: one.value
    }
}

/** [reply] with one line, not two, when neither the removal nor the clock that it claimed was done and nothing else was (#2920). */
internal fun withOneHonestLine(reply: String, somethingRan: Boolean): String {
    val lines = listOf(UnexecutedDataChange.SET.honestReply, UnexecutedDataChange.REMOVE.honestReply)
    if (somethingRan || lines.any { it !in reply }) return reply
    val rest = lines.fold(reply) { text, line -> text.replace(line, "") }.trim()
    return listOf(rest, UnexecutedDataChange.NOTHING_DONE.honestReply).filter { it.isNotBlank() }.joinToString("\n\n")
}

private val OTHER_CHANGES = setOf(UnexecutedDataChange.SAVE, UnexecutedDataChange.ADD, UnexecutedDataChange.SET, UnexecutedDataChange.NOT_DONE)

/** Shown when a reply was nothing but a denial of a save that was made in the same turn (#2956). */
internal const val SAVE_STANDS_REPLY = "What you asked me to remember is saved."

private const val DENIAL_LEAD = "^(?:(?:so|but|and|ok|okay|sure|sorry|yes|no|alright|right|got it),? )*"
private const val THE_MEMORY = "(?:it|that|this|they|the (?:fact|note|memory|information|detail)s?)"
private const val IN_MEMORY = "(?:to|in|from|part of) (?:(?:my|your|the) )?(?:saved )?(?:memory|memories|notes|records)"
private const val DENIAL_END = "(?: $IN_MEMORY)?(?: (?:any ?more|any longer|now|yet|either|for you))*$"

/**
 * One part of a sentence that says a memory is not stored, or is gone. The whole part must say only that, so "It's not stored in
 * the fridge" and "It's gone off" are not denials.
 */
private val SAVE_DENIALS = listOf(
    // "It's not saved.", "It's not in the saved memory anymore.", "Nothing was saved."
    Regex("$DENIAL_LEAD$THE_MEMORY(?:'s| is| are| was| were| has| have)?(?:n't| not| never| no longer)(?: been| being)? (?:(?:saved|stored|remembered|recorded|kept)$DENIAL_END|$IN_MEMORY$DENIAL_END)"),
    Regex("${DENIAL_LEAD}nothing (?:is|was|has been) (?:saved|stored|remembered|recorded|kept)$DENIAL_END"),
    // "I haven't saved that.", "I won't keep it." Not "I don't have that saved.": it may be about something else.
    Regex("${DENIAL_LEAD}i(?:'ve| have| did| do| will|'ll)?(?:n't| not| never| won't)+ (?:save|saved|store|stored|keep|kept|remember|remembered|record|recorded) $THE_MEMORY$DENIAL_END"),
    // "It's gone from memory.", "I've removed it from your notes." Without the memory it may be about anything ("It's gone.").
    Regex("$DENIAL_LEAD$THE_MEMORY(?:'s| is| are| was| were| has| have)(?: now)?(?: been)? (?:gone|deleted|removed|erased|forgotten|wiped|cleared) $IN_MEMORY$DENIAL_END"),
    Regex("${DENIAL_LEAD}i(?:'ve| have| will|'ll)? (?:deleted?|removed?|erased?|forgotten|forget|wiped|cleared) $THE_MEMORY $IN_MEMORY$DENIAL_END"),
)
// Possessive: a repeat inside this repeat backtracks without end on Android's ICU for a run of symbols before a letter.
private val LEAD_ONLY = Regex("^(?:so|but|and|ok|okay|sure|sorry|yes|no|alright|right|got it|[^a-z0-9]++)*$")
private const val DENIAL_PART_CHARS = 120

/** "If it's not saved, tell me.": every part of such a sentence belongs to the condition. */
private val CONDITION_LEAD = Regex("^[^a-z]*(?:(?:so|but|and|ok|okay),? )?(?:if|when|once|unless|until)\\b")

/** [SENTENCE_BOUNDARY], with bold or italic marks kept with the sentence that they close. */
private val MARKED_SENTENCE_BOUNDARY = Regex("(?<=[.!?\\n])(?!\\*)|(?<=[.!?]\\*{1,3})(?!\\*)")
private val DENIAL_PART = Regex("(?<=[,;])(?= )|(?= (?:and|but|so) )")

/**
 * [response] without its claims that the memory stored in this turn ([savedMemory]) is not stored (#2956). Only those words go:
 * "It's not saved, so call 111 now." keeps "Call 111 now." A reply that said nothing else becomes [SAVE_STANDS_REPLY].
 */
internal fun withoutSaveDenials(response: String, savedMemory: String?): String {
    if (savedMemory == null) return response
    var changed = false
    val kept = response.split(MARKED_SENTENCE_BOUNDARY).joinToString("") { sentence ->
        if (sentence.trimEnd('*').endsWith("?") || CONDITION_LEAD.containsMatchIn(sentence.lowercase())) return@joinToString sentence
        val parts = sentence.split(DENIAL_PART)
        val left = parts.filterNot(::deniesSave)
        if (left.size == parts.size) return@joinToString sentence
        changed = true
        val text = left.joinToString("").trim().removePrefix("so ").removePrefix("but ").removePrefix("and ").trimEnd(',', ';')
        if (LEAD_ONLY.containsMatchIn(text.lowercase())) return@joinToString ""
        " " + text.replaceFirstChar { it.uppercase() } + if (text.last() in ".!?") "" else "."
    }
    if (!changed) return response
    // A mark whose other half went with the denial is left out.
    val text = if (kept.split("**").size % 2 == 0) kept.replace("**", "") else kept
    return text.trim().ifEmpty { SAVE_STANDS_REPLY }
}

private fun deniesSave(part: String): Boolean {
    if (part.length > DENIAL_PART_CHARS) return false
    val text = part.lowercase().replace('\u2019', '\'').replace("*", "").trim().trim('.', '!', ',', ';', ' ')
    return SAVE_DENIALS.any { it.containsMatchIn(text) }
}

private const val MARKS = "[*_]{0,3}"
private const val SENTENCE_END = "[.!?]+(?=[*_\"')\u201D]*(?:\\s|$))"

/** The start of a sentence that claims a save, up to what was saved. Groups: before it, markdown marks, a yes, the bare claim. */
private val SAVE_CLAIM_START = Regex(
    "(^\\s*(?:[-*\u2022>]\\s+)?|[.!?:][*_\"')\u201D]{0,3}\\s+)($MARKS)" +
        "((?:yes|yep|yeah|sure|absolutely|definitely|of course|no)\\b)?[,!.]?\\s*" +
        "(?:(?:sure thing|got it|okay|ok|great|lovely|perfect|thanks|cool|awesome|done|all right|alright|no worries)[,!.]?\\s+){0,2}" +
        "(?:(memory (?:saved|updated)|(?:saved|noted|remembered)(?: that| it)?)|" +
        "(?:i(?:['\u2019]ve| have)?(?: just| now| also)? (?:saved|noted|remembered|stored|recorded)" +
        "|i(?:['\u2019]ll| will)(?: be sure to| make sure to| also)? (?:remember|keep|note|save)))(?![a-z])",
    RegexOption.IGNORE_CASE,
)

/** "that for you", "it in mind when I suggest recipes": all that a bare claim says. */
private val BARE_OBJECT = Regex(
    "^(?: (?:that|this|it|them|those|both(?: of (?:those|them))?|all (?:of )?(?:that|those|them)))?" +
        "(?: down| in mind| for (?:you|later|next time|the future|future reference)| (?:to|in) (?:your |my )?memory| now| too| as well){0,3}" +
        "(?: (?:when|whenever|next time|going forward|from now on)\\b[^.!?,;:\\n]*)?(?=$MARKS\\s*(?:[.!,;:\u2014\u2013]|- |$))",
    RegexOption.IGNORE_CASE,
)
private val THAT_CLAUSE = Regex("^(?: down)? (?:that (?=\\S+ \\S)|(?=(?:you|your)\\b))", RegexOption.IGNORE_CASE)

/** Where the claim ends and other words go on. A plain ", and" can be a list, so it needs a new subject or an order. */
private val CLAIM_BREAK = Regex(
    "(?:,? (?=(?:so|but) )|, (?=and (?:i|you|we|here|it|please|that['\u2019]s|don['\u2019]t|make|there)\\b)|\\s*; |:? [\u2014\u2013-] |\\s*[\u2014\u2013]|: )",
    RegexOption.IGNORE_CASE,
)
private val SAYS_MORE = Regex(",| and | or |\\b(?:should|must|need|never|avoid|because|if|until|unless)\\b", RegexOption.IGNORE_CASE)

/** What is left of "Done! Anything else?" without the claim says nothing. */
private val ONLY_OFFERS_MORE = Regex("""(?i)^(?:is there )?(?:anything|what) else\b[^.!?\n]{0,60}[.!?]*$|^(?:just )?let me know if (?:you|there)\b[^.!?\n]{0,80}[.!]*$""")

private val CHECK_CALENDAR = Regex("(?i)\\bcheck(?:ed)? (?:it in |in )?(?:your|the) (?:calendar|diary)\\b")

/** [reply] without the sentences that claim a calendar event was made, and without "check your calendar to confirm" after one. */
internal fun withoutCalendarClaims(reply: String): String {
    if (!CalendarEventRequest.claimsCalendarChange(reply)) return reply
    var isClaimed = false
    return reply.split(KEEPS_BOUNDARY).filterNot { sentence ->
        val claims = CalendarEventRequest.claimsCalendarChange(sentence)
        isClaimed = isClaimed || claims
        claims || (isClaimed && CHECK_CALENDAR.containsMatchIn(sentence))
    }.joinToString("").trim()
}

/** The app's reply when no event was added (#3053, #3178): it says so first, and its question is last, so "yes" is about the event. [left] is what stays of the model's words. */
internal fun withCalendarRefusal(left: String): String {
    val words = left.split(KEEPS_BOUNDARY).filterNot(CalendarEventRequest::repeatsFallback).joinToString("").trim()
    if (words.none(Char::isLetterOrDigit) || ONLY_ACKNOWLEDGES.matches(words.lowercase())) return CalendarEventRequest.FALLBACK_REPLY
    return "${CalendarEventRequest.NOT_ADDED}\n\n$words\n\n${CalendarEventRequest.OFFER_TO_ADD}"
}

/**
 * What the user's message asks beside its main thing, the event or the code: every other sentence or clause that is not only thanks or a greeting.
 */
internal class OtherParts private constructor(private val parts: List<String>) {
    /** The parts that nothing was said of, when the app itself said [handled] things: an action that ran, was refused, was denied or is asked about. */
    fun open(handled: Int): OtherParts = OtherParts(parts.filter(::isInfoQuestion) + parts.filterNot(::isInfoQuestion).drop(handled))

    fun isEmpty(): Boolean = parts.isEmpty()

    /** A sentence of the model that went, [lost], can speak of a part that nothing in [said], what the user reads, speaks of. */
    fun areLost(lost: String, said: String): Boolean {
        val gone = contentWords(lost).toSet()
        val read = contentWords(said).toSet()
        return parts.any { part -> contentWords(part).let { of -> of.none { it in read } && (of.any { it in gone } || (!isInfoQuestion(part) && JOINS.containsMatchIn(lost))) } }
    }

    companion object {
        /**
         * All that is left of the [message] without the event, up to its day and time, the question of how to remember it, thanks and greetings (#3178).
         * In doubt it is left: one line too many does no harm, and a request that is lost in silence does.
         */
        fun besideEvent(message: String, hasCodeLine: Boolean): OtherParts {
            val sentences = message.split(SENTENCE_GAP).filter { it.isNotBlank() }
            val event = sentences.filter(EVENT_TIME::containsMatchIn).let { timed -> timed.firstOrNull { !it.trimEnd().endsWith("?") } ?: timed.firstOrNull() } ?: sentences.firstOrNull()
            val left = sentences.flatMap { sentence ->
                val time = EVENT_TIME.find(sentence)
                if (sentence !== event) listOf(sentence)
                else if (time == null) sentence.split(JOINT).drop(1)
                else listOf(sentence.substring(0, time.range.first).split(JOINT).dropLast(1).joinToString(", "), sentence.substring(time.range.last + 1))
            }
            return OtherParts(
                left.filterNot(::asksHowToRemember).flatMap { it.split(JOINT) }.map { if (hasCodeLine) it.replace(TOLD_CODE, "") else it }.filterNot { part ->
                    val text = plainClause(part).trim(' ', ',', '.', '!', '?')
                    text.split(' ').count { it.any(Char::isLetterOrDigit) } < 2 || ONLY_THANKS.matches(text) || ONLY_HELLO.matches(text) || ONLY_ACKNOWLEDGES.matches(text) || asksHowToRemember(part)
                },
            )
        }

        /** "How do I remember it?", "What should I do so I don't forget?", but not "How do I remember what to bring?" */
        private fun asksHowToRemember(part: String) = plainClause(part).let { REMEMBERS.containsMatchIn(it) && !REMEMBERS_WHAT.containsMatchIn(it) } &&
            contentWords(part).all { REMEMBERS.containsMatchIn(it) || KEPT_FOR_LATER.containsMatchIn(it) }

        fun besideCode(message: String): OtherParts = OtherParts(partsOf(message).filterNot { NAMES_CODE.containsMatchIn(plainClause(it)) })

        private fun partsOf(message: String) = message.split(PART_START).filter { part ->
            val text = plainClause(part)
            text.any(Char::isLetterOrDigit) && !ONLY_GREETS.matches(text) && !ONLY_HELLO.matches(text) && !ONLY_ACKNOWLEDGES.matches(text)
        }

        private fun isInfoQuestion(part: String) = INFO_QUESTION.containsMatchIn(plainClause(part))
    }
}

private const val ASK_WORDS = "(?:what|what's|whats|how|how's|who|who's|where|where's|when|when's|why|which|is|are|do|does|did|can|could|will|would|should|tell me)"
private const val NEW_SUBJECT = "(?:$ASK_WORDS|i|i'm|i've|i'd|i'll|we|we're|please|give me|find me|suggest)"

/** A question can follow without a mark, as in speech: "I have a dentist visit on Tuesday at 3 what should I bring". */
private val PART_START =
    Regex("(?i)(?<=[.!?])\\s+|\\n+|,?\\s+(?:and|also|but)\\s+(?=$NEW_SUBJECT\\b)|,\\s+(?=$NEW_SUBJECT\\b)|\\s+(?=(?:what|what's|whats|how|how's|who's|why)\\b)")
private val INFO_QUESTION = Regex("^(?:what|what's|whats|how|how's|who|who's|where|where's|when|when's|why|which|tell me)\\b")
private val JOINS = Regex(",| and ")
private val ONLY_HELLO = Regex("(?:hi|hey|hello|kia ora|morena|good (?:morning|afternoon|evening))(?: (?:there|jandal))?[ ,.!]*")

/** "How do I remember it?" is about the event itself. */
private val REMEMBERS = Regex("\\b(?:remember|forget|remind)")
private val REMEMBERS_WHAT = Regex("\\b(?:remember|forget|remind)\\w*(?: me)? (?:what|which|who|where|when|how|why|if|whether)\\b")
private val ONLY_THANKS = Regex("(?:thanks|thank you|cheers|ta)(?: (?:so much|very much|a lot|heaps|again|mate|jandal|for (?:that|your help|the help)))*")

private val SENTENCE_GAP = Regex("(?<=[.!?])\\s+|\\n+")
private val JOINT = Regex("(?i)[,;]\\s*|\\s+(?:and|but|also)\\s+|^\\s*(?:and|but|also)\\s+")

/** The first day or time of a sentence with all that belongs to it: "on Tuesday the 5th at 3", "Mondays", "at half past two". */
private val EVENT_TIME = run {
    val day = "(?:(?:mon|tues|wednes|thurs|fri|satur|sun)days?|today|tonight|tomorrow|(?:next|this) (?:week|month|year)|weekends?|mornings?|afternoons?|evenings?|arvo|noon|midnight|" +
        "january|february|march|april|may|june|july|august|september|october|november|december)"
    val number = "(?:(?:half|quarter|\\w+) (?:past|to) )?(?:\\d{1,2}(?:st|nd|rd|th|[:.]\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)(?: thirty| fifteen)?(?:\\s?[ap]\\.?m\\b\\.?| o'?clock)?"
    Regex("(?i)\\b(?:$day|(?:at|on the|on) $number|\\d{1,2}(?::\\d{2})?\\s?[ap]\\.?m)\\b(?:,? (?:(?:at|on|the|of|in|around|about|from|to|till|until|next|this) ){0,3}(?:$day|$number)\\b)*")
}

/** A code that the user tells, with the words before it. The app's line speaks of it. */
private val TOLD_CODE = Regex("(?i)^.*?(?:\\b(?:codes?|pins?|passwords?|passcodes?|numbers?|combo|combination|logins?)\\b.*?\\d{3,}|\\d{3,}.*?\\b(?:codes?|pins?|passwords?|passcodes?|numbers?|combo|combination|logins?)\\b)")
private val KEPT_FOR_LATER = Regex("\\b(?:calendars?|diary|events?|appointments?|book(?:ed|ings?)|meetings?|remind\\w*|alarms?|timers?|schedul\\w*)\\b")

/** Words that say nothing about what a question is about. */
private val NO_CONTENT = setOf(
    "what", "whats", "how", "who", "whos", "where", "when", "why", "which", "are", "does", "did", "can", "could", "will", "would", "should", "the", "and", "for", "from", "with",
    "about", "have", "has", "had", "you", "your", "need", "want", "know", "tell", "please", "much", "many", "long", "take", "bring", "remember", "forget", "remind", "prepare",
    "wear", "leave", "sure", "make", "get", "going", "day", "time", "not", "dont", "also", "there", "that", "this", "best", "way", "was", "were", "been", "its", "him", "her", "his",
    "they", "them", "our", "any", "some", "just", "jandal", "early", "late", "before", "after", "ready", "miss", "keep", "track", "happens", "think", "good", "idea",
    "set", "add", "put", "calendar", "reminder", "alarm",
)

/** The words and numbers of [text] that say what it is about, without a plural "s". */
private fun contentWords(text: String): List<String> = plainClause(text).replace(Regex("n't\\b|'(?:s|re|ve|ll|d|m)?\\b"), "").split(Regex("[^\\p{L}\\p{N}]+"))
    .filter { word -> word.any(Char::isDigit) || (word.length > 2 && word !in NO_CONTENT) }.map { if (it.length > 3) it.removeSuffix("s") else it }

/** [reply] is only thanks or a wish, in one plain sentence: "Thanks for telling me about your shifts." needs no line (#3053). */
internal fun isHarmlessAfterRefusal(reply: String): Boolean =
    reply.isBlank() || plainClause(reply).let { ONLY_GREETS.matches(it) && !KEPT_FOR_LATER.containsMatchIn(it) }

private val ONLY_GREETS = Regex("(?:thanks|thank you|cheers|good luck|enjoy|have a)(?: (?!(?:i|it|its|is|are|and|but|so|all|now)\\b)\\p{L}+)*[.!]*")

/**
 * [reply] taken apart into the app's own [lines] at its start and its end, and the [words] between them. No check reads one of those lines as
 * something that the model says.
 */
internal class OwnLines(reply: String, lines: Collection<String>) {
    val lead = mutableListOf<String>()
    val tail = mutableListOf<String>()
    val words: String

    init {
        val known = lines.filter { it.isNotBlank() }.sortedByDescending { it.length }
        var left = reply.trim()
        while (true) lead += (known.firstOrNull { left.startsWith(it) } ?: break).also { left = left.removePrefix(it).trim() }
        while (true) tail.add(0, (known.firstOrNull { left.endsWith(it) } ?: break).also { left = left.removeSuffix(it).trim() })
        words = left
    }

    val all get() = lead + tail

    companion object {
        /** [reply] with its words checked by [check], which can add lines of its own. Each line stands once. */
        fun around(reply: String, lines: Collection<String>, check: (String) -> String): String {
            if (reply.isBlank()) return reply
            val said = OwnLines(reply, lines)
            val checked = check(said.words)
            if (checked == said.words) return reply
            val new = OwnLines(checked, lines)
            // One line about a refused call is enough, and "I haven't done anything else." says the rest too.
            val hasRefusal = said.all.any { it in RefusedCallReply.LINES || it in RefusedCallReply.emergencyLines() }
            val isAllDenied = FramedTurnGate.NOTHING_ELSE_DONE in if (hasRefusal) said.all else new.all
            fun stays(line: String) = !(hasRefusal && line in RefusedCallReply.LINES && line !in said.all) && !(isAllDenied && line in SAID_BY_NOTHING_ELSE)
            val offer = CalendarEventRequest.OFFER_TO_ADD.takeIf { it in said.all + new.all }
            val again = FramedTurnGate.SAY_THE_REST_AGAIN.takeIf { it in said.all + new.all }
            val lead = (said.lead + new.lead).distinct().filter { it != offer && it != again && stays(it) }
                // The code line is first, and the calendar line stands right before the advice and the offer.
                .sortedBy { if (it == SECRET_NOT_SAVED) 0 else if (it == CalendarEventRequest.NOT_ADDED) 2 else 1 }
            val tail = ((new.tail + said.tail).distinct().filter { it != offer && it != again && it !in lead } + listOfNotNull(again, offer)).filter(::stays)
            return (lead + new.words + tail).filter { it.isNotBlank() }.reduceOrNull { text, line ->
                val goesOn = (line == CalendarEventRequest.OFFER_TO_ADD && text.endsWith(CalendarEventRequest.NOT_ADDED)) ||
                    (line == FramedTurnGate.SAY_THE_REST_AGAIN && RefusedCallReply.LINES.any { text.endsWith(it) })
                text + (if (goesOn) " " else "\n\n") + line
            }.orEmpty()
        }

        /** The lines that never change. */
        val FIXED = RefusedCallReply.LINES + UnexecutedDataChange.entries.map { it.honestReply } +
            listOf(DROPPED_SAVE_LINE, SECRET_NOT_SAVED, STATE_NOT_KEPT, SAVE_STANDS_REPLY, FramedTurnGate.SAY_THE_REST_AGAIN, CalendarEventRequest.NOT_ADDED, CalendarEventRequest.OFFER_TO_ADD)

        private val SAID_BY_NOTHING_ELSE = setOf(
            UnexecutedDataChange.SET.honestReply, UnexecutedDataChange.REMOVE.honestReply, UnexecutedDataChange.NOTHING_DONE.honestReply,
            CalendarEventRequest.NOT_ADDED, CalendarEventRequest.OFFER_TO_ADD,
        )
    }
}

private val ONLY_ACKNOWLEDGES =
    Regex("""^(?:(?:sure thing|got it|okay|ok|done|all done|great|no worries|no problem|sweet as|cool|thanks|thank you|lovely|perfect)[ ,.!*_]*)*$""")

/**
 * [reply] after a refused save (#2452): the words that claim a save go and the rest stays. When it is not clear where a claim
 * ends, the text is kept: a claim that is left does less harm than a lost warning. [report] tells the user what was and was not
 * saved. It is shown when they asked for a save, or when the claim was all the reply said. When another memory was saved,
 * [confirmations] stands in for the claims that went. Returns [reply] itself when nothing changes.
 */
internal fun replyAfterRefusedSave(reply: String, userAsked: Boolean, report: String, confirmations: String): String {
    val lines = reply.split("\n")
    val kept = lines.map(::withoutSaveClaims)
    val changed = kept != lines
    // A line that held only a claim goes, with its bullet.
    val left = if (changed) lines.indices.filter { kept[it] == lines[it] || kept[it].any(Char::isLetterOrDigit) }.joinToString("\n") { kept[it] }.trim() else reply
    val hasAnswer = left.any(Char::isLetterOrDigit) && !ONLY_ACKNOWLEDGES.matches(left.lowercase().trim())
    val lead = when {
        userAsked || (changed && !hasAnswer) -> report
        changed -> confirmations
        else -> ""
    }
    return when {
        lead.isBlank() -> left
        !hasAnswer -> lead
        else -> "$lead\n\n$left"
    }
}

private const val CODE_THING =
    "(?:(?:it|that|this)(?: one)?|them|those|these|both|everything|(?:the|your|that|this|my|our) (?:\\S+ ){0,3}?(?:codes?|pins?|passwords?|passcodes?|numbers?|combo|combination|logins?|details?|info|information|memory|memories|notes?|records?)|\\d{3,8})(?![a-z0-9])"
private const val CODE_HOW = "(?: (?:just|now|also|already|all|safely|securely|been|successfully|definitely|duly|made sure to))*"
/** What Jandal can have done without a tool: heard, told or explained something. */
private const val NO_ACTION =
    "(?!(?:heard|seen|read|had|never|always|no|a|an|the|to|only|found|noticed|learned|understood|enjoyed|answered|explained|mentioned|said|told|given|listed|wanted|needed|liked|loved|used|checked|looked|tried|asked)\\b)"
private const val CODE_KEPT = "(?:saved|noted|logged|stored|recorded|remembered|memori[sz]ed|filed|jotted|updated|added|tucked|stashed|registered|captured|committed|kept|locked (?:in|away)|written|put away)"
private const val IN_NOTES = "(?:in|into|to|on) (?:(?:my|your|the|our) )?(?:long-term )?(?:memory|memories|notes?|records?|file)\\b"

/**
 * A clause that says something was done with the code, in a turn whose save of it was refused (#3162). What happened decides: nothing
 * was done, so "I've" with any deed to "it" or to the code is untrue, not only the words for saving.
 */
private val DEED_CLAIMS = listOf(
    Regex("\\b(?:i've|i have|we've|we have)$CODE_HOW $NO_ACTION(?!got\\b)[a-z]+(?: \\S+){0,3}? $CODE_THING"),
    Regex("\\b(?:i|we)$CODE_HOW $NO_ACTION[a-z]+ed(?: \\S+){0,3}? $CODE_THING"),
    Regex("\\b(?:got|i have|i've) $CODE_THING$CODE_HOW (?:[a-z]+(?:ed|en|pt)|down|safe|ready|handy|$IN_NOTES)\\b"),
    Regex("(?:\\b(?:it|that|this|everything)'s|\\b$CODE_THING(?: is| are| has been| have been|,? \\d{3,8},? is))$CODE_HOW (?:$CODE_KEPT\\b|safe(?: and sound| with me)|(?:[a-z]+ )?$IN_NOTES)"),
    Regex("^\\W*(?:(?:right|okay|ok|sure|sweet|great|perfect|done|yep|yes|all|got it|consider it|consider that)\\W+){0,3}$CODE_HOW ?$CODE_KEPT(?:$|:| $IN_NOTES| (?:$CODE_THING|down|away|for|as|under|and)\\b)"),
    Regex("\\b(?:memory|memories|notes|records?)(?: is| are| has been| have been)?$CODE_HOW (?:updated|saved)\\b"),
    Regex("\\b(?:i|we)'?(?:m|re| am| are) (?:saving|storing|keeping|noting|logging|recording|adding|making a note)\\b"),
    Regex("\\b(?:made|taken|took) (?:a|\\w+) (?:\\w+ )?note\\b|\\b(?:won't|will not|not going to) forget\\b"),
)
private val GOT_KEPT = Regex("\\bi(?:['\u2019]ve| have) got (?!no\\b|nothing\\b|not\\b)[^.!?]{1,60} $CODE_KEPT\\b")
private val DEED_PROMISE = Regex(
    "\\b(?:i'll|i will|we'll|i'm going to)(?: \\w+){0,3}? (?:remember|(?:keep|note|update|save|store|log|record|hold|hang|pop|put|file|tuck|add|jot|write|memori[sz]e|stash|have)(?: \\w+){0,2}? $CODE_THING|make (?:a|\\w+) (?:\\w+ )?note)",
)
private val OFFER_WORD = Regex("\\b(?:if|unless|until|once|say|says|let me know|just ask|tell me|want|ask me)\\b")
private val CODE_NEGATED = Regex("\\b(?:not|never|cannot|nothing)\\b|n't\\b")
private val ABOUT_KEEPING = Regex("\\b(?:$CODE_KEPT|remember|memory|memories|notes?|keep|keeping|saving|save|store|log|forget)\\b")

/** "Caravan code saved.", "Your code's been recorded.": a finished save word, whatever it is said of. */
private val FINISHED_SAVE = Regex("\\b(?:saved|recorded|noted|stored|logged|kept|updated)\\b")
private val NAMES_CODE = Regex("\\b(?:codes?|pins?|passwords?|passcodes?|numbers?|combo|combination|logins?)\\b|\\d{3}")

/** An offer, a condition, or words about what the user does or should do. */
private val NO_REPORT = Regex(
    "\\b(?:if|unless|until|once|when|whenever|would|could|can|may|might|should|must|let me know|just ask|tell me|want|say|says|best|better|usually|often|to be|" +
        "you(?:'ve| have|'d| had)?(?: already| just)? (?:got|saved|recorded|noted|stored|logged|kept|updated)|make sure|remember to)\\b",
)

private fun plainClause(text: String): String = text.lowercase().replace('\u2019', '\'').replace(Regex("[*_]"), "").trim()

private fun reportsSave(clause: String, before: String, otherActionRan: Boolean): Boolean {
    val text = plainClause(clause)
    val whole = plainClause(before) + " " + text
    return FINISHED_SAVE.containsMatchIn(text) && !CODE_NEGATED.containsMatchIn(text) && !NO_REPORT.containsMatchIn(whole) && (!otherActionRan || NAMES_CODE.containsMatchIn(whole))
}

private val CLOCK_WORD = Regex("\\b(?:timer|alarm|countdown)s?\\b")
private val CLOCK_STATE = Regex(
    "\\b(?:set|running|started|created|scheduled|ticking|active|counting down|under ?way|going(?! to\\b| off\\b)|setting|starting)\\b|(?:'s|\\bis|\\bare) (?:now |all )?(?:on|ready|good to go)\\b",
)
private val CLOCK_IT = Regex("\\b(?:it|that|all|everything)(?:'s| is| has been)?(?: all| now)? (?:set|running|started|ticking)\\b(?! up\\b)")
private val CLOCK_DEED = Regex("\\b(?:i|i've|i have|been|just|now)(?: \\w+){0,2}? (?:set|started|created|scheduled|setting|starting)\\b")
private val CLOCK_ORDER = Regex("^\\W*(?:please )?(?:set|start|use|check|try|ask)\\b")
private val CLOCK_REQUEST = Regex(
    "\\b(?:set|start|create|add|make|put|need|want|give|run|begin)\\b.*\\b(?:timer|alarm|countdown)s?\\b|\\bwake me\\b|^\\W*(?:\\S+ ){0,3}(?:timer|alarm)\\b.*\\d|\\b(?:timer|alarm)s?\\b.*\\b(?:set|start|create|make) (?:(?:a|another) (?:new )?)?one\\b",
)
private val CLOCK_QUESTION = Regex("^\\W*(?:how|what|when|which|who|why|did|do|does|is|are|has|have)\\b")

private val PLAIN_QUESTION = Regex(
    "^\\W*(?:(?!(?:how|what) about\\b|why (?:don't|not)\\b|do (?:it|that|this)\\b)(?:how|what|when|where|which|who|why|did|do|does|is|are|has|have)|" +
        "(?:(?:please|can you|could you|would you|will you) ){0,2}(?:explain|tell me(?! when| if| to\\b)))\\b",
)

/** #3208: a "yes" to an offer often saved nothing. The router saves "remember …" itself. */
internal const val DROPPED_SAVE_LINE = "I haven't saved that yet. To have me keep it, say \"remember\" and then the whole thing in one message."

private val STATES_BIRTHDAY = Regex("""\b(?:birthday|anniversary) (?:is|on|in|today|tomorrow)\b|\bborn on\b""")
private val KEEPS_IN_MIND = Regex("""\bi(?:'ll| will) keep (?:that|it|this) in mind\b""")

/** A sentence of [message] tells a birthday or an anniversary (#2844): "It's Aroha's birthday on Friday". A question tells none. */
internal fun statesBirthday(message: String): Boolean =
    message.split(SENTENCE_BOUNDARY).any { !it.trim().endsWith("?") && !isOrdinaryQuestion(it) && STATES_BIRTHDAY.containsMatchIn(plainClause(it)) }

/** [reply] says that the model noted what it was told: "I'll make a note of that", "Noted!", "I'll keep that in mind" (#2844). */
internal fun claimsToNote(reply: String): Boolean =
    unexecutedDataChange(reply, userAskedForDataChange = true) == UnexecutedDataChange.SAVE || KEEPS_IN_MIND.containsMatchIn(reply.lowercase().replace('\u2019', '\''))

/** Every sentence of [message] only asks to know something: "How do alarm clocks work?" "Could you set an alarm?" is none. */
internal fun isOrdinaryQuestion(message: String): Boolean =
    message.split(SENTENCE_BOUNDARY).map(::plainClause).filter { it.any(Char::isLetterOrDigit) }.let { said -> said.isNotEmpty() && said.all { PLAIN_QUESTION.containsMatchIn(it) && !hasJoinedCommand(it) } }

/** [reply] is only "Sure!" or "Done." */
internal fun onlyAcknowledges(reply: String): Boolean = ONLY_ACKNOWLEDGES.matches(reply.trim().lowercase().replace(Regex("^sure\\b(?! thing)"), "ok"))

/** [reply] is only a greeting: "Kia ora." */
internal fun onlyGreets(reply: String): Boolean = ONLY_HELLO.matches(reply.trim().lowercase())

private val GREETING_START = Regex("^(?i:hi|hey|hello|kia ora|morena|good (?:morning|afternoon|evening))\\b(?: there\\b)?(?:,? \\p{Lu}[\\p{L}'\u2019-]*)?[\\s,.!]*")

/** [partial], the start of a reply that was cut off, is only a greeting ("Morena, Sam.") or the first word of a sentence. "Yes." is an answer. */
internal fun saysNothingYet(partial: String): Boolean {
    val rest = partial.trim().replace(GREETING_START, "").trim()
    return rest.isEmpty() || (rest.none(Char::isWhitespace) && rest.last() !in ".!?")
}

/** The user asks for a timer or an alarm somewhere in [message]. */
internal fun asksForClock(message: String): Boolean =
    message.split(SENTENCE_BOUNDARY).map(::plainClause).any { CLOCK_REQUEST.containsMatchIn(it) && !CLOCK_QUESTION.containsMatchIn(it) }

/**
 * [reply] of a turn in which the user asked for a timer or an alarm and none was set, without its sentences that say one is set or
 * running, or null when it has none. With [earlierClockRuns] only "I've set it" and the like go: "Your timer's running" is then true.
 */
internal fun replyWithoutFalseClock(reply: String, earlierClockRuns: Boolean): String? {
    val sentences = reply.split(SENTENCE_BOUNDARY)
    val left = sentences.filterNot { sentence ->
        val text = plainClause(sentence)
        !text.endsWith("?") && !CODE_NEGATED.containsMatchIn(text) && !NO_REPORT.containsMatchIn(text) && !CLOCK_ORDER.containsMatchIn(text) &&
            (CLOCK_IT.containsMatchIn(text) || CLOCK_WORD.containsMatchIn(text) && CLOCK_STATE.containsMatchIn(text)) &&
            (!earlierClockRuns || CLOCK_DEED.containsMatchIn(text))
    }
    if (left.size == sentences.size) return null
    val rest = left.joinToString("").trim()
    val honest = UnexecutedDataChange.SET.honestReply
    return when {
        honest in rest -> rest
        rest.none(Char::isLetterOrDigit) || ONLY_ACKNOWLEDGES.matches(rest.lowercase()) -> honest
        else -> "$honest\n\n$rest"
    }
}

private val CODE_WORD = Regex("\\b(?:codes?|pins?|passwords?|passcodes?|combo|combination|logins?)\\b")
private val OTHER_THING = Regex(
    "\\byou(?:'re)? (?!asked\\b|said\\b|gave\\b|told\\b|need\\b|want\\b)|(?<!\\bfor )\\b(?:your|the|his|her|their) (?!(?:\\w{1,20} )?(?:records?|notes?|memory|memories|files?|profile|details?|info|information)\\b|(?:new )?(?:numbers?|digits)\\b)",
)

/** [sentence] speaks of something else than the code: "I've got it noted that your dog is called Max." It can come from a memory. */
private fun namesOtherThing(sentence: String): Boolean = plainClause(sentence).let { OTHER_THING.containsMatchIn(it) && !CODE_WORD.containsMatchIn(it) }

private fun claimsDeed(clause: String, before: String, otherActionRan: Boolean): Boolean {
    val text = plainClause(clause).trimEnd('.', '!')
    if (text.startsWith("make sure") || (otherActionRan && !ABOUT_KEEPING.containsMatchIn(text))) return false
    if (CODE_NEGATED.containsMatchIn(text) && !text.contains(" forget")) return false
    val promise = DEED_PROMISE.find(text)
    val offered = promise != null && (OFFER_WORD.containsMatchIn(before.lowercase() + text.substring(0, promise.range.first)) || Regex("\\bif you(?:'d like| want| ask| say)").containsMatchIn(text))
    return (promise != null && !offered) || DEED_CLAIMS.any { it.containsMatchIn(text) }
}

/**
 * [reply] of a turn in which a code nobody asked to keep was refused (#3162), without its sentences that claim something was done with it, or null
 * when it claims nothing. A sentence goes whole: "I've saved the code and set your timer" claims two things, and the caller knows what was done.
 * After another action only words about keeping count: "I've set it for 7" is then true. When nothing else was saved ([otherSaved]), a sentence
 * with a finished save word goes, whatever it is said of. When the code was only [told], the line always stands before the reply, so a sentence
 * about something else stays.
 */
internal fun withoutCodeClaims(reply: String, otherActionRan: Boolean, otherSaved: Boolean, told: Boolean = false): String? {
    val sentences = reply.split(SENTENCE_BOUNDARY)
    val left = sentences.filterNot { sentence ->
        if (told && namesOtherThing(sentence)) return@filterNot false
        if (withoutSaveClaims(sentence) != sentence) return@filterNot true
        if (sentence.trimEnd().endsWith("?") || CONDITION_LEAD.containsMatchIn(sentence.lowercase())) return@filterNot false
        val clauses = sentence.replace(Regex("(?:gone|went) ahead and "), "").split(CLAUSE_START)
        GOT_KEPT.containsMatchIn(sentence.lowercase()) || claimsDeed(sentence, "", otherActionRan) || clauses.indices.any { at ->
            val before = clauses.take(at).joinToString("")
            claimsDeed(clauses[at], before, otherActionRan) || (!otherSaved && reportsSave(clauses[at], before, otherActionRan))
        }
    }
    if (left.size == sentences.size) return null
    return left.joinToString("").trim().takeUnless { ONLY_ACKNOWLEDGES.matches(it.lowercase()) || it.none(Char::isLetterOrDigit) }.orEmpty()
}

/** Words about keeping the fact, in a reply of a turn that saved nothing (#3135): "Nut-free for Rosalind is definitely noted". */
private val KEEPS_IT = Regex(
    """\bupdated (?:your|my) (?:preferences|profile|memory|memories)(?=[.!,]|$| (?:to|with|so|and|that|now|accordingly)\b)|\b(?:noted|remembered|memori[sz]ed|(?:saved|stored)(?! by)|in mind|to memory|my memory)\b|\b(?:i'll|i will|i've|i have) (?:\w+ ){0,2}(?:remember|keep|note|save|store)\b|\b(?:won't|will not) forget\b""",
)

/** The model's own "that isn't saved", which [replyAfterUnsaved] says already. */
private val SAYS_UNSAVED = Regex("""\b(?:isn't|is not|wasn't|not been|haven't|have not|couldn't|could not|can't|didn't|did not|not) (?:\w+ )?saved?\b""")
private val CLAUSE_START = Regex("(?=,? (?:and|but|so) |, | [\u2013\u2014-] )")
private val DONE_WORD = Regex("""\b(?:set|started|added|sent|on|off|ready|created|calling|playing|opened|running|cancelled|stopped|done)\b""")
private val LOOSE_COMMA = Regex(",(?=[.!])")
private val JOINING = Regex("^(?:[,\\s\u2013\u2014-]|(?:and|but|so) )+")

/**
 * [reply] with [report] first and without the sentences that say the fact is kept. Questions and offers stay. When an action ran, only
 * the clause goes: "Timer set, and noted that you're vegan" keeps "Timer set".
 */
internal fun replyAfterUnsaved(reply: String, report: String, actionRan: Boolean = false): String {
    fun keepsIt(text: String) = KEEPS_IT.containsMatchIn(text) && !text.endsWith("?") && !UNEXECUTED_CHANGE_EXCLUSIONS.containsMatchIn(text.replace("won't forget", "").replace("not forget", ""))
    fun String.plain() = lowercase().replace('\u2019', '\'').trim()
    val own = if (report.isEmpty()) reply else reply.replace(report, "")
    val left = replyAfterRefusedSave(own, false, "", "").split(SENTENCE_BOUNDARY).mapNotNull { sentence ->
        val clauses = if (actionRan) sentence.split(CLAUSE_START) else emptyList()
        val at = clauses.indexOfFirst { keepsIt(it.plain()) }
        when {
            report.isNotEmpty() && SAYS_UNSAVED.containsMatchIn(sentence.plain()) -> null
            !keepsIt(sentence.plain()) -> sentence
            else -> clauses.filterIndexed { i, clause -> i < at || (i > at && !keepsIt(clause.plain()) && DONE_WORD.containsMatchIn(clause.plain())) }
                .joinToString("").replace(JOINING, "").trimEnd('.', ' ').takeIf { it.isNotEmpty() }?.let { "${it.replaceFirstChar(Char::uppercase)}. " }
        }
    }.joinToString("").replace(LOOSE_COMMA, "").trim().removePrefix(if (reply.trim().startsWith("And ")) "" else "And ").replaceFirstChar(Char::uppercase)
    val hasAnswer = left.any(Char::isLetterOrDigit) && !ONLY_ACKNOWLEDGES.matches(left.lowercase().replace("understood", "ok"))
    return if (hasAnswer) listOf(report, left).filter { it.isNotEmpty() }.joinToString("\n\n") else report
}

/** [reply] after Jandal itself saved, or could not save, a fact the user asked to keep (#3135). [report] says which. */
internal fun withSaveOutcome(reply: String, report: String, saved: Boolean): String {
    val shown = if (saved) replyAfterRefusedSave(reply, true, report, "") else replyAfterUnsaved(reply, report)
    // Another action that did not run ("I've set an alarm") is not repeated beside the report.
    return if (looksLikeToolConfirmation(shown.removePrefix(report))) report else shown
}

private fun withoutSaveClaims(line: String): String {
    var text = line
    var from = 0
    while (true) {
        val claim = SAVE_CLAIM_START.find(text, from) ?: return text
        val shorter = withoutClaim(text, claim)
        if (shorter == null) from = claim.range.last + 1 else text = shorter
    }
}

/** [line] without the words of [claim], or null when they stay. */
private fun withoutClaim(line: String, claim: MatchResult): String? {
    val (start, marks, yes, short) = claim.destructured
    val before = line.substring(0, claim.range.first) + start
    val rest = line.substring(claim.range.last + 1)
    val bare = BARE_OBJECT.find(rest)?.takeIf { it.value.isNotBlank() || short.isNotEmpty() }
    var after = when {
        bare != null -> rest.substring(bare.range.last + 1)
        short.isNotEmpty() -> return null
        else -> afterSavedFact(rest) ?: return null
    }
    var open = marks
    if (open.isNotEmpty() && after.startsWith(open)) {
        after = after.removePrefix(open)
        open = ""
    }
    val end = Regex("^[.!]+").find(after)
    val goesOn = end == null && after.isNotBlank()
    after = if (end != null) after.substring(end.value.length) else after.replace(Regex("^\\s*(?:[,;:\u2014\u2013]|- )\\s*"), "")
    if (open.isNotEmpty() && after.startsWith(open)) {
        after = after.removePrefix(open)
        open = ""
    }
    after = after.trimStart()
    val lead = when {
        yes.isEmpty() -> before + open
        goesOn -> "$before$open$yes, "
        else -> "$before$open$yes. "
    }
    return if (yes.isEmpty() || !goesOn) lead + after.replaceFirstChar(Char::uppercase) else lead + after
}

/** What follows "I've saved" + " that you're allergic, so avoid nuts": the words after the fact, or the fact too when it says more. */
private fun afterSavedFact(rest: String): String? {
    val that = THAT_CLAUSE.find(rest) ?: return null
    // "I've saved you a step".
    if (!that.value.contains("that", ignoreCase = true) && Regex("^ you (?:a|an|the|some|time)\\b", RegexOption.IGNORE_CASE).containsMatchIn(rest)) return null
    val body = rest.substring(that.range.last + 1)
    val end = Regex(SENTENCE_END).find(body)
    if (end?.value?.contains('?') == true) return null
    val sentence = body.substring(0, end?.range?.first ?: body.length)
    CLAIM_BREAK.find(sentence)?.let { return body.substring(it.range.last + 1).let { more -> ", $more" } }
    return when {
        !SAYS_MORE.containsMatchIn(sentence) -> body.substring(sentence.length)
        // "I've saved your name and address" is not a sentence without its start.
        body.startsWith("your", ignoreCase = true) && !that.value.contains("that", ignoreCase = true) -> null
        else -> ", $body"
    }
}

/** Snake_case and camelCase tool names, alternated for the shape regex. Longest first so `get_weather_gps` wins. */
private val TOOL_NAME_ALTERNATION: String =
    RawToolCallNames.all.sortedByDescending { it.length }.joinToString("|")

/** A tool name not preceded by a name character, so `myquery_wikipedia(` does not match. ICU-safe lookbehind. */
private val BOUNDED_TOOL_NAME ="(?<![A-Za-z0-9_])(?:$TOOL_NAME_ALTERNATION)"

/**
 * Non-standard call shapes the model emits in place of a tool call (#2583). Checked on prose with code removed:
 *  - an open `<tool_call>` or `<function_call>` tag directly followed by a tool name and its bracket;
 *  - `call:name{` with no `<|tool_call>` wrapper;
 *  - a tool name with its bracket and no space between, as `name(` or `name{`;
 *  - a whole line that is only a tool name, `name...`, `name: text`, or `name key="value"`.
 * Prose such as "get_weather (notes)" or "I tried get_weather… but" does not match.
 */
private val BARE_TOOL_CALL_SHAPE_REGEX = Regex(
    "<\\|?(?:tool_call|function_call)>\\s*(?:call:)?$BOUNDED_TOOL_NAME[({]" +
        "|\\bcall:[a-z][a-z_]*\\{" +
        "|$BOUNDED_TOOL_NAME[({]" +
        "|^[ \\t]*(?:call:)?$BOUNDED_TOOL_NAME" +
        "(?:[ \\t]*(?:\\.{3}|…|:[ \\t]*\\S.*|[ \\t]+[A-Za-z_][A-Za-z0-9_]*[ \\t]*=.*))?[ \\t]*$",
    RegexOption.MULTILINE,
)

/** Info strings of fences that hold a model tool call, not a code sample. */
private val TOOL_CALL_FENCE_INFO = setOf("tool_code", "tool_call", "function_call")

/** A fence body that is one tool call, optionally wrapped as `print(name(...))`. */
private val SINGLE_TOOL_CALL_BODY_REGEX = Regex(
    "^(?:print\\(\\s*)?$BOUNDED_TOOL_NAME\\(.*\\)\\)?$",
    RegexOption.DOT_MATCHES_ALL,
)

/** True when [range] of [text] is a fence that holds a model tool call (see [TOOL_CALL_FENCE_INFO]). */
private fun isToolCallFence(text: String, range: IntRange): Boolean {
    val code = text.substring(range.first, range.last + 1).trimStart()
    if (!code.startsWith("```")) return false
    val afterTicks = code.removePrefix("```")
    val info = afterTicks.substringBefore('\n').trim().lowercase()
    if (info in TOOL_CALL_FENCE_INFO) return true
    // A single call counts only in a fence with no language tag or a python tag, not in another language's sample.
    if (info.isNotEmpty() && info != "python") return false
    val body = afterTicks.substringAfter('\n', "").trimEnd().removeSuffix("```").trim()
    return SINGLE_TOOL_CALL_BODY_REGEX.matches(body)
}

/**
 * [text] with code spans and code fences blanked to spaces (newlines kept), so code samples do not match.
 * A fence whose info string is tool_code, tool_call or function_call, or whose body is one tool call, is kept:
 * Gemma writes its calls that way, so it is not a sample.
 */
internal fun proseWithoutCode(text: String): String {
    val ranges = codeRanges(text).filterNot { isToolCallFence(text, it) }
    if (ranges.isEmpty()) return text
    val chars = text.toCharArray()
    for (range in ranges) {
        for (i in range) if (chars[i] != '\n') chars[i] = ' '
    }
    return String(chars)
}

/**
 * Returns true when [response] holds a tool call in a shape the parser does not execute: the wrapper tokens, or a
 * bare name / call shape outside code. This is the shape-only check, with no prose rules, so a legitimate answer that
 * mentions a source is not caught (#2589 review).
 */
internal fun looksLikeToolCallShape(response: String): Boolean {
    if (response.contains("<|tool_call>") || response.contains("<tool_call|>")) return true
    if (JSON_TOOL_CALL_NAME_REGEX.containsMatchIn(response)) return true
    return BARE_TOOL_CALL_SHAPE_REGEX.containsMatchIn(proseWithoutCode(response))
}

/** A tool call written after an open `<tool_call>` tag, as a `call:name{` prefix, or as a bare call on its own line. */
private val UNAMBIGUOUS_TOOL_CALL_REGEX = Regex(
    "<\\|?(?:tool_call|function_call)>\\s*(?:call:)?$BOUNDED_TOOL_NAME[({]" +
        "|\\bcall:[a-z][a-z_]*\\{" +
        "|^[ \\t]*(?:call:)?$BOUNDED_TOOL_NAME(?:\\([^\\n]*\\)|\\{[^\\n]*\\}|[ \\t]*(?:\\.{3}|…))[ \\t]*$",
    RegexOption.MULTILINE,
)

/**
 * Shape-only check for turns that are not tool queries (#2609). It takes only the unambiguous shapes: wrapper tokens, a
 * JSON tool call, `call:name{`, an open tag, or a line that is only a call. A call mid-sentence (`You can call getWeather(city)`)
 * or a `name: text` line is prose, so it is not caught here.
 */
internal fun looksLikeUnambiguousToolCall(response: String): Boolean {
    if (response.contains("<|tool_call>") || response.contains("<tool_call|>")) return true
    if (JSON_TOOL_CALL_NAME_REGEX.containsMatchIn(response)) return true
    return UNAMBIGUOUS_TOOL_CALL_REGEX.containsMatchIn(proseWithoutCode(response))
}

/**
 * #2609: a call whose line is still open while streaming, e.g. `query_wikipedia(` before its argument arrives. Only the
 * last line is read, and only when it starts with a known tool name, so a finished line is judged by the checks above.
 * No regex: this runs on every streamed token.
 */
internal fun looksLikeUnfinishedCallLine(streamed: String): Boolean {
    val line = streamed.substringAfterLast('\n').trimStart(' ', '\t').removePrefix("call:")
    return RawToolCallNames.all.any { name ->
        line.length > name.length && line.startsWith(name) && line[name.length].let { it == '(' || it == '{' }
    }
}

/**
 * A JSON tool call naming any skill or @Tool method, bare, in a json fence, or after a `<tool_call>` tag (#2583).
 * Checked on the unstripped text, so a fenced JSON call is caught too.
 */
private val JSON_TOOL_CALL_NAME_REGEX = Regex("""\{\s*"name"\s*:\s*"(?:$TOOL_NAME_ALTERNATION)"""")

/**
 * Returns true when the model leaked raw tool-call syntax into chat instead of executing it.
 */
internal fun looksLikeRawToolCall(response: String): Boolean {
    if (looksLikeToolCallShape(response)) return true

    val lower = response.lowercase()
    if (
        ("instructions:" in lower && "tool format:" in lower && "runjs(" in lower) ||
        Regex(
            """^[a-z_]+:\s+.*wikipedia""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
        )
            .containsMatchIn(response)
    ) {
        return true
    }

    // Detect leaked skill instruction payloads (run_intent, load_skill output printed as text)
    if (
        "available intents:" in lower ||
        "parameters (pass as json" in lower ||
        ("run_intent:" in lower && "perform a native android" in lower) ||
        ("instructions:" in lower && "intent_name" in lower)
    ) return true

    return Regex(
        """\bcall:(?:load[_ ]?skill|run[_ ]?intent|run[_ ]?js|get[_ ]?weather|save[_ ]?memory|search[_ ]?memory|get[_ ]?system[_ ]?info)\b|
           \{\s*"name"\s*:\s*"(?:load_skill|run_intent|run_js|get_weather|save_memory|search_memory|get_system_info)"""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS),
    ).containsMatchIn(response)
}

/**
 * Returns true when [text] is an explicit anaphoric save-memory request such as
 * "remember that", "can you remember this", "save that", "keep that in memory" with
 * no factual content following the pronoun — i.e. the referent must be resolved from
 * the previous user turn.
 *
 * Used by ChatViewModel to short-circuit the LLM for the "I don't like aubergines" →
 * "Can you remember that" pattern (#958).
 */
internal fun isAnaphoricSaveRequest(text: String): Boolean {
    val lower = text.lowercase().trim()
    return Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:save|store|keep|remember)\s+(?:that|this|it)(?:\s+in\s+memory)?\s*[.!?]*$|
           ^(?:yes[,.]?\s+)?(?:please\s+)?remember\s+that\s*[.!?]*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS),
    ).containsMatchIn(lower)
}
private val IMPORTANT_DATE_FACT_RE = Regex(
    """^(?:my|our)\b.*\b(?:birthday|anniversary|wedding anniversary)\b|
       ^i\s+have\s+(?:a\s+)?(?:birthday|anniversary)\b|
       ^[\p{L}'’.-]+(?:'s)?\s+(?:birthday|anniversary)\b""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS),
)

private val IMPORTANT_DATE_VALUE_RE = Regex(
    """\b(?:
           \d{4}-\d{2}-\d{2}|
           \d{1,2}(?:st|nd|rd|th)?(?:\s+of)?\s+(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)|
           (?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s+\d{1,2}(?:st|nd|rd|th)?
       )\b""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS),
)

internal fun looksLikeImportantDateFact(text: String): Boolean {
    if (text.isBlank()) return false
    val lower = text.lowercase().trim()
    return IMPORTANT_DATE_FACT_RE.containsMatchIn(lower) && IMPORTANT_DATE_VALUE_RE.containsMatchIn(lower)
}

/**
 * Returns true when [text] looks like a short concrete personal fact that a user would
 * reasonably want stored in memory — e.g. "I don't like aubergines", "My dog is called Biscuit".
 *
 * Filters out:
 * - Long generated content (recipes, lists)
 * - Questions
 * - Messages starting with assistant attribution
 */
internal fun looksLikePersonalFact(text: String): Boolean {
    if (text.isBlank() || text.length > 160) return false
    val lower = text.lowercase().trim()
    if (lower.endsWith("?")) return false
    if (looksLikeImportantDateFact(lower)) return false
    return Regex(
        """^i\s+(?:am|'m|have|love|hate|like|dislike|prefer|can'?t|cannot|am not)\b|
           ^i\s+(?:do\s+not|don'?t)\s+(?:like|love|hate|prefer|eat)\b|
           ^my\s+(?:name|dog|cat|partner|child|spouse|sibling|mother|father|brother|sister|son|daughter|husband|wife|girlfriend|boyfriend)\b|
           ^i\s+\w+\s+(?:allergic|intolerant|vegetarian|vegan|gluten|lactose)\b""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS),
    ).containsMatchIn(lower)
}

/**
 * Returns the NZ truth entry explicitly requested by a direct definition query or a direct
 * "what does/did <name> say" question. Incidental mentions are left for semantic retrieval.
 *
 * Explicit Wikipedia routing remains the caller's responsibility; ChatViewModel checks that
 * intent before using this deterministic lookup.
 */
private val LEADING_NZ_DEFINITION_ARTICLE = Regex(
    """^(?:a|an|the)\s+""",
    RegexOption.IGNORE_CASE,
)

private val DIRECT_NZ_DEFINITION_QUERY = Regex(
    """^\s*(?:what\s+is|what's|tell\s+me\s+about|define|explain)\s+(.+?)(?:\s+in\s+(?:nz|new\s+zealand))?\s*[?.!]*\s*$""",
    RegexOption.IGNORE_CASE,
)

private val DIRECT_NZ_SAY_QUERY = Regex(
    """^\s*what\s+(?:does|did)\s+([\p{L}][\p{L}'-]*)\s+say(?:\s+.+)?\s*[?.!]*\s*$""",
    RegexOption.IGNORE_CASE,
)

private val DIRECT_NZ_MEANING_QUERY = Regex(
    """^\s*(?:what\s+does\s+(.+?)\s+mean|what(?:'s|\s+is)\s+the\s+meaning\s+of\s+(.+?)|meaning\s+of\s+(.+?))(?:\s+in\s+(?:english|nz|new\s+zealand))?\s*[?.!]*\s*$""",
    RegexOption.IGNORE_CASE,
)

// Explicit NZ_SPACE instead of an inline (?U) flag: Android's ICU regex rejects (?U) when the class
// initialises, which crashed the chat file on the first send (#2271 device run). The regular string
// puts a real NBSP into the class, so JVM and ICU match the same characters.
private const val NZ_SPACE = "[\\s\u00A0]"

// Explicit pronunciation asks: any word that passes the te reo spelling gate may get the Te Aka pointer.
// "please" may sit before the verb in the can/could forms.
internal val PRONOUNCE_QUERY = Regex(
    """^$NZ_SPACE*(?:how$NZ_SPACE+(?:do|would)$NZ_SPACE+(?:you|i)$NZ_SPACE+pronounce|(?:can|could)$NZ_SPACE+you$NZ_SPACE+(?:please$NZ_SPACE+)?pronounce|pronunciation$NZ_SPACE+of|pronounce)$NZ_SPACE+(?:the$NZ_SPACE+(?:word|name)$NZ_SPACE+)?(.+?)$NZ_SPACE*[?.!]*$NZ_SPACE*$""",
    RegexOption.IGNORE_CASE,
)

internal val HOW_IS_PRONOUNCED_QUERY = Regex(
    """^$NZ_SPACE*how$NZ_SPACE+is$NZ_SPACE+(?:the$NZ_SPACE+(?:word|name)$NZ_SPACE+)?(.+?)$NZ_SPACE+pronounced(?:$NZ_SPACE+(?:please|for$NZ_SPACE+me|correctly|properly|again))*$NZ_SPACE*[?.!]*$NZ_SPACE*$""",
    RegexOption.IGNORE_CASE,
)

// "how do you say X": a single-token X may get the Te Aka pointer through the spelling gate.
internal val HOW_DO_YOU_SAY_QUERY = Regex(
    """^$NZ_SPACE*how$NZ_SPACE+(?:do|would)$NZ_SPACE+(?:you|i)$NZ_SPACE+say$NZ_SPACE+(?:the$NZ_SPACE+(?:word|name)$NZ_SPACE+)?(.+?)$NZ_SPACE*[?.!]*$NZ_SPACE*$""",
    RegexOption.IGNORE_CASE,
)

// "say X" is ambiguous ("say hi", "say hello to Mum"), so these forms answer only curated te reo terms.
internal val SAY_QUERY = Regex(
    """^$NZ_SPACE*(?:(?:can|could)$NZ_SPACE+you$NZ_SPACE+(?:please$NZ_SPACE+)?say|say)$NZ_SPACE+(?:the$NZ_SPACE+(?:word|name)$NZ_SPACE+)?(.+?)$NZ_SPACE*[?.!]*$NZ_SPACE*$""",
    RegexOption.IGNORE_CASE,
)

// Polite and adverb words after the subject: "whanau please", "whanau for me", "whanau correctly".
private val POLITE_WORDS_TAIL = Regex(
    """(?:$NZ_SPACE+(?:please|for$NZ_SPACE+me|correctly|properly|again))+$NZ_SPACE*$""",
    RegexOption.IGNORE_CASE,
)

// Te reo syllables: optional onset (ng, wh, or h k m n p r t w) then one vowel; macrons are stripped first.
internal val TE_REO_WORD = Regex("""(?:(?:ng|wh|[hkmnprtw])?[aeiou])+""")

// "how do you say goodbye in Japanese" is not a te reo question; the model answers it.
private val OTHER_LANGUAGE_PHRASE = Regex("""$NZ_SPACE+in$NZ_SPACE+""", RegexOption.IGNORE_CASE)

private const val MAORI_CATEGORY = "maori"

// #2575: te reo words also sit in these categories (Matariki, Aroha, Kererū, Tūī, Kumara). They get a curated reply
// only when the term passes the te reo spelling gate, so English entries in the same categories never do.
private val TE_REO_ENTRY_CATEGORIES = setOf("te_ao_maori", "fauna", "food")
private val PARENTHETICAL_NOTE = Regex("""\s*\([^)]*\)""")
private val LEADING_THE = Regex("""^the$NZ_SPACE+""", RegexOption.IGNORE_CASE)

/** "The Haka" -> "Haka": the English article in front of a te reo term is not part of the word. */
private fun stripLeadingThe(text: String): String = LEADING_THE.replace(text.trim(), "")

private fun isCuratedTeReoEntry(entry: JandalPersona.NzTruthEntry): Boolean =
    entry.category == MAORI_CATEGORY ||
        (entry.category in TE_REO_ENTRY_CATEGORIES && isTeReoSpelling(stripLeadingThe(PARENTHETICAL_NOTE.replace(entry.term, ""))))

// #2574: a greeting or "please" in front of the question or the wake lead ("Kia ora Jandal, ", "e hoa, ", "please ").
private val PRONOUNCE_GREETING_LEAD =
    Regex("""^(?:kia$NZ_SPACE+ora|e$NZ_SPACE+hoa|please)(?:,$NZ_SPACE*|$NZ_SPACE+)""", RegexOption.IGNORE_CASE)

/**
 * #2574 — [text] without its leading greeting and app-name lead, in any order ("Kia ora Jandal, please ...").
 * The app-name lead is the router's [QuickIntentRouter.stripAppNameLead], so the rule is not copied here.
 */
internal fun stripPronounceLeads(text: String): String {
    var current = text.trim()
    while (true) {
        val next = QuickIntentRouter.stripAppNameLead(PRONOUNCE_GREETING_LEAD.replace(current, "")).trim()
        if (next == current) return current
        current = next
    }
}

internal const val TE_AKA_PRONUNCIATION_POINTER =
    "For the te reo Māori pronunciation, the Te Aka Māori Dictionary has recordings."

private val COMBINING_MARKS = Regex("""\p{Mn}+""")
private val NON_LOOKUP_CHARS = Regex("""[^\p{L}\p{Nd}]+""")
private val WORD_TOKEN = Regex("""\p{L}+""")
private const val MAX_NZ_TERM_TOKENS = 4
private const val MIN_NZ_MENTION_KEY_LENGTH = 3

private fun stripMacrons(text: String): String =
    COMBINING_MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")

/** Case, macron, space and punctuation insensitive key: "Tēnā koe" and "tena koe" both give "tenakoe". */
internal fun nzLookupKey(text: String): String =
    NON_LOOKUP_CHARS.replace(stripMacrons(text).lowercase(), "")

private fun JandalPersona.NzTruthEntry.lookupKeys(): Set<String> =
    (listOf(term) + aliases).map(::nzLookupKey).filter { it.isNotEmpty() }.toSet()

/**
 * Keys for the te reo pronunciation lookup only: the term without a parenthetical ("Ruru (Morepork)") and without a
 * leading "The" ("The Haka"). The NZ definition lookup keeps [lookupKeys], so "what is COVID-19" still goes to the model.
 */
private fun JandalPersona.NzTruthEntry.pronunciationKeys(): Set<String> {
    val unnoted = PARENTHETICAL_NOTE.replace(term, "")
    return (listOf(term, unnoted, stripLeadingThe(unnoted)) + aliases).map(::nzLookupKey).filter { it.isNotEmpty() }.toSet()
}

private fun lookupNzTermForPronunciation(
    term: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
): JandalPersona.NzTruthEntry? {
    val key = nzLookupKey(term)
    if (key.isEmpty()) return null
    return nzTruths.singleOrNull { entry -> isNzLookupTerm(entry.term) && key in entry.pronunciationKeys() }
}

private fun isNzLookupTerm(term: String): Boolean =
    term.trim().length >= 3 || term.equals("Eh", ignoreCase = true)

// Keep short labels out of ambiguous matches, but allow the intentional two-letter entry "Eh".
private fun lookupNzTerm(
    term: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
): JandalPersona.NzTruthEntry? {
    val key = nzLookupKey(term)
    if (key.isEmpty()) return null
    return nzTruths.singleOrNull { entry -> isNzLookupTerm(entry.term) && key in entry.lookupKeys() }
}

private fun directNzTermRequest(query: String): String? {
    DIRECT_NZ_MEANING_QUERY.matchEntire(query)?.let { match ->
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim()
    }
    return DIRECT_NZ_DEFINITION_QUERY.matchEntire(query)?.groupValues?.get(1)?.trim()
}

private fun nzLookupIndex(nzTruths: List<JandalPersona.NzTruthEntry>): Map<String, JandalPersona.NzTruthEntry> =
    nzTruths
        .flatMap { entry ->
            entry.lookupKeys().filter { it.length >= MIN_NZ_MENTION_KEY_LENGTH }.map { key -> key to entry }
        }
        .groupBy(keySelector = { it.first }, valueTransform = { it.second })
        .mapNotNull { (key, entries) -> entries.distinct().singleOrNull()?.let { key to it } }
        .toMap()

/**
 * Finds corpus terms named in [text] by token match, so a term is found even when vector retrieval misses it.
 * Macrons, case, spacing and punctuation are ignored.
 */
internal fun findNzTermMentions(
    text: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
    maxResults: Int = 2,
): List<JandalPersona.NzTruthEntry> {
    val tokens = WORD_TOKEN.findAll(stripMacrons(text).lowercase()).map { it.value }.toList()
    if (tokens.isEmpty() || nzTruths.isEmpty()) return emptyList()
    val index = nzLookupIndex(nzTruths)
    val found = LinkedHashSet<JandalPersona.NzTruthEntry>()
    var start = 0
    while (start < tokens.size && found.size < maxResults) {
        var step = 1
        for (length in minOf(MAX_NZ_TERM_TOKENS, tokens.size - start) downTo 1) {
            val entry = index[tokens.subList(start, start + length).joinToString("")] ?: continue
            found += entry
            step = length
            break
        }
        start += step
    }
    return found.toList()
}

/** Builds [NZ Context] lines for corpus terms named in [text] that [existingContext] does not already carry. */
internal fun buildNzTermMentionBlock(
    text: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
    existingContext: String,
): String =
    findNzTermMentions(text, nzTruths)
        .filter { entry -> !existingContext.contains("[NZ Context: ${entry.term}]") }
        .joinToString("\n") { entry -> "[NZ Context: ${entry.term}] ${entry.definition}" }

internal fun detectKnownNzTerm(
    text: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
): JandalPersona.NzTruthEntry? {
    if (text.isBlank()) return null

    val query = text.trim()
    val saySubject = DIRECT_NZ_SAY_QUERY.matchEntire(query)?.groupValues?.get(1)
    if (saySubject != null) {
        val requestedPrefix = "$saySubject says "
        return nzTruths.singleOrNull { entry ->
            entry.term.trim().length >= 3 && entry.term.startsWith(requestedPrefix, ignoreCase = true)
        }
    }

    val requestedTerm = directNzTermRequest(query) ?: return null
    val exactMatch = lookupNzTerm(requestedTerm, nzTruths)
    if (exactMatch != null) return exactMatch

    val fallbackTerm = LEADING_NZ_DEFINITION_ARTICLE.replaceFirst(requestedTerm, "").trim()
    if (fallbackTerm == requestedTerm) return null
    return lookupNzTerm(fallbackTerm, nzTruths)
}

/** Splits [text] on spaces and trims quotes and punctuation from each token; empty tokens are dropped. */
private fun spellingTokens(text: String): List<String> =
    text.split(Regex("$NZ_SPACE+"))
        .map { it.trim { c -> !c.isLetter() } }
        .filter { it.isNotEmpty() }

/**
 * True when every space-separated token is plausible te reo orthography, e.g. "whanau", "pōwhiri",
 * "tangihanga". Quotes and punctuation around a token are ignored, so "'tangihanga'" passes.
 */
internal fun isTeReoSpelling(text: String): Boolean {
    val tokens = spellingTokens(stripMacrons(text.trim()).lowercase())
    return tokens.isNotEmpty() && tokens.sumOf { it.length } >= 2 && tokens.all { TE_REO_WORD.matches(it) }
}

// #2587: a recogniser mangle ("Tangy Hanger" for tangihanga) only matches when it is at least this long as a sound key.
private const val SOUND_MATCH_MIN_KEY_LENGTH = 5
private const val SOUND_MATCH_MAX_TOKENS = 3
private val SOUND_SPELLINGS = listOf("wh" to "f", "ph" to "f", "ng" to "N", "ck" to "k", "y" to "i", "c" to "k", "q" to "k")

/**
 * Sound key for [text]: case, macrons and spacing ignored, English spellings of te reo sounds folded together
 * ("wh" to f, "ng" to N, "y" to i) and doubled letters collapsed. "Tangy Hanger" and "tangihanga" give
 * "taNihaNer" and "taNihaNa".
 */
internal fun soundKey(text: String): String {
    var key = nzLookupKey(text)
    for ((from, to) in SOUND_SPELLINGS) key = key.replace(from, to)
    val out = StringBuilder()
    for (ch in key) if (out.isEmpty() || out.last() != ch) out.append(ch)
    return out.toString()
}

private fun soundVowelCount(key: String): Int = key.count { it in "aeiou" }

/**
 * Edit distance allowed between sound keys, from the shorter key. Under seven letters the sound must match exactly,
 * so "hangar" never reaches "hanga" and "cavity" never reaches "Kāpiti" (#2587 review).
 */
private fun soundDistanceBound(keyLength: Int): Int = when {
    keyLength >= 8 -> 2
    keyLength >= 7 -> 1
    else -> 0
}

private fun editDistance(a: String, b: String): Int {
    var previous = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val current = IntArray(b.length + 1)
        current[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
        }
        previous = current
    }
    return previous[b.length]
}

/**
 * #2587: the te reo word that a recogniser mangled into [subject], or null. A match needs the same number of vowel
 * sounds as the word, a sound-key edit distance within [soundDistanceBound], and one best word: a tie between two
 * different spellings returns null, so the turn falls through to the model.
 */
internal fun teReoSoundAlikeMatch(subject: String, teReoWords: List<String>): String? {
    val wanted = soundKey(subject)
    if (wanted.length < SOUND_MATCH_MIN_KEY_LENGTH) return null
    val vowels = soundVowelCount(wanted)
    // Two edits only for a multi-word subject (#2587 review M1): a single English word ("tamarillo", "maturity")
    // must not reach a te reo word two edits away.
    val multiWord = spellingTokens(subject).size >= 2
    // (word, lookup key, distance) for each candidate that passes the first-sound, vowel and bound checks. The bound
    // comes from the shorter key, so a short English word ("Mallory") cannot reach a shorter te reo word ("Maori")
    // by one edit. The first sound must match too, so "Lorena" does not reach "Mōrena" (#2587 review L1).
    val hits = ArrayList<Triple<String, String, Int>>()
    for (word in teReoWords) {
        val key = soundKey(word)
        if (soundVowelCount(key) != vowels || key.first() != wanted.first()) continue
        val distance = editDistance(wanted, key)
        val bound = soundDistanceBound(minOf(wanted.length, key.length)).let { if (multiWord) it else minOf(it, 1) }
        if (distance <= bound) {
            hits += Triple(word, nzLookupKey(word), distance)
        }
    }
    val best = hits.minOfOrNull { it.third } ?: return null
    return hits.filter { it.third == best }.distinctBy { it.second }.singleOrNull()?.first
}

/**
 * Folds te reo spelling for an exact comparison: case, macrons and spacing gone, "wh" as "w". "ng" is kept, so
 * "manga" does not fold to "mana" (#2587 review M2).
 */
private fun foldTeReoSpelling(text: String): String =
    nzLookupKey(text).replace("wh", "w")

/**
 * #2587 (review H1): a subject that already passes the te reo spelling gate may match only a word that is equal to it
 * after [foldTeReoSpelling]. "Waitangi" must not become "Waitaki", so anything else returns null and the pointer applies.
 */
internal fun teReoExactSpellingMatch(subject: String, teReoWords: List<String>): String? {
    val wanted = foldTeReoSpelling(subject)
    if (wanted.isEmpty()) return null
    return teReoWords.filter { foldTeReoSpelling(it) == wanted }.distinctBy { nzLookupKey(it) }.singleOrNull()
}

/** Removes trailing polite or adverb words ("please", "for me", "correctly", "properly", "again"). */
private fun stripPoliteWords(subject: String): String =
    POLITE_WORDS_TAIL.replace(subject.trim(), "").trim()

/**
 * Deterministic reply for pronunciation questions ("can you pronounce X", "how do you pronounce X",
 * "pronunciation of X", "how is X pronounced") and "how do you say X" / "can you say X" / "say X".
 * It never prints a respelling. A curated te reo word gets "Here's how I say it: <word>." and the TTS
 * lexicon (PronunciationLexicon) supplies the sound. An uncurated word gets the Te Aka pointer only when
 * it passes the te reo spelling gate: any word for the pronounce forms, and a single-token word for
 * "how do you say X" (#2602: and only when it is not plain English: no macron, te reo lexicon match, Māori or te reo
 * mention, or a token outside the English vocabulary). Bare "say X" and "can you say X" answer curated terms only. Everything else
 * returns null so normal chat answers.
 * Returns null when the text is not a pronunciation question or names another language.
 */
internal fun pronunciationReply(
    text: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
    spokenWordFor: (String) -> String? = { term -> PronunciationWords.spokenWordFor(term) },
    isEnglishWord: (String) -> Boolean = { word -> PronunciationWords.isEnglishWord(word) },
    lexiconWords: () -> List<String> = { PronunciationWords.words() },
): String? {
    val query = stripPronounceLeads(text)
    val pronounceSubject = listOf(PRONOUNCE_QUERY, HOW_IS_PRONOUNCED_QUERY)
        .firstNotNullOfOrNull { it.matchEntire(query)?.groupValues?.get(1) }
    val howDoSubject = HOW_DO_YOU_SAY_QUERY.matchEntire(query)?.groupValues?.get(1)
    val pronounceFrame = PRONOUNCE_QUERY.matchEntire(query) != null
    val sayOnlySubject = SAY_QUERY.matchEntire(query)?.groupValues?.get(1)
    val rawSubject = pronounceSubject ?: howDoSubject ?: sayOnlySubject ?: return null
    val subject = stripPoliteWords(rawSubject)
    if (subject.isEmpty() || OTHER_LANGUAGE_PHRASE.containsMatchIn(subject)) return null
    val bare = stripLeadingThe(subject)
    if (bare.isEmpty()) return null
    val curated = lookupNzTermForPronunciation(bare, nzTruths)?.takeIf(::isCuratedTeReoEntry)
    if (curated != null) {
        val spoken = stripLeadingThe(PARENTHETICAL_NOTE.replace(curated.term, ""))
        return "Here's how I say it: $spoken. $TE_AKA_PRONUNCIATION_POINTER"
    }
    // #2575: a te reo place name from the TTS lexicon ("Tauranga", "Whakatāne") answers with the lexicon's spelling.
    // The gate runs on the lexicon's own word, so an English lexicon entry ("Jandal") never gets the curated reply.
    spokenWordFor(bare)?.takeIf(::isTeReoSpelling)?.let { word ->
        return "Here's how I say it: $word. $TE_AKA_PRONUNCIATION_POINTER"
    }
    // #2587: only the "how do you say / pronounce X" frame, and only for a recogniser mangle of a known te reo word
    // ("Tangy Hanger" for tangihanga, "Wakatane" for Whakatāne). The sound-alike rules keep ordinary words out.
    val teReoWords: List<String> by lazy {
        nzTruths.filter(::isCuratedTeReoEntry)
            .map { stripLeadingThe(PARENTHETICAL_NOTE.replace(it.term, "")) } + lexiconWords().filter(::isTeReoSpelling)
    }
    if ((pronounceFrame || howDoSubject != null) && spellingTokens(bare).size <= SOUND_MATCH_MAX_TOKENS) {
        // A spelled subject only takes an exact spelling match; anything else keeps the pointer below (#2587 H1).
        val match = if (isTeReoSpelling(bare)) teReoExactSpellingMatch(bare, teReoWords) else teReoSoundAlikeMatch(bare, teReoWords)
        match?.let { word ->
            return "Here's how I say it: $word. $TE_AKA_PRONUNCIATION_POINTER"
        }
    }
    val gateApplies = pronounceSubject != null || (howDoSubject != null && spellingTokens(bare).size == 1)
    if (!gateApplies || !isTeReoSpelling(bare)) return null
    // #2602: the gate's phonotactics alone also admit "tea", "tomato" and "karate". The pointer needs a te reo signal:
    // a macron, a name the te reo lexicon or NZ truths know, a Māori or te reo mention in the question, a token on the
    // te reo allow-list, or a token that is not a common English word. Plain English words fall through to the model.
    val teReoSignal = bare.any { it in MACRON_VOWELS } ||
        TE_REO_MENTION.containsMatchIn(stripMacrons(query)) ||
        // Backstop: a fold match against the lexicon or NZ truths. Those words are curated or spelled te reo, so this
        // holds even when the vocabulary also lists the word.
        teReoWords.any { foldTeReoSpelling(it) == foldTeReoSpelling(bare) } ||
        spellingTokens(bare).any { token -> token.lowercase() in TE_REO_ALLOW_LIST || !isEnglishWord(token) }
    return if (teReoSignal) TE_AKA_PRONUNCIATION_POINTER else null
}

private const val MACRON_VOWELS = "āēīōūĀĒĪŌŪ"

// #2602 (Opus review): clearly te reo words that the English vocabulary also lists. Checked before the vocabulary, so
// these keep the pointer. Ambiguous words (tuna, papa, pa, mere, tau, hue, te, ka, ki, ra, aka) are not here: they go
// to the model.
private val TE_REO_ALLOW_LIST = setOf("hui", "maui", "wai", "kia", "ao")

// #2602: "Māori" or "te reo" named in the question keeps the te reo pointer for any word that passes the gate.
private val TE_REO_MENTION = Regex("""(?:^|$NZ_SPACE)(?:maori|te$NZ_SPACE+reo)(?=$NZ_SPACE|[?.!,]|$)""", RegexOption.IGNORE_CASE)

/** Local answer for a typed turn: a pronunciation reply first, then a known NZ term definition. */
internal fun deterministicNzReply(
    text: String,
    nzTruths: List<JandalPersona.NzTruthEntry>,
    spokenWordFor: (String) -> String? = { term -> PronunciationWords.spokenWordFor(term) },
): String? {
    val leadless = stripPronounceLeads(text)
    pronunciationReply(leadless, nzTruths, spokenWordFor)?.let { return it }
    val entry = detectKnownNzTerm(leadless, nzTruths) ?: return null
    return buildKnownNzContextReply(entry, leadless)
}

/**
 * Builds a deterministic assistant reply from a seeded NZ truth entry.
 * Used by [com.kernel.ai.feature.chat.ChatViewModel] to answer known NZ/Māori
 * cultural terms locally without calling query_wikipedia or the inference engine.
 *
 * @param entry the matched NZ truth entry with term and definition.
 * @param question the user's original text, used to format direct speech queries.
 * @return a complete assistant reply string.
 */
internal fun buildKnownNzContextReply(
    entry: JandalPersona.NzTruthEntry,
    question: String = "",
): String {
    val definition = entry.definition.trim().trimEnd('.')
    return if (DIRECT_NZ_SAY_QUERY.matches(question.trim())) {
        "\"${entry.term.trim()}.\" $definition."
    } else {
        "${entry.term}: $definition."
    }
}

/**
 * Tool-chip text for a failed skill: the text for the user. The diagnostic
 * ([SkillResult.Failure.technicalDetail]) is for the model and the log only (#3178).
 */
internal fun failureChipText(result: SkillResult.Failure): String =
    result.error

/**
 * Chat bubble for a failed skill. When [SkillResult.Failure.technicalDetail] is set, [error] is a
 * complete reply and is shown without the generic "something went wrong" prefix.
 */
internal fun failureChatReply(result: SkillResult.Failure): String = when {
    result.skillName == "send_email" || result.technicalDetail != null || result.error == UnknownIntentReplies.GENERIC_REPLY -> result.error
    else -> "I tried to do that but something went wrong: ${result.error}"
}

/**
 * Speech for a finished turn whose reply is a tool's result. When [replyText] is that result,
 * verbatim or echoed by the model, returns the tool's [toolSpokenSummary]; the bubble keeps the
 * card. Null means speak the reply as written.
 */
internal fun toolSpokenOverrideFor(
    replyText: String,
    toolResultText: String?,
    toolSpokenSummary: String?,
): String? {
    val summary = toolSpokenSummary?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val result = toolResultText?.let(::collapseSpeechSpaces)?.takeIf { it.isNotEmpty() } ?: return null
    val reply = collapseSpeechSpaces(replyText)
    if (reply.isEmpty()) return null
    val isToolResult = reply.contains(result) || (reply.length >= 20 && result.contains(reply))
    return summary.takeIf { isToolResult }
}

private fun collapseSpeechSpaces(text: String): String = text.trim().replace(Regex("\\s+"), " ")

/** Chooser state for a failed lookup's in-app recovery actions (#1859); null when there are none. */
internal fun settingsActionStateFor(result: SkillResult.Failure): SettingsActionState? =
    if (result.actions.isEmpty()) null else SettingsActionState(result.error, result.actions)
