package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetMessageSource
import java.text.Normalizer

/** A row of the important dates list that a forget deletes (#2958). [day] is the date as shown to the user. */
data class ForgetDate(val rowId: Long, val label: String, val day: String, val month: Int = 0, val dayOfMonth: Int = 0) {
    val id: String get() = "date-$rowId"

    /** The label and the day, as a question says them and as a yes compares them. */
    val text: String get() = "$label, $day"
}

/**
 * A request about a birthday or an anniversary (#2958): "my birthday", "Mum's birthday is 3 June". The other matchers
 * compare words, and "birthday" is one word that everyone's birthday shares, so this one compares whose day it is, by the
 * whole owner: "Dave Smith" is not "Sarah Smith", and "Sam's mum" is not "Sam".
 *
 * Known limits, not found: a pronoun ("hers is in June"), "Kate's is in July", and one person of two
 * who share a birthday ("Sam and Kate's birthday" for "Sam's birthday").
 */
internal class ForgetDateRequest private constructor(private val asked: List<Mention>) {

    /** What [read] makes of a query. */
    sealed interface Reading {
        /** Not about a day itself: "Bubbles", "Kiri's birthday party". */
        data object Other : Reading

        /** It cannot be told whose day it is, or it names something else too. [reply] asks. */
        data class Unclear(val reply: String) : Reading
        data class Asked(val request: ForgetDateRequest) : Reading
    }

    /** Who wrote a text: it decides whose "my" and "your" are. */
    enum class Voice { USER, JANDAL, MEMORY }

    /**
     * Whose day it is. No [links]: the user's own. "Sam's mum" is two links, the last one the person. "My mum" and "Nick's
     * mum" are both one link, "mum". [loose]: the first link may start with a word that is not a name ("celebrating dave").
     */
    data class Owner(val links: List<List<String>>, val shown: String = "your", val loose: Boolean = false) {
        fun isSame(other: Owner) = links.map(::people) == other.links.map(::people)

        /** True when a request for this owner can mean [other]: "Dave" can be "Dave Smith", "my sister" can be "my sister Kate". */
        fun canMean(other: Owner): Boolean {
            if (links.size != other.links.size) return false
            return links.indices.all { i ->
                val mine = links[i]
                val theirs = other.links[i]
                mine == theirs || people(mine) == people(theirs) || mine in shortForms(theirs) || namesOf(mine).let { it.isNotEmpty() && it.size < mine.size && it == theirs } ||
                    (i == 0 && other.loose && theirs.size > mine.size && theirs.takeLast(mine.size) == mine)
            }
        }
    }

    /** One day named in a text: whose, which kind, and the date when the text gives it. [date] is month * 100 + day, day 0 when unknown. */
    data class Mention(val isBirthday: Boolean, val owner: Owner, val date: Int? = null, val sentence: String = "") {
        fun isSameDate(other: Int?): Boolean {
            if (date == null || other == null || date == other) return true
            return date / MONTH_UNIT == other / MONTH_UNIT && (date % MONTH_UNIT == 0 || other % MONTH_UNIT == 0)
        }

        val label: String
            get() = "${if (owner.links.isEmpty() || owner.shown.contains('\'') || owner.shown.endsWith("s")) owner.shown else owner.shown + "'s"} ${if (isBirthday) "birthday" else "anniversary"}" + (date?.let { ", ${dateText(it)}" } ?: "")
    }

    /** The days in [text] that this request can mean, each with the owner that was asked for when the text's own is loose. */
    fun mentionsIn(text: String, voice: Voice, userName: Set<String>): List<Mention> =
        ForgetMemoryMatcher.sentenceParts(text).filterNot { QUESTION.containsMatchIn(it) }.flatMap { sentence ->
            val plain = sentence.replace('\u2019', '\'')
            (mentions(plain, voice, userName) + listOfNotNull(bornOn(plain, voice, userName))).mapNotNull { found ->
                val wanted = asked.firstOrNull { it.wants(found) } ?: return@mapNotNull null
                val owner = if (found.owner.loose && found.owner.links.drop(1) == wanted.owner.links.drop(1) && found.owner.links != wanted.owner.links &&
                    wanted.owner.links.isNotEmpty() && found.owner.links[0].takeLast(wanted.owner.links[0].size) == wanted.owner.links[0]
                ) wanted.owner else found.owner
                found.copy(owner = owner, sentence = sentence)
            }
        }

