package com.kernel.ai.core.inference

/** Units per token in [tokenUnits]. Chosen so every weight below is a whole number of units. */
const val TOKEN_UNITS = 28

/**
 * Conservative cost of [text] in [TOKEN_UNITS]ths of a token (#2555, #2562 review). Weights, per code point:
 * - ASCII digit: 1.25 tokens. The #2555 chat, 8,286 digits, reached 9,746 engine tokens, about 1.18 each.
 * - other ASCII (letters, hex, punctuation, spaces): 4/7 token, the same rate as [ContextWindowManager.conservativeTokenEstimate].
 * - any other BMP code point (accents, Greek, Cyrillic, CJK and the rest): 1 token.
 * - non-BMP code point, such as most emoji: 2 tokens.
 * Iterating code points means a surrogate pair is always costed as one character.
 */
fun tokenUnits(text: String): Int = sumUnits(text, ::conservativeUnits)

/**
 * Tokens of the markers around the two turns of one replayed exchange (#3419): `<|turn>`, the role, a line break, `<turn|>`
 * and a line break, for the user and for the model. The native growth of a turn already holds them.
 */
const val TURN_MARKER_TOKENS = 10

/** Token cost of [text], rounded up, so a budget check never under-counts (#2555). */
fun tokenCost(text: String): Int = roundUpToTokens(tokenUnits(text))

/**
 * Expected token count of [text]: a close estimate, not a safe upper bound. English prose is 4.6 characters per token
 * with the Gemma tokenizer, against 1.75 in [tokenUnits]. Used for how full a replay is likely to be, and as the least a
 * stored native count may say. It never exceeds [tokenCost].
 */
fun expectedTokenCount(text: String): Int = roundUpToTokens(sumUnits(text, ::expectedUnits))

/** The fewest tokens [text] can plausibly take, rounded down. */
internal fun minimumTokenCount(text: String): Int = sumUnits(text, ::minimumUnits) / TOKEN_UNITS

/**
 * Tokens the replay of one exchange ([user], [assistant]) takes, from the native token growth of the turn (#2880).
 * The growth also holds what the turn sent or generated but a replay does not repeat ([notReplayed]: the RAG block, turn
 * instructions and thinking). Its token count is not known, only its bounds, so the result is the conservative cost of the
 * exchange moved into the range that the growth allows.
 *
 * Returns null when the growth says nothing about this exchange: missing, zero, negative, or too small to hold the text that
 * was sent. The caller then has no stored count, and the replay is costed with [tokenCost].
 */
fun exchangeReplayTokens(nativeGrowth: Int?, user: String, assistant: String, notReplayed: String): Int? {
    if (nativeGrowth == null || nativeGrowth <= 0) return null
    val most = nativeGrowth - minimumTokenCount(notReplayed)
    if (most < minimumTokenCount(user) + minimumTokenCount(assistant)) return null
    val least = nativeGrowth - tokenCost(notReplayed)
    return maxOf(
        minOf(tokenCost(user) + tokenCost(assistant), most),
        least,
        expectedTokenCount(user) + expectedTokenCount(assistant),
    )
}

/** One (user, assistant) exchange offered to a history replay. [nativeTokens] is its stored [exchangeReplayTokens], if any. */
data class ReplayTurn(val user: String, val assistant: String, val nativeTokens: Int? = null) {

    /** The cost with no stored count: [tokenCost] of both texts, and the turn markers. */
    val conservativeCost: Int = tokenCost(user) + tokenCost(assistant) + TURN_MARKER_TOKENS

    private val expectedCost = expectedTokenCount(user) + expectedTokenCount(assistant)

    private val storedCost: Int? = nativeTokens?.takeIf { it > 0 }?.coerceAtLeast(expectedCost)

    /** Tokens to charge against the budget: the stored count, or [conservativeCost] when there is none. */
    val cost: Int = storedCost ?: conservativeCost

    /** Tokens the turn is likely to take. The same as [cost] when a count is stored. */
    val expectedTokens: Int = storedCost ?: (expectedCost + TURN_MARKER_TOKENS)

    /** The start of both texts, without room for the markers, each cut to half of [budget] at the conservative rate, or at the stored count's rate if that is higher. */
    internal fun truncatedTo(budget: Int): ReplayTurn {
        val room = budget.toLong() * TOKEN_UNITS / 2 * conservativeCost / maxOf(cost, conservativeCost)
        return ReplayTurn(user = conservativePrefix(user, room), assistant = conservativePrefix(assistant, room))
    }
}

/** The start of [text] that costs at most [room] units. Never splits a surrogate pair. */
private fun conservativePrefix(text: String, room: Long): String {
    var units = 0L
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        units += conservativeUnits(cp)
        if (units > room) return text.substring(0, i)
        i += Character.charCount(cp)
    }
    return text
}

private fun isAsciiDigit(cp: Int) = cp in '0'.code..'9'.code

private fun isAsciiLetterOrSpace(cp: Int) = cp == ' '.code || cp in 'a'.code..'z'.code || cp in 'A'.code..'Z'.code

private fun conservativeUnits(cp: Int): Int = when {
    isAsciiDigit(cp) -> 35
    cp < 0x80 -> 16
    cp <= 0xFFFF -> TOKEN_UNITS
    else -> 2 * TOKEN_UNITS
}

/** Letters and spaces at 1/4.67 token. Everything else at the conservative rate: punctuation and digits rarely merge. */
private fun expectedUnits(cp: Int): Int = if (isAsciiLetterOrSpace(cp)) 6 else conservativeUnits(cp)

/** 5.6 characters per token, and one token for each digit. */
private fun minimumUnits(cp: Int): Int = if (isAsciiDigit(cp)) TOKEN_UNITS else 5

private inline fun sumUnits(text: String, unitsOf: (Int) -> Int): Int {
    var units = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        units += unitsOf(cp)
        i += Character.charCount(cp)
    }
    return units
}

private fun roundUpToTokens(units: Int): Int = (units + TOKEN_UNITS - 1) / TOKEN_UNITS
