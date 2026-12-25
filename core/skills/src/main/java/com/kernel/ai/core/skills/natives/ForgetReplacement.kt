package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.RememberTurn
import com.kernel.ai.core.skills.RouterClauses

/**
 * #3051: "Forget my old address. My new one is 5 Kea Street." tells what takes the place of the forgotten thing. The user gives it to
 * be kept, so it is saved, as the fact "my new address is 5 Kea Street".
 *
 * Only two whole-sentence forms count, with nothing else beside them, so the fact is never worked out from half of them:
 * - the request is one owned thing: "my old address", "Mum's previous phone number", "the old gate code"
 * - one statement gives the new one: "my new one is …", "the new address is …", "her new number is …"
 *
 * And only a value that can be seen to be one and to be whole: a number, or a street address. For every other request [read] is null, and
 * it is a plain forget request: nothing is saved, and the reply says so ([ForgetMemoryReplies.notSaved]).
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
object ForgetReplacement {

    internal sealed interface Reading
    /** "… Never mind.": nothing is saved and nothing is forgotten. */
    internal data object TakenBack : Reading
    /** [query] is the thing to forget, [memory] the fact to save, and [value] what is new in it. */
    internal data class New(val query: String, val memory: String, val value: String) : Reading

    /** The new memory, once it is really stored. */
    data class Saved(val id: String, val value: String)

    private const val MAX_CHARS = 300
    private const val W = "[^\\s,.!?;:'\u2019]+"
    private const val OLD = "(?:old|previous|former|last|current)"
    private const val NEW = "(?:new|current)"

    /** Group 1: the owner. Group 2: the thing, one to three words. "The timer" is not known to be an old one. */
    private val OLD_THING_RE = Regex(
        "^(?!the\\s+(?!$OLD\\s))((?:(?:my|our|his|her|their|the)\\s+)?(?:$W\\s+)?$W['\u2019]s|my|our|his|her|their|the)\\s+(?:$OLD\\s+)?($W(?:\\s+$W){0,2})$",
        RegexOption.IGNORE_CASE,
    )

    /** Group 1: the owner. Group 2: "one" or the thing. Group 3: the value. */
    private val NEW_THING_RE = Regex(
        "^(?:(?:and|but|now|actually|also),?\\s+)*(my|our|his|her|their|the)\\s+$NEW\\s+($W(?:\\s+$W){0,2}?)(?:['\u2019]s|\\s+is)\\s+(?:now\\s+)?(\\S.*)$",
        RegexOption.IGNORE_CASE,
    )

    /** Speech without a stop: "my old address | my new one is 5 kea street". Group 1 is the first part. */
    private val SPOKEN_RE = Regex(
        "^((?:my|our|his|her|their|the|(?:$W\\s+)?$W['\u2019]s)\\s+(?:old|previous|former)\\s+$W(?:\\s+$W){0,2}?)(?:\\s+(?:and|but))?\\s+(?=(?:my|our|his|her|their|the)\\s+new\\s+(?:$W\\s+){1,3}?is\\s+\\S)",
        RegexOption.IGNORE_CASE,
    )

    private const val STREET = "(?:street|st|road|rd|avenue|ave|drive|dr|lane|ln|place|pl|terrace|tce|crescent|cres|close|court|ct|way|parade|quay|grove|highway)"
    private val NUMBER_RE = Regex("^\\+?\\d[\\d -]*$")
    private val ADDRESS_RE = Regex("^\\d+[a-z]?(?:/\\d+[a-z]?)?\\s+(?:$W\\s+){1,3}?$STREET(?:,?\\s+in\\s+$W(?:\\s+$W)?)?$", RegexOption.IGNORE_CASE)
    private val TOWN_RE = Regex(",\\s+\\p{Lu}\\p{Ll}+(?:\\s+\\p{Lu}\\p{Ll}+)?$")

    private fun isValue(text: String) = NUMBER_RE.matches(text) || ADDRESS_RE.matches(text) || ADDRESS_RE.matches(TOWN_RE.replace(text, ""))

    /** Null for a plain forget request. */
    internal fun read(request: String): Reading? {
        val text = request.trim()
        if (text.length > MAX_CHARS || '?' in text) return null
        of(text, anyValue = false)?.let { return it }
        return TakenBack.takeIf { isTakenBack(text) }
    }

    private fun of(text: String, anyValue: Boolean): New? {
        val parts = ForgetMemoryMatcher.requestParts(SPOKEN_RE.replaceFirst(text, "$1. ")).filterNot(RememberTurn::isThanks)
        if (parts.size != 2) return null
        val (owner, thing) = OLD_THING_RE.find(parts[0])?.destructured ?: return null
        val (newOwner, name, value) = NEW_THING_RE.find(parts[1])?.destructured ?: return null
        if (!name.equals("one", ignoreCase = true) && !name.equals(thing, ignoreCase = true)) return null
        // "my old address … her new one is …" is about someone else.
        if (newOwner.lowercase() !in ownersOf(owner.lowercase())) return null
        val fact = value.trim().trimEnd(',', ' ')
        return if (anyValue || isValue(fact)) New(parts[0], "$owner new $thing is $fact", fact) else null
    }

    /** The words that can stand for [owner] in the next sentence: "Mum's old number … her new one is …". */
    private fun ownersOf(owner: String): Set<String> =
        if (owner.endsWith("s") && (owner.contains('\'') || owner.contains('\u2019'))) setOf("his", "her", "their", "the") else setOf(owner, "the")

    // ── Taken back ───────────────────────────────────────────────────────────────────────────────────────────────────

    private const val BACK_WORDS = 12
    private const val REMARK_WORDS = 5
    private val WORD_RE = Regex("\\S+")
    private val FORGETS_RE = Regex("\\b(?:forget|delete|remove|old)\\b", RegexOption.IGNORE_CASE)

    /**
     * "… My new one is 5 Kea Street. Never mind.": the last words take all of it back. What stands before them must be an old thing with a
     * new one beside it. A new one that is no clear value may hold those words itself, so then they need a sentence of their own.
     */
    private fun isTakenBack(text: String): Boolean = WORD_RE.findAll(text).map { it.range.first }.toList().takeLast(BACK_WORDS).any { at ->
        val before = text.substring(0, at).trimEnd()
        isTakeBack(text.substring(at)) && of(before.trimEnd(',', '-', '\u2013', '\u2014', ' '), anyValue = before.lastOrNull()?.let { it in ".!;" } == true) != null
    }

    private fun isTakeBack(tail: String): Boolean {
        val sentences = RememberTurn.sentences(tail).map { it.text }
        val first = sentences.firstOrNull() ?: return false
        return isOneTakeBack(first) && sentences.drop(1).all { RememberTurn.isThanks(it) || isOneTakeBack(it) || isRemark(it) }
    }

    /** "Forget it" may be the old thing, and a lone "no" may start a correction. */
    private fun isOneTakeBack(sentence: String): Boolean {
        val command = RememberTurn.commandTakeBack(sentence)
        if (command != null && (command.kind == RememberTurn.BackKind.FORGET || command.kind == RememberTurn.BackKind.BARE_NO)) return false
        val rest = RememberTurn.takeBack(sentence) ?: command?.rest ?: return false
        return rest.isBlank() || isRemark(rest)
    }

    /** "I mean it". Not a request of its own, a call for help, or words about what to forget. */
    private fun isRemark(text: String): Boolean = WORD_RE.findAll(text).count() <= REMARK_WORDS && !FORGETS_RE.containsMatchIn(text) &&
        text.none(Char::isDigit) && !RouterClauses.hasHead(text) && !EmergencyCall.mayBeDanger(text)
}