    /**
     * The sentence of a chat message that speaks of [day] in other words (#3050): "a cake for your mum on 3 June". It has the
     * date, or the kind of day, and it names the same person; what else it must say is decided by the matcher that finds
     * other replies. Read only when [mentionsIn] finds nothing.
     */
    fun sentenceAbout(day: Mention, message: ForgetMessageSource, userName: Set<String>, shorten: (String) -> String): String? {
        val byUser = message.role == "user"
        val voice = if (byUser) Voice.USER else Voice.JANDAL
        // "Dave Smith's birthday is 3 June", and "Dave's …" when that was asked: a reply may use either.
        val facts = (listOf(day.owner) + asked.filter { it.wants(day) }.map { it.owner }).map { owner ->
            val whose = if (owner.links.isEmpty()) "my" else owner.shown.replaceFirst(LEADING_THE, "").let { if (it.contains('\'') || it.endsWith("s")) it else "$it's" }
            "$whose ${if (day.isBirthday) "birthday" else "anniversary"}" + (day.date?.let { " is ${dateText(it)}" } ?: "")
        }.distinct()
        return ForgetMemoryMatcher.sentenceParts(message.content).firstOrNull { sentence ->
            val said = plain(shorten(sentence))
            val kinds = KIND.findAll(said).toList()
            val date = dateIn(said)
            val isAboutDay = if (kinds.isEmpty()) date != null && day.date != null else kinds.any { it.groupValues[1].isNotEmpty() == day.isBirthday }
            isAboutDay && day.isSameDate(date) && !QUESTION.containsMatchIn(said) && isNamed(day, said, voice, userName, hasDate = date != null) &&
                // One sentence at a time: a word that many messages share still counts here.
                ForgetMessageMatcher.matchingMessages(facts[0], listOf(message.copy(content = withPlainDate(said))), userName, facts.drop(1)).isNotEmpty()
        }
    }

    /**
     * True when [said] names the owner of [day], and nobody else's day: "your mum", not "Sam's mum" or "Sarah Smith". With
     * the date of [day] the name that was asked for is enough: "Dave" for "Dave Smith".
     */
    private fun isNamed(day: Mention, said: String, voice: Voice, userName: Set<String>, hasDate: Boolean): Boolean {
        val owner = day.owner
        fun isOwner(other: Owner) = other.links.isNotEmpty() &&
            (owner.isSame(other) || owner.canMean(other) || (hasDate && day.date != null && other.canMean(owner) && asked.any { it.owner.canMean(other) }))
        val days = KIND.findAll(said).map { owner(words(said.substring(0, it.range.first)), voice, userName).owner }
        if (days.any { it != null && !owner.isSame(it) && !owner.canMean(it) && !it.canMean(owner) }) return false
        val words = words(said)
        if (owner.links.isEmpty()) {
            return words.any { it.lowercase() in (if (voice == Voice.JANDAL) YOU else I) || stem(it) in userName } && words.none { stem(it) in RELATIONS }
        }
        return words.indices.any { i ->
            // "Dave Smith" is read whole, not as "Dave".
            val next = words.getOrNull(i + 1)
            val goesOn = next != null && words[i].first().isUpperCase() && next.first().isUpperCase() && !words[i].endsWith("'s") && dateIn("1 $next") == null
            !goesOn && !words[i].first().isDigit() && next?.lowercase() !in AND &&
                owner(words.take(i + 1), voice, userName).owner?.let(::isOwner) == true
        }
    }

    /** The day a row of the dates list gives, when this request can mean it. */
    fun mentionIn(date: ForgetDate, userName: Set<String>): Mention? =
        mentions(date.label.replace('\u2019', '\''), Voice.MEMORY, userName).firstOrNull { m -> asked.any { it.wants(m) } }
            ?.copy(date = date.month * MONTH_UNIT + date.dayOfMonth)

    /** True when one of the asked days can be more than one of [found], so the user has to pick. */
    fun isAmbiguous(found: List<Mention>): Boolean = asked.any { a -> found.count { a.wants(it) } > 1 }

    /** [found] without the days that a date in the request rules out: "Sam's birthday is 3 June" is not the Sam of 9 August. */
    fun narrowed(found: List<Mention>): List<Mention> = found.filter { m ->
        asked.filter { it.wants(m) }.any { a -> a.date == null || m.isSameDate(a.date) || found.none { a.wants(it) && it.date != null && it.isSameDate(a.date) } }
    }

