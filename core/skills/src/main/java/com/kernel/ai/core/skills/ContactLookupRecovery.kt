package com.kernel.ai.core.skills

import java.text.Normalizer

/**
 * Turns a failed contact lookup into a [SkillResult.Failure] that carries in-app recovery actions.
 *
 * `error` always carries the text-only guidance ("…in Tools, People and Contacts"), because chat
 * and model replies print only `error`. `actions` are extra buttons for surfaces that render them.
 * Every result sets `technicalDetail`, so chat and Quick Actions show `error` as written instead of
 * adding their "I tried…" / "Action failed:" prefixes.
 *
 * Three cases:
 * - Relationship words ("wife", "mum", "boss") get one action that opens the alias add flow with the
 *   word prefilled.
 * - Other names get add and picker actions.
 * - Near misses ("Laurel" for "Laurelle") get one suggestion per candidate. Choosing a suggestion
 *   opens People & Contacts with the user's query prefilled as the alias and the contact's name as a
 *   hint. The user still picks the contact and saves, so nothing is dialled without confirmation.
 *
 * This object is pure Kotlin with no Android dependencies, so it is unit-testable.
 */
object ContactLookupRecovery {
    /** Destination id for People & Contacts in [SettingsDeepLink.destination]. */
    const val PEOPLE_DESTINATION = "people_contacts"

    /** Prefilled alias text for the add flow. */
    const val ARG_ALIAS = "alias"

    /** `"true"` opens the add-alias dialog. */
    const val ARG_ADD = "add"

    /** `"true"` opens the system contact picker straight away. */
    const val ARG_PICK = "pick"

    /** Display name of a suggested contact, shown as a hint in the add flow. */
    const val ARG_SUGGESTED = "suggested"

    /** `"true"` when the failed request was a call, so the add flow may offer to dial after saving. */
    const val ARG_CALL = "call"

    /** Upper bound on suggestions offered for one failed lookup. */
    const val MAX_SUGGESTIONS = 3

    private const val GUIDANCE = "Add them in Tools, People and Contacts."

    /** Relationship and family words. Also the family words a call, text or email reads as a command (SavedNameCheck). */
    val RELATIONSHIP_WORDS: Set<String> = setOf(
        "koro", "kuia", "whaea", "nonna", "nanna", "poppa", "granddad", "ma", "pa",
        "wife", "husband", "partner", "girlfriend", "boyfriend", "fiance", "fiancee",
        "mum", "mom", "mother", "mam", "mama", "mummy", "mumma",
        "dad", "father", "pop", "papa", "daddy",
        "son", "daughter", "brother", "sister", "bro", "sis",
        "boss", "manager", "colleague",
        "nan", "nana", "nanny", "gran", "grandma", "grandmother", "granny", "grandad", "grandpa", "grandfather",
        "aunt", "auntie", "uncle", "cousin", "nephew", "niece",
        "flatmate", "roommate",
    )

    /**
     * Close family words (#3054): each row is the names families use for the same relative. A saved word from the row of the
     * word that was said is only ever asked about, never called at once. The one place for these words.
     *
     * Left out on purpose: "ma" and "pa" (also surnames: "Jack Ma"), "whaea" (mother, aunt or a teacher), and words where two
     * forms are often two people (brother, sister, uncle).
     */
    private val CLOSE_FAMILY_WORDS: List<Set<String>> = listOf(
        setOf("mum", "mom", "mam", "mama", "mumma", "mummy", "mother"),
        setOf("dad", "daddy", "papa", "father"),
        setOf("gran", "granny", "grandma", "grandmother", "nan", "nana", "nanna", "nanny", "nonna", "kuia"),
        setOf("grandad", "granddad", "grandpa", "grandfather", "pop", "poppa", "koro"),
        setOf("aunt", "auntie", "aunty"),
    )

    /** Same leading words that `ContactAliasRepository.normalise` strips, so alias keys agree. */
    private val LEADING_DETERMINERS = listOf("my ", "the ")

