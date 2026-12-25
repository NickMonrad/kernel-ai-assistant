package com.kernel.ai.core.skills

/**
 * The words that undo a forget (#2960). Each must be the whole message. [isExplicit] names the forget, so it counts anywhere.
 * [isBare] can mean anything that was just done, so the chat takes it only straight after the reply to a forget; everywhere
 * else it goes where it always went.
 */
object ForgetUndoWords {
    private const val END = "(?:[\\s,]+(?:again|now|please|thanks|thank\\s+you|cheers|mate))*[\\s.!?]*$"
    private const val THING = "(?:memory|memories|thing|things|one)"
    private const val JUST = "(?:just\\s+|last\\s+)?"

    private val EXPLICIT = Regex(
        "^(?:(?:undo|reverse)\\s+(?:the\\s+|that\\s+|your\\s+|my\\s+)?(?:last\\s+)?(?:forget|forgetting(?:\\s+(?:that|it))?)" +
            "|un-?forget\\s+(?:that|it|this|them)" +
            "|(?:bring|get|put)\\s+back\\s+(?:what|the\\s+$THING(?:\\s+that)?)\\s+(?:you\\s+${JUST}forgot|i\\s+${JUST}(?:asked|told)\\s+you\\s+to\\s+forget)" +
            "|(?:bring|get|put)\\s+(?:what|the\\s+$THING(?:\\s+that)?)\\s+you\\s+${JUST}forgot\\s+back" +
            "|(?:bring|get|put)\\s+(?:back\\s+the\\s+forgotten\\s+$THING|the\\s+forgotten\\s+$THING\\s+back))" + END,
        RegexOption.IGNORE_CASE,
    )
    private val BARE = Regex(
        "^(?:(?:undo|reverse)(?:\\s+(?:that|it|this))?|(?:bring|get|put)\\s+(?:that|it|them|those)\\s+back|bring\\s+back\\s+(?:that|it|them|those)" +
            "|i\\s+want\\s+(?:that|it|them)\\s+back)" + END,
        RegexOption.IGNORE_CASE,
    )

    fun isExplicit(text: String): Boolean = EXPLICIT.matches(withoutLead(text))

    fun isBare(text: String): Boolean = BARE.matches(withoutLead(text)) || BARE.matches(text.trim())

    private fun withoutLead(text: String): String = RouterLeads.strip(text.trim()).text.trim()
}