    private fun Mention.wants(found: Mention) = isBirthday == found.isBirthday && owner.canMean(found.owner)

    companion object {
        private const val MONTH_UNIT = 100
        private val KIND = Regex("\\b(?:(birthdays?|b-?days?)|anniversar(?:y|ies))\\b", RegexOption.IGNORE_CASE)

        /** What follows the day's name when the text is about the day itself, not "birthday party". */
        private val ABOUT_THE_DAY = Regex(
            "^(?:'s\\b|\\s*$|\\s*[,;:!?()=\\u2013\\u2014-]|\\s+(?:\\d|(?:is|was|are|were|falls?|on|in|will|the|and|but|as|to|has|this|next|" +
                "today|tomorrow|every|date|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)))",
            RegexOption.IGNORE_CASE,
        )
        private val QUESTION = Regex("^(?:when|what|how|who|whose|where|do|does|did|is|are|can|could)\\b", RegexOption.IGNORE_CASE)
        private const val MONTH = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)(?:uary|ruary|ch|il|e|y|ust|t|tember|ober|ember)?"
        private const val DAY = "(\\d{1,2})(?:st|nd|rd|th)?(?![\\d:])"
        private val DAY_MONTH = Regex("\\b$DAY\\s+(?:of\\s+)?$MONTH\\b", RegexOption.IGNORE_CASE)
        private val MONTH_DAY = Regex("\\b$MONTH\\s+(?:the\\s+)?$DAY\\b", RegexOption.IGNORE_CASE)
        private val IN_MONTH = Regex("\\bin\\s+(?:early\\s+|late\\s+|mid-?\\s*)?$MONTH\\b", RegexOption.IGNORE_CASE)
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val MONTH_NAMES = listOf(
            "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
        )

        /** "was born on 5 May", "turns 40 on 5 May", "will be 40 on 5 May". */
        private val BORN = Regex("(?:\\s+(?:was|were|is|am|are|will\\s+be))?\\s+(?:born|turn(?:s|ed|ing)?\\s+\\d{1,3}|(?<=\\bbe\\s)\\d{1,3})\\s+(?:on\\s+|in\\s+)?(?=(?:the\\s+)?\\d{1,2}(?!\\d)|$MONTH\\b)", RegexOption.IGNORE_CASE)
        private val IN_LAW = Regex("\\s+in\\s+law\\b", RegexOption.IGNORE_CASE)
        private val WORD = Regex("[\\p{L}\\p{N}'-]+|&")
        private val DAY_WORD = Regex("^(?:wedding|next|actual|real|big|own|\\d+(?:st|nd|rd|th)?)$")
        private val LINK = Regex("\\s+(?:is|was|falls?|are|were)\\b|'s\\s+(?=(?:on\\s+)?(?:the\\s+)?\\d)", RegexOption.IGNORE_CASE)

        /** "... and Kate's" after "Sam's birthday": the same kind of day again. */
        private val AND_OWNER = Regex("^\\s+and\\s+((?:[\\p{L}'-]+\\s+){0,3}[\\p{L}-]+(?:'s|s'))\\s*$", RegexOption.IGNORE_CASE)

        /** "the birthday of my mum" is "my mum's birthday". */
        private val DAY_OF = Regex("^(?:the\\s+)?(?:date\\s+of\\s+)?(birthday|anniversary)\\s+of\\s+((?:[\\p{L}'-]+\\s+){0,3}[\\p{L}-]+)$", RegexOption.IGNORE_CASE)

        /** "... and my address": something else to forget. "and she turns 40" is about the same day. */
        private val AND_MORE = Regex("\\band\\s+(?!(?:he|she|they|it|i|we|that|on|in|the\\s+year)\\b)", RegexOption.IGNORE_CASE)

        private val AND = setOf("and", "&")
        private val YOU = setOf("you", "your", "you're", "you'll")
        private val I = setOf("i", "my", "i'm", "i'll")
        private val LEADING_THE = Regex("^the\\s+", RegexOption.IGNORE_CASE)
        private val MINE = setOf("my", "our")
        private val PRONOUNS = setOf("their", "his", "her")
        private val USER = setOf("user", "speaker")

