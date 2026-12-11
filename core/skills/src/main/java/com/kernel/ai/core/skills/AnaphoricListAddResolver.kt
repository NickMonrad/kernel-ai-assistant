package com.kernel.ai.core.skills

/** Resolves only explicitly stated item names for list-add requests containing a pronoun. */
object AnaphoricListAddResolver {

    sealed interface Result {
        data class Add(
            val items: List<String>,
            val listName: String,
        ) : Result
        data class Ask(val question: String) : Result
    }

    private data class Request(val pronoun: String, val listName: String?)

    private val ANAPHORIC_ADD_RE = Regex(
        """\b(?:add|put)\s+(it|that|this|them|these|those)\s+(?:to|in|on)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LIST_NAME_RE = Regex(
        """\b(?:to|in|on)\s+(?:(?:my|the|a|an)\s+)?(?:(?<name>[\p{L}\p{N}][\p{L}\p{N}\s'-]*?)\s+)?list\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PLURAL_ITEMS_RE = Regex(
        """\bitems\s+(?:are|:|=)\s*(.*?)(?=\s*(?:,?\s*and\s+)?(?:add|put)\s+(?:it|that|this|them|these|those)\b|[.!?;]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val SINGLE_ITEM_RE = Regex(
        """\b(?:the\s+)?(?:only\s+)?item\s+(?:is|:|=)\s*(.*?)(?=\s*(?:,?\s*and\s+)?(?:add|put)\s+(?:it|that|this|them|these|those)\b|[.!?;]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val FILLER_RE = Regex(
        """^(?:an?\s+item|something|a\s+thing|it|that|this|them|these|those|one|some)$""",
        RegexOption.IGNORE_CASE,
    )

    fun resolve(
        userMessage: String,
        previousUserMessage: String?,
    ): Result? {
        val requestMatch = ANAPHORIC_ADD_RE.find(userMessage) ?: return null
        val listTargetMatch = LIST_NAME_RE.find(userMessage) ?: return null
        val request = Request(
            pronoun = requestMatch.groupValues[1].lowercase(),
            listName = listTargetMatch.groups["name"]
                ?.value
                ?.trim()
                ?.removePrefixIgnoreCase("my ")
                ?.removePrefixIgnoreCase("the ")
                ?.takeIf { it.isNotBlank() }
                ?.let { "$it list" },
        )
        val items = explicitItems(userMessage)
            ?: previousUserMessage?.let(::explicitItems)
        if (request.listName == null) {
            val target = if (request.pronoun in PLURAL_PRONOUNS) "those items" else "that item"
            return Result.Ask("Which list should I add $target to?")
        }
        if (items.isNullOrEmpty() || items.any { FILLER_RE.matches(it) }) {
            return Result.Ask(if (request.pronoun in PLURAL_PRONOUNS) "Which items do you mean?" else "Which item do you mean?")
        }
        val referentCountMatches = if (request.pronoun in PLURAL_PRONOUNS) items.size > 1 else items.size == 1
        if (!referentCountMatches) {
            return Result.Ask(if (request.pronoun in PLURAL_PRONOUNS) "Which items do you mean?" else "Which item do you mean?")
        }
        return Result.Add(items, request.listName)
    }

    private fun explicitItems(text: String): List<String>? {
        val declarations = buildList {
            PLURAL_ITEMS_RE.findAll(text).forEach { add(splitItems(it.groupValues[1])) }
            SINGLE_ITEM_RE.findAll(text).forEach { match ->
                add(listOf(match.groupValues[1].trimItem()))
            }
        }.filter { it.isNotEmpty() }
            .distinct()
        return when (declarations.size) {
            0 -> null
            1 -> declarations.single()
            else -> emptyList()
        }
    }

    /**
     * Splits a list of items (#2488). Commas separate items, except between digits ("1,000 g flour"). With commas present,
     * "and" splits only the last part ("mac and cheese, salt and pepper, bread" is three items). A trailing "please",
     * "pls", "thanks" or "thank you" is dropped.
     */
    internal fun splitItems(raw: String): List<String> {
        val clause = protectKeptPairs(stripPoliteTail(raw).trimEnd(',', '.').trim())
        if (clause.isBlank()) return emptyList()
        val commaParts = clause.split(ITEM_COMMA_RE)
        val parts = if (commaParts.size > 1) {
            commaParts.dropLast(1).map { it.trim().removePrefixIgnoreCase("and ") } +
                commaParts.last().removePrefixIgnoreCase("and ").split(AND_RE)
        } else {
            clause.split(AND_RE)
        }
        return parts.map { it.trimItem().replace(KEPT_AND, " and ") }.filter(String::isNotBlank)
    }

    /** #2511 — pairs that are one item ("mac and cheese"). Their "and" is hidden from the splitter. */
    private val KEPT_PAIR_RES = listOf(
        "mac and cheese", "salt and pepper", "fish and chips", "bread and butter", "peanut butter and jelly",
        "sweet and sour", "rock and roll", "gin and tonic", "cheese and crackers", "salt and vinegar",
        "ben and jerry's", "mum and dad", "romeo and juliet",
    ).map { pair -> Regex("""\b${pair.split(" ").joinToString("""\s+""")}\b""", RegexOption.IGNORE_CASE) }
    private val AND_IN_PAIR_RE = Regex("""\s+and\s+""", RegexOption.IGNORE_CASE)
    private const val KEPT_AND = "\u0001"

    private fun protectKeptPairs(text: String): String = KEPT_PAIR_RES.fold(text) { acc, pair ->
        pair.replace(acc) { match -> match.value.replace(AND_IN_PAIR_RE, KEPT_AND) }
    }

    private val ITEM_COMMA_RE = Regex("""\s*(?:(?<!\d),|,(?!\d))\s*""")
    private val AND_RE = Regex("""\s+and\s+""", RegexOption.IGNORE_CASE)
    private val POLITE_TAILS = listOf("please", "pls", "thanks", "thank you")

    /** Drops trailing "please" / "thanks" words. String checks, not a regex, so a long run of spaces stays linear. */
    private fun stripPoliteTail(raw: String): String {
        var text = raw.trim().trimEnd('.', '!', ' ')
        var stripped = true
        while (stripped) {
            stripped = false
            for (tail in POLITE_TAILS) {
                if (!text.endsWith(tail, ignoreCase = true)) continue
                val head = text.dropLast(tail.length)
                if (head.isEmpty() || head.last() == ' ' || head.last() == ',') {
                    text = head.trimEnd(' ', ',')
                    stripped = true
                    break
                }
            }
        }
        return text
    }

    private fun String.trimItem(): String = trim().trim('"', '\'', '`').trim()

    private fun String.removePrefixIgnoreCase(prefix: String): String =
        if (startsWith(prefix, ignoreCase = true)) drop(prefix.length) else this

    private val PLURAL_PRONOUNS = setOf("them", "these", "those")
}
