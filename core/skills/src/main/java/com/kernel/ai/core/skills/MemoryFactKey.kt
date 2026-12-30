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
    private val USER_LEAD = Regex("^ user(?='s |\\s)", RegexOption.IGNORE_CASE)
    private val REMEMBER_LEAD = Regex("^ (?:please )?remember ", RegexOption.IGNORE_CASE)

    /** One key per sentence of [content], so a repeat of only one of the stored sentences is found too. */
    fun sentenceKeys(content: String, userName: String?): Set<String> =
        RememberTurn.sentences(content).map { key(it.text, userName) }.filterTo(mutableSetOf()) { it.isNotEmpty() }

    private fun key(sentence: String, userName: String?): String {
        fun String.swap(from: String, to: String) = replace(from, to, ignoreCase = true)
        var text = " " + sentence.replace('\u2019', '\'').replace(Regex("\\s+"), " ") + " "
        text = text.replace(REMEMBER_LEAD, " ").replace(USER_LEAD, " the user")
        text = text.swap(" i'm ", " i am ").swap(" i've ", " i have ")
        for (name in listOfNotNull(userName?.trim()?.takeIf { it.isNotEmpty() }, "the user")) {
            text = text.swap(" $name's ", " my ").swap(" $name ", " i ")
        }
        val out = mutableListOf<String>()
        var afterSubject = false
        for (raw in text.trim().split(' ')) {
            if (raw.any { it.isDigit() }) {
                // A code or a password: its case and its marks count. Only the full stop or comma of the sentence goes.
                out += raw.removeSuffix(".").removeSuffix(",")
                afterSubject = false
                continue
            }
            val word = raw.lowercase().trimStart('"', '(', '\u201C').trimEnd('.', ',', '!', '?', ';', ':', '"', ')', '\u201D', '\u2026')
            when {
                word.isEmpty() || word in LINKING || (word == "that" && out.isEmpty()) -> Unit
                word == "i" || word == "me" -> {
                    // Only a sentence that opens with "I" has the user as its subject: "call me James" has no verb after "me".
                    afterSubject = word == "i" && out.isEmpty()
                    out += USER
                    continue
                }
                word == "my" -> out += USER
                // "I like" and "Nick likes", "I have" and "Nick has", "I don't" and "Nick doesn't".
                afterSubject -> out += thirdPersonStem(word)
                else -> out += word.removeSuffix("'s")
            }
            afterSubject = false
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