        /** People named by what they are to the user, so "mum" and "my mum" are one person. */
        private val RELATIONS = setOf(
            "mum", "dad", "parent", "sister", "brother", "sibling", "wife", "husband", "partner", "fiance", "fiancee", "girlfriend", "boyfriend",
            "son", "daughter", "kid", "child", "children", "baby", "twin", "cousin", "aunt", "auntie", "aunty", "uncle", "niece", "nephew",
            "nan", "nana", "gran", "granny", "grandma", "grandmother", "granddad", "grandad", "grandpa", "grandfather", "grandson", "granddaughter",
            "koro", "kuia", "whaea", "matua", "moko", "friend", "mate", "neighbour", "neighbor", "flatmate", "bos", "colleague", "workmate", "teacher",
            "dog", "cat", "pet", "ex", "step", "half", "god", "stepmum", "stepdad", "stepson", "stepdaughter", "stepsister", "stepbrother",
            "godmother", "godfather", "godson", "goddaughter",
        )
        private val SAME_RELATION = mapOf("mom" to "mum", "mother" to "mum", "mummy" to "mum", "mam" to "mum", "father" to "dad", "daddy" to "dad", "hubby" to "husband")

        /** These only say more about a relation: "my older sister" can be "my sister". "Ex" and "step" cannot be left out. */
        private val QUALIFIERS = setOf("older", "younger", "big", "little", "eldest", "oldest", "youngest", "best", "late", "dear")

        /** Words before an owner that are never part of the name. */
        private val NOT_A_NAME = (
            "the a an this that these those its for of on at in as to with from by about or but so because if when while which than then " +
                "is was are were be been being will has have had do does did it it's that's i i'm i've we you he she they who what how " +
                "remember forget forgot know think believe celebrate celebrated love loved missed miss note save add delete remove update got get " +
                "today tomorrow tonight yesterday it'll also oh hi hey yes yeah no ok okay please happy just now actually until till before after " +
                "since between all any every someone's somebody's everyone's everybody's today's tomorrow's what's who's here's there's let's fact say said says tell told me us him them not never always both organise plan planning buy for"
            ).split(' ').toSet()

        /** The date request in [query] (#2958): whose day or days, or why that is unclear. */
        fun read(query: String, userName: Set<String> = emptySet()): Reading {
            val text = DAY_OF.replace(plain(query), "$2's $1")
            val kinds = KIND.findAll(text).filter { ABOUT_THE_DAY.containsMatchIn(text.substring(it.range.last + 1)) }.toList()
            if (kinds.isEmpty()) return Reading.Other
            val asked = mutableListOf<Mention>()
            kinds.forEachIndexed { i, kind ->
                val isBirthday = kind.groupValues[1].isNotEmpty()
                var before = words(text.substring(if (i == 0) 0 else kinds[i - 1].range.last + 1, kind.range.first))
                if (i > 0) before = before.drop(before.indexOfFirst { it.lowercase() in AND } + 1)
                val end = kinds.getOrNull(i + 1)?.range?.first ?: text.length
                val date = dateIn(text.substring(kind.range.last + 1, end)) ?: dateIn(text.substring(if (i == 0) 0 else kinds[i - 1].range.last + 1, kind.range.first))
                val parsed = owner(before, Voice.USER, userName, isRequest = true)
                if (parsed.left.any { it.lowercase() in AND }) return Reading.Unclear(ForgetMemoryReplies.ONE_AT_A_TIME)
                val owner = parsed.owner?.orOurs(isBirthday, userName) ?: return Reading.Unclear(ForgetMemoryReplies.WHOSE_DAY)
                asked += Mention(isBirthday, owner, date)
                // Two people have two birthdays, but one anniversary.
                if (isBirthday) asked += joined(owner).map { Mention(true, it, date) }
            }
            val after = text.substring(kinds.last().range.last + 1)
            val more = AND_OWNER.find(after)
            if (more != null) {
                val owner = owner(words(more.groupValues[1]), Voice.USER, userName, isRequest = true).owner ?: return Reading.Unclear(ForgetMemoryReplies.WHOSE_DAY)
                asked += Mention(kinds.last().groupValues[1].isNotEmpty(), owner)
            } else if (AND_MORE.containsMatchIn(after)) {
                return Reading.Unclear(ForgetMemoryReplies.ONE_AT_A_TIME)
            }
            return Reading.Asked(ForgetDateRequest(asked.distinct()))
        }

        /** The label a saved date would have: "Mum's birthday" for "Mum's birthday is 3 June" and "3 June is Mum's birthday". */
        fun label(query: String): String {
            val parts = query.trim().split(LINK).map { it.trim() }.filter { it.isNotEmpty() }
            return parts.firstOrNull { KIND.containsMatchIn(it) } ?: parts.firstOrNull().orEmpty()
        }

