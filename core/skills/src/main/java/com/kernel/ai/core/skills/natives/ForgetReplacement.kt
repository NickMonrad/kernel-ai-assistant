package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.RememberTurn

/**
 * #3051: "Forget my old address. My new one is 5 Kea Street." tells what takes the place of the forgotten thing. The user gives it to
 * be kept, so it is saved, as the fact "my new address is 5 Kea Street". Any other new statement in a forget request stays unsaved, and
 * the reply says so ([ForgetMemoryReplies.notSaved]).
 *
 * Only two whole-sentence forms count, so the fact is never worked out from half of them:
 * - the request is one owned thing: "my old address", "Mum's previous phone number", "the old gate code"
 * - one statement gives the new one: "my new one is …", "the new address is …", "her new number is …"
 *
 * And only a value that can be seen to be one and to be whole: a number, or a street address. "My new one is a secret" and "… is 5 Kea
 * Street call Mum" are left to [ForgetMemoryReplies.notSaved].
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
internal object ForgetReplacement {

    /** [statement] is the user's sentence, and [memory] the fact it states, with the thing named. */
    data class Replacement(val statement: String, val memory: String)

    private const val W = "[^\\s,.!?;:'\u2019]+"
    private const val OLD = "(?:old|previous|former|last|current)"
    private const val NEW = "(?:new|current)"

    /** Group 1: the owner. Group 2: the thing, one to three words. */
    private val OLD_THING_RE = Regex(
        "^((?:(?:my|our|his|her|their|the)\\s+)?(?:$W\\s+)?$W['\u2019]s|my|our|his|her|their|the)\\s+(?:$OLD\\s+)?($W(?:\\s+$W){0,2})$",
        RegexOption.IGNORE_CASE,
    )

    /** Group 1: the owner. Group 2: "one" or the thing. Group 3: the value. */
    private val NEW_THING_RE = Regex(
        "^(?:(?:and|but|now|actually|also),?\\s+)*(my|our|his|her|their|the)\\s+$NEW\\s+($W(?:\\s+$W){0,2}?)(?:['\u2019]s|\\s+is)\\s+(?:now\\s+)?(\\S.*)$",
        RegexOption.IGNORE_CASE,
    )

    private const val STREET = "(?:street|st|road|rd|avenue|ave|drive|dr|lane|ln|place|pl|terrace|tce|crescent|cres|close|court|ct|way|parade|quay|grove|highway)"
    private val NUMBER_RE = Regex("^\\+?\\d[\\d -]*$")
    private val ADDRESS_RE = Regex("^\\d+[a-z]?(?:/\\d+[a-z]?)?\\s+(?:$W\\s+){1,3}?$STREET(?:,?\\s+in\\s+$W(?:\\s+$W)?)?$", RegexOption.IGNORE_CASE)
    private val TOWN_RE = Regex(",\\s+\\p{Lu}\\p{Ll}+(?:\\s+\\p{Lu}\\p{Ll}+)?$")

    private fun isValue(text: String) = NUMBER_RE.matches(text) || ADDRESS_RE.matches(text) || ADDRESS_RE.matches(TOWN_RE.replace(text, ""))

    private val NEW_THING_ANYWHERE_RE = Regex("\\b$NEW\\s+($W(?:\\s+$W){0,2}?)(?:['\u2019]s|\\s+is)\\s", RegexOption.IGNORE_CASE)
    private val WORD_RE = Regex("\\S+")
    private const val BACK_WORDS = 10

    /** "Forget my old address. My new one is 5 Kea Street. Never mind.": the last words of [request] take all of it back, however they are punctuated. */
    fun isTakenBack(request: String): Boolean {
        val new = NEW_THING_ANYWHERE_RE.find(request) ?: return false
        return WORD_RE.findAll(request, new.range.last).map { request.substring(it.range.first) }.toList().takeLast(BACK_WORDS)
            .any { RememberTurn.takeBack(it) == "" || RememberTurn.isClearTakeBack(it) }
    }

    /** The one new thing that [statements] give for [query], the forget clause. Null when there is none, or more than one. */
    fun of(query: String, statements: List<String>): Replacement? {
        val old = OLD_THING_RE.find(query.trim().trimEnd('.', '!')) ?: return null
        val (owner, thing) = old.destructured
        val (statement, new) = statements.mapNotNull { said -> NEW_THING_RE.find(said.trim())?.let { said to it } }.singleOrNull() ?: return null
        val (newOwner, name, value) = new.destructured
        if (!name.equals("one", ignoreCase = true) && !name.equals(thing, ignoreCase = true)) return null
        val fact = value.trim().trimEnd('.', '!', ' ')
        if (!isValue(fact)) return null
        // "my old address … her new one is …" is about someone else.
        if (newOwner.lowercase() !in ownersOf(owner.lowercase())) return null
        return Replacement(statement, "$owner new $thing is $fact")
    }

    /** The words that can stand for [owner] in the next sentence: "Mum's old number … her new one is …". */
    private fun ownersOf(owner: String): Set<String> =
        if (owner.endsWith("s") && (owner.contains('\'') || owner.contains('\u2019'))) setOf("his", "her", "their", "the") else setOf(owner, "the")
}
