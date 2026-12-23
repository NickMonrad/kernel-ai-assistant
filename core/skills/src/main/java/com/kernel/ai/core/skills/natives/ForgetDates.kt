package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource

/** A row of the important dates list that a forget deletes (#2958). [day] is the date as shown to the user. */
data class ForgetDate(val rowId: Long, val label: String, val day: String) {
    val id: String get() = "date-$rowId"

    /** The label and the day, as a question says them and as a yes compares them. */
    val text: String get() = "$label, $day"
}

/**
 * A request about a birthday or an anniversary (#2958): "my birthday", "Mum's birthday is 3 June". The other matchers
 * compare words, and "birthday" is one word that everyone's birthday shares, so this one compares whose day it is.
 *
 * Known limits: "I turn 40 on 5 May" and a pronoun ("hers is in June") are not found.
 */
internal class ForgetDateRequest private constructor(private val asked: Mention) {

    /** Whose day a text names. [person] is null for the user's own. [of]: "Sam's mum". [with]: "mum and dad". */
    private data class Mention(
        val isBirthday: Boolean,
        val isMine: Boolean,
        val person: String? = null,
        val of: String? = null,
        val with: String? = null,
        /** "my sister Kate's birthday" is also "my sister's birthday". */
        val relation: String? = null,
    ) {
        fun isSameDayAs(other: Mention): Boolean = when {
            isBirthday != other.isBirthday || isMine != other.isMine -> false
            isMine -> true
            of != other.of || with != other.with || person == null -> false
            else -> person == other.person || person == other.relation || relation == other.person
        }
    }

    /** Who wrote a text: it decides whose "my" and "your" are. */
    private enum class Voice { USER, JANDAL, MEMORY }

    /** The first sentence of [message] that gives this day, or null. */
    fun sentenceIn(message: ForgetMessageSource, userName: Set<String>): String? =
        ForgetMemoryMatcher.sentenceParts(message.content)
            .firstOrNull { states(it, if (message.role == "user") Voice.USER else Voice.JANDAL, userName) }

    /** True when a saved memory or a chat summary gives this day. */
    fun isStatedIn(memory: String, userName: Set<String>): Boolean =
        ForgetMemoryMatcher.sentenceParts(memory).any { states(it, Voice.MEMORY, userName) }

    private fun states(sentence: String, voice: Voice, userName: Set<String>): Boolean {
        val text = sentence.replace('\u2019', '\'')
        if (QUESTION.containsMatchIn(text)) return false
        val wanted = asked.asMine(userName)
        return mentions(text, voice, userName).any { it.isSameDayAs(wanted) } ||
            (wanted.isBirthday && bornOn(text, voice, userName)?.isSameDayAs(wanted) == true)
    }

    /** "Nick's birthday" asked by Nick is his own. */
    private fun Mention.asMine(userName: Set<String>): Mention =
        if (person in userName && of == null && with == null) Mention(isBirthday, isMine = true) else this