        /** "3 June", or "June" when only the month is known. */
        private fun dateText(date: Int): String {
            val month = MONTH_NAMES[date / MONTH_UNIT - 1]
            return if (date % MONTH_UNIT == 0) month else "${date % MONTH_UNIT} $month"
        }

        private fun plain(text: String) = IN_LAW.replace(text.replace('\u2019', '\''), "-in-law")
        private fun words(text: String) = WORD.findAll(text).map { it.value }.toList()

        private fun stem(word: String): String {
            // Macrons and accents do not make another person, as in the dates list (#2689).
            val folded = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            val stem = ForgetText.stem(folded.removeSuffix("'s").removeSuffix("'").replace("'", ""))
            return SAME_RELATION[stem] ?: stem
        }

        /** The people in [link], in any order: "Mum and Dad" is "Dad and Mum". */
        private fun people(link: List<String>): Set<String> = link.joinToString(" ").split(" and ").toSet()

        private fun namesOf(link: List<String>) = link.dropWhile { it in RELATIONS || it in QUALIFIERS || it.endsWith("-in-law") }

        /** The shorter ways to say [link]: "Kate" and "sister" for "older sister Kate", "Dave" for "Dave Smith". Not for two people. */
        private fun shortForms(link: List<String>): Set<List<String>> {
            if (link.any { it in AND }) return emptySet()
            val names = namesOf(link)
            val relation = link.dropLast(names.size)
            return listOf(names, names.take(1), relation, relation.filter { it !in QUALIFIERS }).filterTo(HashSet()) { it.isNotEmpty() && it != link }
        }

