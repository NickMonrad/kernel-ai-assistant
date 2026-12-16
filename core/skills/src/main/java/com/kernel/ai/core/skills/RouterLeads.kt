package com.kernel.ai.core.skills

/**
 * ADR-0023 step 1 (#2632): the lead step. It strips the app-name lead, greetings, fillers and polite words from the
 * front of the input, and the trailing filler and sign-offs from its end (#2652, `pattern:signoff`). Shared by the
 * router's `route()` and by feature/chat, so every caller strips the same words.
 */
object RouterLeads {

    /** [text] with its leads removed. [politeQuestion] is true when a "can / could / would you" or "can't you" lead was removed. */
    data class Result(val text: String, val politeQuestion: Boolean)

    /** #2551 — the app-name lead ("Jandal, ", "Hey Jandal, ", "Hey, Jandal, ", "jandal "). A bare "list" after the name is not a lead. */
    private val WAKE_LEAD_RE = Regex(
        """^(?:hey[,\s]++)?jandal(?:,\s*+|\s++(?!list\b))""",
        RegexOption.IGNORE_CASE,
    )

    private val GREETING_RE = Regex(
        """^(?:kia\s+ora|m[oō]+rena|tēnā\s+koe|hello|hi|g'?day|gidday)(?:,\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    private val FILLER_RE = Regex("""^(?:um|so|right)(?:,\s*|\s+)""", RegexOption.IGNORE_CASE)

    /** "I want to" and "I'd like to" are politeness. "I need to" is kept as before until frame 3 (ADR-0023, D7). */
    private val POLITE_RE = Regex(
        """^(?:please|hey(?:\s+jandal)?|(?:i\s+)?(?:want|need)\s+to|i\s+would\s+like\s+to|i['’]d\s+like\s+to|(?:can|could|would)\s+you|(?:can['’]?t|couldn['’]?t|won['’]?t)\s+you(?:\s+just)?)(?:,\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    private val POLITE_QUESTION_LEAD_RE = Regex(
        """^(?:can|could|would|can['’]?t|couldn['’]?t|won['’]?t)\s+you""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Trailing sign-offs, fillers and tag endings. Only a final unbound word is stripped: a match that follows "my",
     * "for", "the" or "nah" is kept (see [stripTrailingSignOffs]). "yeah nah" therefore keeps its "nah".
     * Multi-word forms come first so the leftmost match takes the whole phrase ("cheers mate").
     */
    private val TRAILING_SIGN_OFF_RE = Regex(
        """(?:^|[\s,])(?:thanks\s+heaps|cheers\s+mate|ta\s+mate|sweet\s+as|no\s+worries|all\s+good|ka\s+pai|or\s+what|chur|cheers|ta|eh|yeah|mate|thanks|sorry|bro|cuz|aye|kapai|please|um|then)[\s,.!?;]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Words that bind a following sign-off to content ("for my mate", "for the cheers"). */
    private val BINDING_WORDS = setOf("my", "for", "the", "nah")

    /** "don't forget" and "don't let me forget" frames stay on the pre-#2632 lead rule until #2636 decides them. */
    private val FORGET_FRAME_RE = Regex("""^don['’]t\s+(?:let\s+me\s+)?forget\b""", RegexOption.IGNORE_CASE)

    /** The lead rule as it was before #2632: one pass of the wake lead and the prefix words. */
    private val LEGACY_PREFIX_RE = Regex(
        """^(?:(?:i\s+)?(?:want|need|would\s+like)\s+to|can\s+you|could\s+you|please|hey(?:\s+jandal)?)[,\s]+""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [leadStripped] (the output of [strip]) starts a "don't forget" frame. */
    fun isForgetFrame(leadStripped: String): Boolean = FORGET_FRAME_RE.containsMatchIn(leadStripped.trim())

    /** The pre-#2632 lead rule, for "don't forget" inputs: wake lead, then one prefix pass. Changes no route. */
    fun legacyStrip(input: String): String = LEGACY_PREFIX_RE.replace(stripWake(input), "")

    /** The app-name lead only. Public for feature/chat and the golden harness (#2551, #2574). */
    fun stripWake(input: String): String = WAKE_LEAD_RE.replace(input.trim(), "")

    /** The lead step: wake lead, then greetings, fillers and polite words, looping until nothing more is removed. */
    fun strip(input: String): Result {
        var current = stripWake(input)
        var polite = false
        while (true) {
            val match = listOf(GREETING_RE, FILLER_RE, POLITE_RE)
                .firstNotNullOfOrNull { regex -> regex.find(current) }
                ?: break
            val rest = current.substring(match.value.length).trim()
            // A lead on its own is not stripped to nothing: the text falls through to the model as typed.
            if (rest.isEmpty()) break
            if (POLITE_QUESTION_LEAD_RE.containsMatchIn(match.value)) polite = true
            current = stripWake(rest)
        }
        return Result(text = current, politeQuestion = polite)
    }

    /**
     * Removes trailing sign-offs and fillers, repeatedly ("ta, cheers" takes two passes). A word that follows "my",
     * "for", "the" or "nah" is content and is kept. Text with no sign-off is returned unchanged, punctuation included
     * ("p.m." and a closing "?" stay). If stripping would leave nothing, [text] is returned unchanged, so a bare "ta"
     * still reaches the router.
     */
    fun stripTrailingSignOffs(text: String): String {
        var current = text
        while (true) {
            val match = TRAILING_SIGN_OFF_RE.find(current) ?: break
            val before = current.substring(0, match.range.first)
            val previousWord = before.trim().split(Regex("""\s+""")).lastOrNull().orEmpty().lowercase()
            if (previousWord in BINDING_WORDS) break
            val next = before.trimEnd(' ', '\t', ',', ';')
            if (next.isBlank()) break
            current = next
        }
        return current
    }
}
