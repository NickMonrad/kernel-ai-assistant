package com.kernel.ai.core.skills

/**
 * The words that undo a forget (#2960). Each must be the whole message. [isExplicit] names the forget, so it counts anywhere.
 * [isBare] can mean anything that was just done, so the chat takes it only straight after the reply to a forget; everywhere
 * else it goes where it always went. There, "no," or "oops," may come first: see [countsAfterForget].
 */
object ForgetUndoWords {
    private const val END = "(?:[\\s,]+(?:again|now|please|thanks|thank\\s+you|ta|cheers|mate))*[\\s.!?]*$"
    private const val THING = "(?:memory|memories|thing|things|one)"
    private const val JUST = "(?:just\\s+|last\\s+)?"
    private const val BACK = "(?:(?:bring|get|put)\\s+back|undo|restore)"

    private val EXPLICIT = Regex(
        "^(?:(?:undo|reverse)\\s+(?:the\\s+|that\\s+|your\\s+|my\\s+)?(?:last\\s+)?(?:forget|forgetting(?:\\s+(?:that|it))?)" +
            "|un-?forget\\s+(?:that|it|this|them)" +
            "|$BACK\\s+(?:what|the\\s+$THING(?:\\s+that)?)\\s+(?:you\\s+${JUST}forgot|i\\s+${JUST}(?:asked|told)\\s+you\\s+to\\s+forget)" +
            "|(?:bring|get|put)\\s+(?:what|the\\s+$THING(?:\\s+that)?)\\s+you\\s+${JUST}forgot\\s+back" +
            "|(?:$BACK\\s+the\\s+forgotten\\s+$THING|(?:bring|get|put)\\s+the\\s+forgotten\\s+$THING\\s+back))" + END,
        RegexOption.IGNORE_CASE,
    )
    private val BARE = Regex(
        "^(?:(?:undo|reverse)(?:\\s+(?:that|it|this))?|restore\\s+(?:that|it|them|those)|(?:bring|get|put)\\s+(?:that|it|them|those)\\s+back" +
            "|bring\\s+back\\s+(?:that|it|them|those)|i\\s+want\\s+(?:that|it|them)\\s+back)" + END,
        RegexOption.IGNORE_CASE,
    )
    private const val DELETE =
        "(?:delete|remove|erase|get\\s+rid\\s+of)\\s+(?:them|it|(?:(?:those|these|that|this|the)\\s+)?(?:(?:chat|forgotten)\\s+)?messages?)" +
            "(?:\\s+(?:from\\s+(?:the|my|our)\\s+chats?|too|as\\s+well))*" + END
    private val DELETE_MESSAGES = Regex("^$DELETE", RegexOption.IGNORE_CASE)
    private val YES_DELETE = Regex("^(?:yes|yeah|yep|yup)[\\s,.!]+(?:please[\\s,]+)?$DELETE", RegexOption.IGNORE_CASE)
    private val SECOND_THOUGHT = Regex("^(?:(?:oh|no|oops|actually|wait|sorry|yes)[\\s,.!]+)+", RegexOption.IGNORE_CASE)

    fun isExplicit(text: String): Boolean = EXPLICIT.matches(withoutLead(text))

    fun isBare(text: String): Boolean = withoutSecondThought(text).let { BARE.matches(withoutLead(it)) || BARE.matches(it) }

    /** Straight after the reply to a forget: [isBare] or [isExplicit], also after "no," or "oops,". */
    fun countsAfterForget(text: String): Boolean = isBare(text) || isExplicit(withoutSecondThought(text))

    /** "delete those messages" (#2939). It only asks the question, and the chat takes it only straight after the reply to a forget. */
    fun isDeleteMessages(text: String): Boolean = DELETE_MESSAGES.matches(withoutLead(withoutSecondThought(text)))

    /** "yes, delete them": a yes and nothing before it. */
    fun isYesAndDelete(text: String): Boolean = YES_DELETE.matches(text.trim())

    private fun withoutSecondThought(text: String): String = text.trim().replaceFirst(SECOND_THOUGHT, "")

    private fun withoutLead(text: String): String = RouterLeads.strip(text.trim()).text.trim()
}
