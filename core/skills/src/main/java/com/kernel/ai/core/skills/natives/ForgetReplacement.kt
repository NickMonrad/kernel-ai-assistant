package com.kernel.ai.core.skills.natives

/**
 * #3051: "Forget my old address. My new one is 5 Kea Street." tells what takes the place of the forgotten thing. The user gives it to
 * be kept, so it is saved, as the fact "my new address is 5 Kea Street". Any other new statement in a forget request stays unsaved, and
 * the reply says so ([ForgetMemoryReplies.notSaved]).
 *
 * Only two whole-sentence forms count, so the fact is never worked out from half of them:
 * - the request is one owned thing: "my old address", "Mum's previous phone number", "the old gate code"
 * - one statement gives the new one: "my new one is …", "the new address is …", "her new number is …"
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

    /** The one new thing that [statements] give for [query], the forget clause. Null when there is none, or more than one. */
    fun of(query: String, statements: List<String>): Replacement? {
        val old = OLD_THING_RE.find(query.trim().trimEnd('.', '!')) ?: return null
        val (owner, thing) = old.destructured
        val (statement, new) = statements.mapNotNull { said -> NEW_THING_RE.find(said.trim())?.let { said to it } }.singleOrNull() ?: return null
        val (newOwner, name, value) = new.destructured
        if (!name.equals("one", ignoreCase = true) && !name.equals(thing, ignoreCase = true)) return null
        // "my old address … her new one is …" is about someone else.
        if (newOwner.lowercase() !in ownersOf(owner.lowercase())) return null
        return Replacement(statement, "$owner new $thing is ${value.trim().trimEnd('.', '!', ' ')}")
    }

    /** The words that can stand for [owner] in the next sentence: "Mum's old number … her new one is …". */
    private fun ownersOf(owner: String): Set<String> =
        if (owner.endsWith("s") && (owner.contains('\'') || owner.contains('\u2019'))) setOf("his", "her", "their", "the") else setOf(owner, "the")
}