    companion object {
        private val KIND = Regex("\\b(?:(birthdays?|b-?days?)|anniversar(?:y|ies))\\b", RegexOption.IGNORE_CASE)

        /** What follows the day's name when the text is about the day itself, not "birthday party". */
        private val ABOUT_THE_DAY = Regex(
            "^(?:'s\\b|\\s*$|\\s*[,;:!?()=\\u2013\\u2014-]|\\s+(?:\\d|(?:is|was|are|were|falls?|on|in|will|the|and|but|as|to|has|this|next|" +
                "today|tomorrow|every|date|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)))",
            RegexOption.IGNORE_CASE,
        )
        private val QUESTION = Regex("^(?:when|what|how|who|whose|where|do|does|did|is|are|can|could)\\b", RegexOption.IGNORE_CASE)
        private const val MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\p{L}*"
        private val BORN = Regex(
            "([\\p{L}'-]+)(?:\\s+(?:was|were|is|am))?\\s+born\\s+(?:on\\s+)?(?:the\\s+)?(?:\\d{1,2}(?!\\d)|(?:in\\s+)?$MONTH\\b)",
            RegexOption.IGNORE_CASE,
        )
        private val WORD = Regex("[\\p{L}\\p{N}'-]+")
        private val ADJECTIVE = Regex("^(?:wedding|next|actual|real|big|own|\\d+(?:st|nd|rd|th)?)$")
        private val LINK = Regex("\\s+(?:is|was|falls?|are|were)\\b|'s\\s+(?=(?:on\\s+)?(?:the\\s+)?\\d)", RegexOption.IGNORE_CASE)
        private val MINE = setOf("my", "our")
        private val NOBODY = setOf("the", "a", "this", "that", "his", "her", "their", "your", "its", "for", "of", "and")
        private val PRONOUNS = setOf("their", "his", "her")
        private val USER = setOf("user", "speaker")

        /** The date request in [query], or null when it is about something else ("Kiri's birthday party"). */
        fun of(query: String): ForgetDateRequest? {
            val mention = mentions(query.replace('\u2019', '\''), Voice.USER, emptySet(), nobodyIsMe = true).firstOrNull() ?: return null
            return ForgetDateRequest(mention)
        }

        /** The label a saved date would have: "Mum's birthday" for "Mum's birthday is 3 June" and "3 June is Mum's birthday". */
        fun label(query: String): String {
            val parts = query.trim().split(LINK).map { it.trim() }.filter { it.isNotEmpty() }
            return parts.firstOrNull { KIND.containsMatchIn(it) } ?: parts.firstOrNull().orEmpty()
        }

        private fun stem(word: String) = ForgetText.stem(word.removeSuffix("'s").removeSuffix("'").replace("'", ""))

        private fun mentions(text: String, voice: Voice, userName: Set<String>, nobodyIsMe: Boolean = false): List<Mention> =
            KIND.findAll(text).filter { ABOUT_THE_DAY.containsMatchIn(text.substring(it.range.last + 1)) }.mapNotNull { kind ->
                val before = WORD.findAll(text.substring(0, kind.range.first)).map { it.value.lowercase() }.toList()
                    .dropLastWhile { ADJECTIVE.matches(it) }
                mention(before, kind.groupValues[1].isNotEmpty(), voice, userName, nobodyIsMe)
            }.toList()

        private fun mention(before: List<String>, isBirthday: Boolean, voice: Voice, userName: Set<String>, nobodyIsMe: Boolean): Mention? {
            val mine = Mention(isBirthday, isMine = true)
            val last = before.lastOrNull() ?: return mine.takeIf { nobodyIsMe || voice == Voice.MEMORY }
            if (last in MINE) return mine.takeIf { voice != Voice.JANDAL }
            if (last == "your") return mine.takeIf { voice == Voice.JANDAL }
            // "The user celebrates their birthday on 5 May."
            if (last in PRONOUNS && voice == Voice.MEMORY && before.take(2).any { stem(it) in USER || stem(it) in userName }) return mine
            if (last in NOBODY) return mine.takeIf { nobodyIsMe && last == "the" }
            val person = stem(last)
            val previous = before.getOrNull(before.size - 2)
            val earlier = before.getOrNull(before.size - 3)
            if (previous != "and" && (person in USER || person in userName)) return mine
            return Mention(
                isBirthday = isBirthday,
                isMine = false,
                person = person,
                of = previous?.takeIf { it.endsWith("'s") }?.let(::stem),
                with = if (previous == "and") earlier?.let(::stem) else null,
                relation = previous?.takeIf { earlier in MINE && !it.endsWith("'s") }?.let(::stem),
            )
        }

        private fun bornOn(text: String, voice: Voice, userName: Set<String>): Mention? {
            val who = BORN.find(text)?.groupValues?.get(1)?.lowercase() ?: return null
            val person = stem(who)
            val isMine = person in USER || person in userName || (if (voice == Voice.JANDAL) person == "you" else person == "i")
            return Mention(isBirthday = true, isMine = isMine, person = person.takeUnless { isMine })
        }
    }
}