    /**
     * Returns the relationship word for [query] ("my wife" -> "wife"), or null if [query] is not a
     * relationship word. Case and macrons are ignored ("Grān" -> "gran").
     */
    fun relationshipWordOf(query: String): String? =
        stripMarks(normaliseQuery(query)).takeIf { word -> word in RELATIONSHIP_WORDS || CLOSE_FAMILY_WORDS.any { word in it } }

    /** The words that mean the same relative as [word], with [word] first. Only [word] when it has no close words (#3054). */
    fun closeFamilyWords(word: String): List<String> =
        (listOf(word) + CLOSE_FAMILY_WORDS.firstOrNull { word in it }.orEmpty()).distinct()

    /**
     * True when a whole word of [displayName] is a close word for [word]: "Granny", "Nana Jones" and "Grans Mobile" for "gran",
     * never "Grant" or "Poppy" (#3054). A close word also counts with an "s" (a possessive saved without its apostrophe).
     */
    fun hasCloseFamilyWord(word: String, displayName: String): Boolean {
        val close = CLOSE_FAMILY_WORDS.firstOrNull { word in it } ?: return false
        return tokenise(displayName).any { it in close || it.removeSuffix("s") in close }
    }

    /**
     * The whole-word rule for relationship words (#3048). True when one whole word of [displayName]
     * equals [word], ignoring case and macrons: "gran" matches "Gran Smith", never "Grant Jones" or "Granger".
     * Every contact lookup (calls, texts, emails, did-you-mean) uses this one rule.
     */
    fun hasWholeWord(word: String, displayName: String): Boolean =
        tokenise(displayName).contains(stripMarks(word.trim().lowercase()))

    /**
     * Sound-alike key for one word. Approximates Double Metaphone for English-ish names:
     * `ph`→`f`, `ck`/`q`→`k`, soft `c`→`s`, `z`→`s`, `x`→`ks`, `h` dropped, then vowels (except
     * the first letter) and repeated letters collapsed.
     * Examples: Laurel and Laurelle → "lrl"; Shaun and Sean → "sn"; Katherine and Kathryn → "ktrn".
     */
    fun phoneticKey(word: String): String {
        val letters = stripMarks(word.lowercase()).filter { it in 'a'..'z' }
        val mapped = letters
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("q", "k")
            .replace("z", "s")
            .replace("x", "ks")
            .replace("h", "")
            .replace(Regex("c(?=[eiy])"), "s")
            .replace("c", "k")
        if (mapped.isEmpty()) return ""
        val head = mapped.first()
        val tail = mapped.drop(1).filter { it !in "aeiouy" }
        val out = StringBuilder()
        for (c in head + tail) {
            if (out.isEmpty() || out.last() != c) out.append(c)
        }
        return out.toString()
    }

    /**
     * Contact display names that plausibly match [query], best first, at most [limit].
     *
     * Every query token must match some token of the candidate name, in any order, so "Smith"
     * finds "Laurelle Smith" and "Laurel" finds "Laurelle Smith". A token matches when:
     * - it is equal, or
     * - it starts with the same letter as the candidate token and is within an edit distance that
     *   scales with the shorter token: exact up to 6 letters, 1 edit for 7–9 letters, 2 edits for 10+, or
     * - one token is a prefix of the other, both are 4+ letters, and they share a [phoneticKey] of
     *   at least 3 consonants (Laurel / Laurelle).
     *
     * Sound-alikes without a shared prefix never match (Brian/Bruno, Robin/Ruben, Gordon/Garden,
     * John/Joan), and nor do different first letters (Rachel/Michel, Hannah/Anna).
     * Relationship words are not matched here; callers handle them first.
     */
    fun nearMatches(query: String, candidateNames: Collection<String>, limit: Int = MAX_SUGGESTIONS): List<String> {
        val queryTokens = tokenise(normaliseQuery(query))
        if (queryTokens.isEmpty()) return emptyList()
        return candidateNames
            .distinct()
            .mapNotNull { name ->
                val candidateTokens = tokenise(name)
                if (candidateTokens.isEmpty()) return@mapNotNull null
                var total = 0
                for (q in queryTokens) {
                    val best = candidateTokens
                        .filter { tokensMatch(q, it) }
                        .minOfOrNull { editDistance(q, it) }
                        ?: return@mapNotNull null
                    total += best
                }
                name to total
            }
            .sortedWith(compareBy({ it.second }, { it.first }))
            .map { it.first }
            .take(limit)
    }

