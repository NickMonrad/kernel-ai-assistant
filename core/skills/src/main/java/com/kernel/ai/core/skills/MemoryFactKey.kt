package com.kernel.ai.core.skills

/**
 * Compares two memories saved in one turn (#2956). The user says "my gate code is 7719" and the model repeats it as "Nick's
 * gate code is 7719.": one fact. "Isla's allergic to nuts" and "Tama's allergic to nuts" are two: only the user's own name
 * stands for "I" and "my", and every other word counts, in order.
 *
 * A false difference stores a fact twice; a false match would lose one. So only small, safe changes are ignored.
 */
internal object MemoryFactKey {

    private const val USER = "@user"
    private val LINKING = setOf("am", "is", "are")
    private val USER_LEAD = Regex("^ user(?='s |\\s)")
    private val REMEMBER_LEAD = Regex("^ (?:please )?remember ")

    /** One key per sentence of [content], so a repeat of only one of the stored sentences is found too. */
    fun sentenceKeys(content: String, userName: String?): Set<String> =
        RememberTurn.sentences(content).map { key(it.text, userName) }.filterTo(mutableSetOf()) { it.isNotEmpty() }

    private fun key(sentence: String, userName: String?): String {
        var text = " " + sentence.lowercase().replace('\u2019', '\'').replace(Regex("\\s+"), " ") + " "
        text = text.replace(REMEMBER_LEAD, " ")
        text = text.replace(USER_LEAD, " the user")
        text = text.replace(" i'm ", " i am ").replace(" i've ", " i have ")
        for (name in listOfNotNull(userName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }, "the user")) {
            text = text.replace(" $name's ", " my ").replace(" $name ", " i ")
        }
        val out = mutableListOf<String>()
        var afterUser = false
        for (raw in text.trim().split(' ')) {
            // Only closing and wrapping marks go: "-5", "$5" and "7-7-1-9" keep theirs.
            val word = raw.trimStart('"', '(', '\u201C').trimEnd('.', ',', '!', '?', ';', ':', '"', ')', '\u201D', '\u2026')
            when {
                word.isEmpty() || word in LINKING || (word == "that" && out.isEmpty()) -> Unit
                word == "i" || word == "me" -> { out += USER; afterUser = true; continue }
                word == "my" -> out += USER
                // "I like" and "Nick likes", "I have" and "Nick has", "I don't" and "Nick doesn't".
                afterUser -> out += thirdPersonStem(word)
                else -> out += word.removeSuffix("'s")
            }
            afterUser = false
        }
        return out.joinToString(" ")
    }

    private fun thirdPersonStem(verb: String): String = when {
        verb == "has" -> "have"
        verb == "doesn't" -> "don't"
        verb.length > 3 && verb.endsWith("ies") -> verb.dropLast(3) + "y"
        verb.length > 3 && Regex("(?:ch|sh|x|o|ss)es$").containsMatchIn(verb) -> verb.dropLast(2)
        verb.length > 2 && verb.endsWith("s") && !verb.endsWith("ss") -> verb.dropLast(1)
        else -> verb
    }
}