        /** "Sam and Kate" as Sam and as Kate; "me" is the user. */
        private fun joined(owner: Owner): List<Owner> {
            val link = owner.links.singleOrNull() ?: return emptyList()
            if (link.none { it in AND }) return emptyList()
            return link.joinToString(" ").split(" and ").map { it.trim() }.filter { it.isNotEmpty() }.map { person ->
                if (person == "me") Owner(emptyList()) else Owner(listOf(person.split(' ')), person.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } + "'s")
            }
        }

        private fun dateIn(text: String): Int? {
            DAY_MONTH.find(text)?.let { return number(it.groupValues[2], it.groupValues[1]) }
            MONTH_DAY.find(text)?.let { return number(it.groupValues[1], it.groupValues[2]) }
            return IN_MONTH.find(text)?.let { number(it.groupValues[1], "0") }
        }

        /** "June 3rd" as "3 June", so that the word matcher compares the same words. */
        private fun withPlainDate(text: String): String {
            val date = dateIn(text) ?: return text
            if (date % MONTH_UNIT == 0) return text
            return text.replace(if (DAY_MONTH.containsMatchIn(text)) DAY_MONTH else MONTH_DAY, dateText(date))
        }

        private fun number(month: String, day: String) = (MONTHS.indexOf(month.lowercase()) + 1) * MONTH_UNIT + day.toInt()

        /** [text] is one sentence. */
        private fun mentions(text: String, voice: Voice, userName: Set<String>): List<Mention> {
            val said = plain(text)
            val kinds = KIND.findAll(said).toList()
            return kinds.mapIndexedNotNull { i, kind ->
                if (!ABOUT_THE_DAY.containsMatchIn(said.substring(kind.range.last + 1))) return@mapIndexedNotNull null
                val start = if (i == 0) 0 else kinds[i - 1].range.last + 1
                val before = said.substring(start, kind.range.first)
                val isBirthday = kind.groupValues[1].isNotEmpty()
                val owner = owner(words(before), voice, userName).owner?.orOurs(isBirthday, userName) ?: return@mapIndexedNotNull null
                val after = said.substring(kind.range.last + 1, kinds.getOrNull(i + 1)?.range?.first ?: said.length)
                Mention(isBirthday, owner, dateIn(after) ?: dateIn(before))
            }
        }

        private fun bornOn(text: String, voice: Voice, userName: Set<String>): Mention? {
            val said = plain(text)
            val born = BORN.find(said) ?: return null
            val before = words(said.substring(0, born.range.first))
            val last = before.lastOrNull()?.lowercase() ?: return null
            val isMine = if (voice == Voice.JANDAL) last == "you" else last == "i"
            val owner = if (isMine) Owner(emptyList()) else owner(before, voice, userName).owner ?: return null
            return Mention(isBirthday = true, owner = owner, date = dateIn(said.substring(born.range.last + 1)))
        }

        /** An anniversary that the user shares is the user's own: "Nick and Jo's anniversary" is "our anniversary". */
        private fun Owner.orOurs(isBirthday: Boolean, userName: Set<String>): Owner {
            val link = links.singleOrNull() ?: return this
            val isShared = "and" in link && link.any { it == "me" || it in USER || it in userName }
            return if (!isBirthday && isShared) Owner(emptyList()) else this
        }

        /** [left]: the words before the owner that were not read. */
        private class Parsed(val owner: Owner?, val left: List<String>)

        /** Reads the owner that ends [said], from right to left. In a request every word up to a small word belongs to it. */
        private fun owner(said: List<String>, voice: Voice, userName: Set<String>, isRequest: Boolean = false): Parsed {
            val words = said.dropLastWhile { DAY_WORD.matches(it.lowercase()) }
            val mine = if (voice == Voice.JANDAL) setOf("your") else MINE
            fun isUser(i: Int) = stem(words[i]).let { it in USER || it in userName } && words.getOrNull(i - 1)?.let { stem(it) in RELATIONS } != true
            val self = Owner(emptyList())
            val last = words.lastOrNull()?.lowercase() ?: return Parsed(self.takeIf { voice == Voice.MEMORY }, emptyList())
            if (last in mine) return Parsed(self, words.dropLast(1))
            // "The user celebrates their birthday on 5 May."
            if (last in PRONOUNS) return Parsed(self.takeIf { voice == Voice.MEMORY && words.indices.take(2).any(::isUser) }, words.dropLast(1))
            if (last in NOT_A_NAME || last in AND || last == "your" || last == "my") return Parsed(null, words)
            if (isUser(words.lastIndex) && words.getOrNull(words.size - 2)?.lowercase() !in AND) return Parsed(self, words.dropLast(1))

            val links = ArrayDeque<MutableList<String>>()
            links.addFirst(mutableListOf(stem(last)))
            val isLowerCase = words.none { it.first().isUpperCase() }
            var loose = false
            var start = words.lastIndex
            var i = words.lastIndex - 1
            loop@ while (i >= 0) {
                val word = words[i].lowercase()
                val link = links.first()
                val possessive = word.endsWith("'s") || word.endsWith("s'")
                when {
                    link.first() == "and" && word in mine -> { link.add(0, "me"); start = i; i--; break@loop }
                    word in mine -> { i--; break@loop }
                    word in NOT_A_NAME -> break@loop
                    word in PRONOUNS || word == "your" || word == "my" -> return Parsed(null, words.take(i))
                    word in AND -> {
                        if (!isOwnerWord(words.getOrNull(i - 1), isRequest)) break@loop
                        link.add(0, "and")
                    }
                    link.first() == "and" -> link.add(0, stem(word))
                    possessive || (word.endsWith("s") && link.all { it in RELATIONS } && stem(word) !in RELATIONS && isRequest) -> {
                        if (isUser(i)) { i -= if (words.getOrNull(i - 1)?.lowercase() == "the") 2 else 1; break@loop }
                        links.addFirst(mutableListOf(stem(word)))
                    }
                    word.first().isDigit() -> break@loop
                    isRequest || stem(word) in RELATIONS || word in QUALIFIERS -> link.add(0, if (word in QUALIFIERS) word else stem(word))
                    words[i].first().isUpperCase() && words[i + 1].first().isUpperCase() -> { loose = i == 0; link.add(0, stem(word)) }
                    isLowerCase && !loose -> { loose = true; link.add(0, stem(word)) }
                    else -> break@loop
                }
                start = i
                i--
            }
            if (links.first().first() == "and") links.first().removeAt(0)
            val shown = words.subList(start, words.size).joinToString(" ")
            return Parsed(Owner(links.map { it.toList() }, shown, loose), if (i >= 0) words.take(i + 1) else emptyList())
        }

        /** The word before "and" when two people share a day: "Mum and Dad's", "Sam's and Kate's". */
        private fun isOwnerWord(word: String?, isRequest: Boolean): Boolean = word != null && word.lowercase().let { w ->
            w !in NOT_A_NAME && !w.first().isDigit() && MONTHS.none { w.startsWith(it) && w.length >= 3 && MONTH_NAMES.any { m -> m.lowercase() == w } } &&
                (isRequest || w.endsWith("'s") || word.first().isUpperCase() || stem(w) in RELATIONS)
        }
    }
}