    /**
     * Builds the failure returned when [query] matches no contact.
     *
     * @param nearMatches display names from [nearMatches]; empty when there are none.
     * @param callRequested true when the failed request was a call (`make_call`).
     */
    fun notFoundResult(
        skillName: String,
        query: String,
        nearMatches: List<String> = emptyList(),
        callRequested: Boolean = false,
    ): SkillResult.Failure {
        val displayQuery = query.trim()
        val alias = normaliseQuery(query)
        val callArg = if (callRequested) mapOf(ARG_CALL to "true") else emptyMap()
        val technical = "Unresolved contact: $skillName"
        val addLink = SettingsDeepLink(
            destination = PEOPLE_DESTINATION,
            args = mapOf(ARG_ALIAS to alias, ARG_ADD to "true") + callArg,
        )
        val pickLink = SettingsDeepLink(
            destination = PEOPLE_DESTINATION,
            args = mapOf(ARG_ALIAS to alias, ARG_ADD to "true", ARG_PICK to "true") + callArg,
        )

        relationshipWordOf(query)?.let { word ->
            return SkillResult.Failure(
                skillName = skillName,
                error = "I don't know who your $word is yet. $GUIDANCE",
                technicalDetail = technical,
                actions = listOf(SettingsAction("Add $word in People & Contacts", addLink)),
            )
        }

        if (nearMatches.isNotEmpty()) {
            val single = nearMatches.size == 1
            val message = if (single) {
                "I couldn't find $displayQuery in your contacts. Closest contact: ${nearMatches.first()}. $GUIDANCE"
            } else {
                "I couldn't find $displayQuery in your contacts. Closest contacts: ${nearMatches.joinToString(" or ")}. $GUIDANCE"
            }
            val suggestions = nearMatches.map { name ->
                SettingsAction(
                    label = if (single) "Yes, $name" else name,
                    deepLink = SettingsDeepLink(
                        destination = PEOPLE_DESTINATION,
                        args = mapOf(ARG_ALIAS to alias, ARG_ADD to "true", ARG_SUGGESTED to name) + callArg,
                    ),
                )
            }
            return SkillResult.Failure(
                skillName = skillName,
                error = message,
                technicalDetail = technical,
                actions = suggestions + SettingsAction("Pick from contacts", pickLink),
            )
        }

        return SkillResult.Failure(
            skillName = skillName,
            error = "I couldn't find $displayQuery in your contacts. $GUIDANCE",
            technicalDetail = technical,
            actions = listOf(
                SettingsAction("Add in People & Contacts", addLink),
                SettingsAction("Pick from contacts", pickLink),
            ),
        )
    }

    private fun normaliseQuery(query: String): String {
        var text = query.trim().lowercase().replace(Regex("\\s+"), " ")
        for (determiner in LEADING_DETERMINERS) {
            if (text.startsWith(determiner)) {
                text = text.removePrefix(determiner).trim()
                break
            }
        }
        return text
    }

    /** Words of letters. A letter that is not a-z stays, so "Pał" is not "pa". */
    private fun tokenise(text: String): List<String> =
        stripMarks(text.lowercase()).split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() }

    private fun stripMarks(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    private fun tokensMatch(query: String, candidate: String): Boolean {
        if (query == candidate) return true
        if (query.first() != candidate.first()) return false
        // Symmetric: the allowance depends on the shorter name, so A→B and B→A agree.
        val shorter = minOf(query.length, candidate.length)
        val maxDistance = when {
            shorter >= 10 -> 2
            shorter >= 7 -> 1
            else -> 0
        }
        if (maxDistance > 0 && editDistance(query, candidate) <= maxDistance) return true
        if (query.length < 4 || candidate.length < 4) return false
        val prefixRelated = candidate.startsWith(query) || query.startsWith(candidate)
        if (!prefixRelated) return false
        val key = phoneticKey(query)
        return key.length >= 3 && key == phoneticKey(candidate)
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
}
