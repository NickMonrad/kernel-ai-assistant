package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.usecase.SummaryFilter
import com.kernel.ai.core.skills.RememberTurn
import com.kernel.ai.core.skills.RouterLeads
import com.kernel.ai.core.skills.natives.KeepRequest.Target
import com.kernel.ai.core.skills.natives.SecretText.Token
import javax.inject.Inject

/**
 * Takes the codes, PINs and passwords out of a text that the user did not ask to keep (#2981). Used for the model's save_memory,
 * the chat summary and the intro profile text. The rest of the text stays.
 */
object UnaskedSecrets {

    /** One message of the chat. */
    class Said(val byUser: Boolean, val text: String)

    /** [text] without the unasked secrets, judged by the messages of [chat]. The same text when there are none; empty when nothing is left. */
    fun without(text: String, chat: List<Said>): String {
        val tokens = SecretText.tokens(text)
        val secrets = SecretText.secrets(tokens)
        val asks = Asks(chat, secrets.map { it.text }.toSet())
        val repeated = SecretText.mentions(tokens, asks.unasked).filter { SecretText.speaksOfSecret(tokens, clauseAt(tokens, it.first), it) }
        val held = secrets.filter { it.text !in asks.asked }.map { it.span } + repeated
        return if (held.isEmpty()) text else rest(tokens, held)
    }

    /**
     * [text] without what it says of how a password is ("my wifi password is terrible"), unless the user asked to keep it (#3162). It is no
     * code, but the model saved it as a fact, with nobody asking. Only for the model's own save.
     */
    fun withoutStates(text: String, chat: List<Said>): String {
        val tokens = SecretText.tokens(text)
        val states = SecretText.states(tokens)
        if (states.isEmpty()) return text
        val asked = Asks(chat, emptySet(), withStates = true).asked
        val held = states.filter { it.text !in asked }.map { it.span }
        return if (held.isEmpty()) text else rest(tokens, held)
    }

    internal fun isState(word: String) = word in STATES || (word != "saved" && DESCRIBES.matches(word))

    /** [part] of [message], or the whole message, says a secret without asking to keep it. */
    fun isIn(part: String, message: String = part): Boolean = without(part, listOf(Said(byUser = true, message))) != part

    /** [text] says a secret, asked for or not. */
    fun namesOne(text: String): Boolean = SecretText.secrets(SecretText.tokens(text)).isNotEmpty()

    /** [message], the last one of [chat], tells a secret that nobody asked to keep. "Is my gate code 7719?" asks about one. */
    fun isToldIn(message: String, chat: List<Said>): Boolean =
        namesOne(message) && message.split(PART).filterNot(ASKS_IF::containsMatchIn).joinToString(" ").let { without(it, chat) != it }

    /**
     * [message] is nothing but that: "Kia ora, my boat code is 4386". The app can then answer without the model, so any other word, a
     * question or an answer to Jandal's question ("What should the text say?") makes it false.
     */
    fun isAllOf(message: String, chat: List<Said>): Boolean {
        if ('?' in message || !isToldIn(message, chat)) return false
        if (chat.lastOrNull { !it.byUser }?.let { asksSomething(it.text) } == true) return false
        val tokens = SecretText.tokens(message)
        val said = SecretText.secrets(tokens).flatMap { secret -> secret.takeIf { it.name?.isOwned(tokens) == true && it.looksLikeCode() }?.let { it.value + it.name!!.range }.orEmpty() }.toSet()
        return said.isNotEmpty() && tokens.indices.all { it in said || tokens[it].word in AROUND }
    }

    /** "My password is rubbish" and "the class code is MATH101" say no code for sure. */
    private fun SecretText.Secret.looksLikeCode() = text.all(Char::isDigit) ||
        (name?.kind in setOf(SecretText.Kind.PASSWORD, SecretText.Kind.LOGIN) && text.any(Char::isLetter) && !text.all(Char::isLetter))

    /**
     * The codes that [isToldIn] is about, for [keptIn] and [usedIn]. "My password is rubbish" and "my username is locked" say how it is, so they are none
     * here. That is only for what the app says about it: [without] still takes such a word out.
     */
    fun toldIn(message: String, chat: List<Said>): Set<String> {
        if (!isToldIn(message, chat)) return emptySet()
        val tokens = SecretText.tokens(message)
        val secrets = SecretText.secrets(tokens)
        val asked = Asks(chat, secrets.map { it.text }.toSet()).asked
        return secrets.filter { it.text !in asked }.map { it.said(tokens) }.filterNot { DESCRIBES.matches(it) }.map(::plain).filter { it.isNotEmpty() }.toSet()
    }

    /** The ones of [codes] that the stored [memory] says as a code. "My dog is called Biscuit" doesn't keep the password "biscuit". */
    fun keptIn(memory: String, codes: Set<String>): Set<String> {
        if (codes.isEmpty()) return emptySet()
        val tokens = SecretText.tokens(memory)
        return codes intersect SecretText.secrets(tokens).map { plain(it.said(tokens)) }.toSet()
    }

    /**
     * The ones of [codes] that [words], one argument of an action, says as a word or number of its own. "Six oh five two" and "6 0 5 2" are
     * one number, and so is all of "021 6052 118" and "60.52".
     */
    fun usedIn(words: String, codes: Set<String>): Set<String> {
        if (codes.isEmpty()) return emptySet()
        val text = DIGIT_RUN.replace(digits(words)) { run -> run.value.filter(Char::isDigit) }
        val whole = text.split(WORD_END).flatMap { word -> if (word.any(Char::isLetter)) word.split(NAME_END) + word else listOf(word.trim('.', ':', '/')) }
            .map { word -> if (word.any(Char::isLetter)) word.filter(Char::isLetterOrDigit) else word.trim { !it.isLetterOrDigit() } }.toSet()
        return codes.filter { it in whole }.toSet()
    }

    /** [fact] shares a word or a number with [message], and neither may tell a code: three digits in all, also spoken, or a secret (#3208). In doubt it is false. */
    fun isPlainFactFrom(fact: String, message: String): Boolean {
        if (listOf(fact, message).any { text -> digits(text).count(Char::isDigit) >= 3 || namesOne(text) }) return false
        fun content(text: String) = SavedMemoryText.words(text).map { it.norm }.filter { it !in SavedMemoryText.SMALL && it !in SavedMemoryText.REWORDING && it != "one" }.map(SavedMemoryText::stem).toSet()
        return content(fact).any { it in content(message) }
    }

    private fun SecretText.Secret.said(tokens: List<Token>) = value.joinToString(" ") { tokens[it].raw }

    /** The letters and digits of [text], with spoken numbers as digits. */
    private fun plain(text: String): String = digits(text).filter(Char::isLetterOrDigit)

    private fun digits(text: String): String {
        val words = REPEATED.replace(text.replace("\\n", " ").lowercase()) { if (it.groupValues[1] == "double") "${it.groupValues[2]} ${it.groupValues[2]}" else "${it.groupValues[2]} ${it.groupValues[2]} ${it.groupValues[2]}" }
        return SPOKEN.replace(LETTER_O.replace(words, "oh")) { SavedMemoryText.numbers(SavedMemoryText.words(it.value)).joinToString("") }
    }

    /** What [message] says to the app's own line in [reply]: true to keep the code after all, false not to, null when it says something else (#3162). */
    fun wantsKept(message: String, reply: String): Boolean? {
        // After an offer or an answer behind the line, a yes is about that. "Save 4387" is another code.
        if (reply.trim() != SECRET_NOT_SAVED || message.length > MAX_YES || SecretText.tokens(message).any { it.word.any(Char::isDigit) || SecretText.isNumber(it) }) return null
        return if (isYes(message)) true else if (LEAVE_IT.matches(wordsOf(message))) false else null
    }

    /** [message] is a clear yes or "save it", and nothing else. */
    fun isYes(message: String): Boolean = message.length <= MAX_YES && message.none(Char::isDigit) && KEEP_IT.matches(wordsOf(message))

    /** [message] is a clear no, and nothing else. */
    fun isNo(message: String): Boolean = message.length <= MAX_YES && LEAVE_IT.matches(wordsOf(message))

    private fun wordsOf(message: String) = message.lowercase().replace('\u2019', '\'').split(NO_LETTER).filter { it.isNotEmpty() }.joinToString(" ")

    /** The user's [message] with only a code in it, without the greeting, when they want it kept after all. Beside a command that ran (#3167), its sentences with only a code. */
    internal fun onlyCode(message: String): String? = codeAlone(message)
        ?: RememberTurn.sentences(message).mapNotNull { codeAlone(it.text) }.joinToString(" ").ifEmpty { null }

    private fun codeAlone(text: String): String? = RouterLeads.strip(text).text.takeIf { isAllOf(text, listOf(Said(byUser = true, text))) }

    /** [reply] ends with a question, and not one that asks for nothing in particular ("How can I help?"). */
    private fun asksSomething(reply: String): Boolean {
        val text = reply.replace('\u2019', '\'').trimEnd { !it.isLetterOrDigit() && it != '?' }
        return text.endsWith('?') && !OPEN_QUESTION.matches(text.trimEnd('?').split('.', '!', '?', '\n').last().trim())
    }

    /** "My boat code", "the PIN", "Mum's gate code". Not "try code 4821" or "what's my gate code". */
    private fun SecretText.Noun.isOwned(tokens: List<Token>): Boolean {
        val words = range.map { tokens[it].word }
        return words.none { it in QUESTIONS } && words.any { it in OWNED_BY || (it.endsWith("'s") && it !in AROUND) }
    }

    /** [text] with a code, without its "remember that" (#3162): "My gate code is 7719. Remember that." is "My gate code is 7719." */
    fun withoutAsk(text: String): String {
        val facts = text.trim().split(PART).filterNot(SaveRequest::isOnlyAsk)
        return if (facts.isEmpty() || !namesOne(text)) text.trim() else facts.joinToString(" ").trimEnd(',', ';')
    }

    /** "Don't save or remember that", "don't go and save it" and "don't, um, save that" are one clause here. */
    private fun clauses(text: String) = KeepRequest.clauses(ONE_REQUEST.replace(DONT_COMMA.replace(text, "$1 "), " "))

    /**
     * What [clause] asks to keep. For a code only a clear request counts (#3162): one with a "don't", "not", "never" or "forget" in it asks
     * nothing. "I don't have a pen can you save it" is two clauses without a comma.
     */
    private fun target(clause: String): Target {
        if (!isUnclear(clause)) return KeepRequest.of(clause)
        val last = clause.split(NEW_REQUEST).last()
        return if (last == clause || isUnclear(last)) Target.OTHER else KeepRequest.of(last)
    }

    private fun isUnclear(clause: String) = UNCLEAR.containsMatchIn(DONT_FORGET.replace(clause, " "))

    /** What is left of [tokens] without the sentences of [held]. A clause beside the secret stays when it is a statement of its own. */
    private fun rest(tokens: List<Token>, held: List<IntRange>): String {
        val dropped = held.flatten().toSet()
        val hit = dropped.map { tokens[it].sentence }.toSet()
        return tokens.indices.groupBy { tokens[it].sentence }.values.mapNotNull { sentence ->
            if (tokens[sentence.first()].sentence !in hit) return@mapNotNull sentence.joinToString(" ") { tokens[it].raw }
            clauses(tokens, sentence).filter { clause -> clause.none { it in dropped } }
                .mapNotNull { clause -> SaveThat.statement(clause.joinToString(" ") { tokens[it].raw }.trimEnd(',', ';', ':', ' ')) }
                .joinToString(" ") { it.trimEnd('.', '!') + "." }.ifEmpty { null }
        }.joinToString(" ")
    }

    private fun clauses(tokens: List<Token>, sentence: List<Int>): List<List<Int>> {
        val out = mutableListOf(mutableListOf<Int>())
        for (i in sentence) {
            if (tokens[i].word in CONNECTORS) {
                out += mutableListOf<Int>()
                continue
            }
            out.last() += i
            if (tokens[i].breaks) out += mutableListOf<Int>()
        }
        return out.filter { it.isNotEmpty() }
    }

    private fun clauseAt(tokens: List<Token>, at: Int): List<Int> {
        fun ends(i: Int) = tokens[i].breaks || tokens[i].word in CONNECTORS
        var from = at
        while (from > 0 && at - from < WINDOW && !ends(from - 1) && tokens[from - 1].sentence == tokens[at].sentence) from--
        var to = at
        while (to < tokens.size - 1 && to - at < WINDOW && !ends(to) && tokens[to + 1].sentence == tokens[at].sentence) to++
        return (from..to).toList()
    }

    /** One message, with the secrets it names and the places where it says one of the values [looksFor] without a name. */
    private class Message(val byUser: Boolean, text: String, looksFor: Set<String>, withStates: Boolean) {
        val tokens = SecretText.tokens(text)
        val nouns = SecretText.nouns(tokens)
        val secrets = (SecretText.secrets(tokens) + if (withStates) SecretText.states(tokens) else emptyList()).let { named ->
            named + SecretText.mentions(tokens, looksFor - named.map { it.text }.toSet()).map { SecretText.Secret(SecretText.textAt(tokens, it), it, it.first, it.last) }
        }
        val sentences = tokens.indices.groupBy { tokens[it].sentence }
        private val nounAt = nouns.flatMap { noun -> noun.range.map { it to noun } }.toMap()
        private val secretAt = secrets.flatMap { secret -> secret.value.map { it to secret } }.toMap()

        /** The words at [at], with "that" for what [isIt] accepts, so that "store my gate code 4821" reads as "store that". */
        fun plain(at: Iterable<Int>, isIt: (SecretText.Noun?, String?) -> Boolean = { _, _ -> true }): String {
            val out = StringBuilder()
            var wasIt = false
            for (i in at) {
                val token = tokens[i]
                // "7719 not 7718" refuses nothing.
                if (token.word == "not" && tokens.getOrNull(i + 1)?.word?.first()?.isDigit() == true) continue
                val noun = nounAt[i]
                val secret = secretAt[i]
                val isThat = (noun != null && isIt(noun, null)) || (secret != null && isIt(null, secret.text)) || token.word == "something"
                if (token.word !in FILLERS && !(isThat && wasIt)) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append(if (isThat) "that" else token.word)
                }
                if (token.breaks) out.append(token.raw.last { !it.isLetterOrDigit() && it != '"' && it != '\'' && it != ')' }.takeIf { it in ".?!" } ?: ',')
                wasIt = isThat && !token.breaks
            }
            return out.toString()
        }

        fun isSecret(at: Int) = at in secretAt

        /** False when nothing in the message asks to keep anything, so that most messages need no closer look. */
        val mayAsk by lazy { clauses(plain(tokens.indices)).any { target(it) != Target.OTHER } }
        val isUnwanted by lazy { NOT_WANTED.containsMatchIn(plain(tokens.indices)) }
    }

    /** Which secrets of a chat the user asked to keep. When the request is clear but its object is not, the secret counts as asked. */
    private class Asks(private val chat: List<Said>, looksFor: Set<String>, withStates: Boolean = false) {
        val asked = mutableSetOf<String>()
        private val messages = chat.map { Message(it.byUser, it.text, looksFor, withStates) }
        private val user = messages.indices.filter { messages[it].byUser }
        private val names = user.flatMap { i -> messages[i].secrets.mapNotNull { it.name } }.distinctBy { it.describe() }
        private val laterAsks = user.filter { i -> messages[i].let { it.nouns.isNotEmpty() && it.secrets.isEmpty() && it.mayAsk } }
        val unasked: Set<String>

        init {
            val all = mutableSetOf<String>()
            for ((k, at) in user.withIndex()) {
                val before = user.getOrNull(k - 1)?.let(messages::get)
                val next = user.getOrNull(k + 1)
                val message = messages[at]
                val isAnswer = before != null && isShortAnswer(message, before)
                // "4821" on its own answers "What's the code?" after "save my gate code".
                if (isAnswer) SecretText.secrets(SecretText.tokens("PIN " + chat[at].text)).forEach { asked += it.text }
                for (secret in message.secrets.distinctBy { it.text to it.name?.describe() }) {
                    all += secret.text
                    if (secret.text in asked) continue
                    if (isAnswer || asksWithin(message, secret) || (next != null && asksNext(at, next, secret)) || asksLater(at, message, secret)) asked += secret.text
                }
            }
            unasked = all - asked
        }

        /** [noun] in a request means [secret], and no other secret of the chat fits it better. */
        private fun means(noun: SecretText.Noun, secret: SecretText.Secret): Boolean {
            val name = secret.name ?: return true
            if (noun.fits(name)) return noun.hasHeadOf(name) || names.none { noun.hasHeadOf(it) && noun.fits(it) }
            return name.fits(noun) && names.none { noun.fits(it) }
        }

        private fun Message.plainFor(at: Iterable<Int>, secret: SecretText.Secret) =
            plain(at) { noun, value -> if (noun != null) means(noun, secret) else value == secret.text }

        /** The message only gives the value, after the user asked to keep something: "save my PIN", "What is it?", "4821". */
        private fun isShortAnswer(message: Message, before: Message): Boolean {
            if (message.tokens.size > SHORT_ANSWER || before.secrets.isNotEmpty() || !before.mayAsk) return false
            return (before.nouns.isNotEmpty() || before.tokens.any { it.word == "something" }) && pointsBack(before, before.plain(before.tokens.indices))
        }

        private fun asksWithin(message: Message, secret: SecretText.Secret): Boolean {
            if (!message.mayAsk || message.isUnwanted) return false
            val sentence = message.tokens[secret.value.first].sentence
            val first = message.tokens[secret.span.first].sentence
            // "Remember my PIN is 4821", but not "remember that Mum is vegan and text her the gate code 4821".
            val lead = (first..sentence).flatMap { message.sentences[it].orEmpty() }.filter { it <= secret.value.last }.takeLast(WINDOW)
            val clauses = clauses(message.plainFor(lead, secret))
            val ask = clauses.indexOfLast { target(it) != Target.OTHER }
            if (ask >= 0 && clauses.drop(ask).none { SENDS.containsMatchIn(it) }) return true
            // "My PIN is 4821, can you remember that?", up to the next statement.
            for (s in sentence..sentence + NEXT_SENTENCES) {
                val near = message.sentences[s].orEmpty().filter { it > secret.value.last - WINDOW && it < secret.value.last + WINDOW }
                val text = message.plainFor(near, secret)
                val after = clauses(text)
                val fact = if (s > sentence) after.indexOfFirst(KeepRequest::isFact) else -1
                if ((if (fact >= 0) after.take(fact) else after).any { target(it) == Target.SECRET }) return true
                if (fact >= 0) break
            }
            // "Remember this. My PIN is 4821." Not "My PIN is 7730. Remember it. My gate code is 4821."
            var intro = first - 1
            while (first - intro < MAX_LISTED && message.saysSecret(intro)) intro--
            if (message.saysSecret(intro - 1)) return false
            val previous = clauses(message.plainFor(message.sentences[intro].orEmpty().take(WINDOW), secret))
            return previous.isNotEmpty() && target(previous.first()) == Target.SECRET
        }

        private fun Message.saysSecret(sentence: Int) = sentences[sentence].orEmpty().take(WINDOW).any(::isSecret)

        /** The user's next message, [next], says "save that", or yes to an offer to save it. */
        private fun asksNext(at: Int, next: Int, secret: SecretText.Secret): Boolean {
            val message = messages[next]
            val reply = messages.subList(at + 1, next).lastOrNull()
            val namesIt = reply != null && (reply.nouns.any { means(it, secret) } || SecretText.mentions(reply.tokens, setOf(secret.text)).isNotEmpty())
            if (reply != null && wantsKept(chat[next].text, chat.subList(at + 1, next).last { !it.byUser }.text) == true) return true
            // "That" is Jandal's answer when the user also asked about something else.
            if (reply != null && !namesIt && asksOther(messages[at], secret)) return false
            val text = message.plainFor(message.tokens.indices.take(WINDOW), secret)
            if (reply != null && KeepRequest.accepts(text) && offers(reply, secret)) return true
            if (message.secrets.isNotEmpty() || (message.nouns.isNotEmpty() && message.nouns.none { means(it, secret) })) return false
            return message.mayAsk && pointsBack(message, text)
        }

        private fun offers(reply: Message, secret: SecretText.Secret): Boolean = reply.sentences.values
            .filter { sentence -> reply.tokens[sentence.last()].raw.endsWith("?") }
            .any { sentence -> clauses(reply.plainFor(sentence, secret)).any { KeepRequest.ofOffer(it) == Target.SECRET } }

        private fun asksOther(message: Message, secret: SecretText.Secret): Boolean =
            clauses(message.plainFor(message.tokens.indices.take(WINDOW), secret)).any { OTHER_QUESTION.containsMatchIn(it) && !POINTS.containsMatchIn(it) }

        /** A later message names it: "save the gate code". */
        private fun asksLater(at: Int, message: Message, secret: SecretText.Secret): Boolean = laterAsks.any { i ->
            i > at && messages[i].nouns.any { means(it, secret) } && pointsBack(messages[i], messages[i].plainFor(messages[i].tokens.indices.take(WINDOW), secret))
        }

        /** The message asks to keep something it only points at or names, and adds no fact first. */
        private fun pointsBack(message: Message, text: String): Boolean =
            !message.isUnwanted && clauses(text).takeWhile { !KeepRequest.isFact(it) }.any { target(it) == Target.SECRET }
    }

    private const val SHORT_ANSWER = 6
    private const val NEXT_SENTENCES = 3
    private const val MAX_LISTED = 10

    /** The most words read on each side of a secret, so that a long list of codes stays cheap. */
    private const val WINDOW = 80
    private val CONNECTORS = setOf("and", "but", "so")
    private val FILLERS = setOf("also", "quickly", "kindly", "maybe", "always", "number")

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val PART = Regex("(?<=[.,;!?])\\s+")
    private val ONE_REQUEST = Regex(" (?:or|(?:go|try) and) ")
    private val DONT_COMMA = Regex("\\b(don't|dont|do not),(?: \\p{L}+,)? ")
    private val NEW_REQUEST = Regex("(?<!\\b(?:don't|dont|do not)) (?=(?:please|(?:can|could|would|will) (?:you|u)) )")
    private val DONT_FORGET = Regex("\\b(?:don't|dont|do not|not|never|won't)(?: (?:you|ever|let|me|us|please|to|dare|go|and)){0,4} forget\\b")
    private val UNCLEAR = Regex("\\b(?:don't|dont|not|never|no need|(?<!\\bi )(?<!\\balways )forget)\\b")
    private val OPEN_QUESTION = Regex(
        "(?:(?:kia ora|morena|hi|hey|hello|g'day|so|and|now)(?: there)?,? )?(?:how (?:can|may|could) i (?:help|assist)(?: you)?(?: out)?|what (?:else )?can i (?:do for|help) you(?: with)?|" +
            "(?:is there )?anything else(?: i can (?:do for|help) you(?: with)?)?|what's on your mind|what's up|how are you(?: doing)?|how's it going)(?: today)?(?:, \\p{L}+)?",
        RegexOption.IGNORE_CASE,
    )
    private val ASKS_IF = Regex("^\\W*(?:(?:so|and|hey|jandal)\\W+)*(?:is|isn't|was|wasn't)\\b", RegexOption.IGNORE_CASE)
    private val OWNED_BY = setOf("my", "our", "the", "his", "her", "their")
    private val QUESTIONS = setOf("what's", "who's", "where's", "how's", "when's", "there's")
    private val NO_LETTER = Regex("[^\\p{L}']+")
    private val REPEATED = Regex("\\b(double|triple) (\\w{1,9})\\b")
    /** Numbers in a row. A comma joins only single digits: "6, 0, 5, 2", not "6052, 4386". */
    private val DIGIT_RUN = Regex("(?<![\\p{L}\\d.:/])(?:\\d(?:, ?\\d(?!\\d))++|\\d++(?:[ -]{1,3}\\d++)*+)(?![\\p{L}\\d])")
    private val WORD_END = Regex("[\\s,;\"()\\[\\]{}]+")
    private val NAME_END = Regex("(?<=\\p{L})[:=/]|[:=/](?=\\p{L})")
    private val LETTER_O = Regex("\\bo\\b")
    private val SPOKEN = Regex("\\b(?:${SecretText.NUMBER_WORDS.joinToString("|")})\\b(?:[ ,-]{1,3}(?:${SecretText.NUMBER_WORDS.joinToString("|")})\\b)*")

    /**
     * One word in small letters for how a password or a login is. A list and no endings, because "seaweed" and "vegetable" are passwords.
     * A word that can be either is not here.
     */
    private val DESCRIBES = Regex(
        "(?:terrible|horrible|unbelievable|memorable|unmemorable|guessable|unreadable|awful|useless|hopeless|ridiculous|dangerous|obvious|rubbish|gibberish|silly|dumb|weird|embarrassing|confusing|" +
            "locked|blocked|expired|disabled|compromised|hacked|leaked|reset|saved|shared|outdated|forgotten|taken|stolen|broken|stuck|everywhere|kinda)[.,!;:]*",
    )

    /** More such words, which [SecretText] never takes for a password. Not where it is: "my password is written on the fridge". */
    private val STATES = setOf(
        "wrong", "weak", "strong", "secure", "safe", "correct", "incorrect", "different", "gone", "lost", "missing", "old", "long", "short", "simple", "easy", "hard", "invalid", "fine", "good",
        "bad", "annoying", "complicated", "tricky", "stupid", "stronger", "weaker", "longer", "easier", "harder", "better", "worse", "simpler", "shorter",
    )
    private const val MAX_YES = 60
    private const val PLEASE = "(?:ok|okay|oh|please|thanks|thank you|cheers|jandal|mate|then|just|and|for me)"
    private const val KEEP = "(?:(?:can|could|would|will) you (?:please )?)?(?:keep|save|remember|store)(?: (?:it|that|this|them|both))?"
    private const val YES = "(?:yes|yeah|yep|yup|ya|aye|sure|please|definitely|absolutely|of course|go ahead|(?:please )?do(?: it| that| so)?)"

    /** A clear yes. "Sure, that's fine" and "yep, all good" ask for nothing. */
    private val KEEP_IT = Regex("(?:$PLEASE )*(?:$YES(?: $YES)*(?: $KEEP)?|$KEEP)(?: $PLEASE)*")
    private val LEAVE_IT = Regex("(?:$PLEASE )*(?:no|nope|nah|never mind|don't|dont|do not|leave it)(?: (?:$PLEASE|$KEEP|don't|need to|need|leave it))*")
    private val AROUND = SaveThat.GREETING + OWNED_BY + setOf(
        "and", "also", "so", "well", "um", "uh", "oh", "ok", "okay", "right", "thanks", "cheers", "btw", "fyi", "by", "way", "just", "you", "know", "letting",
        "number", "is", "are", "was", "now", "it's", "that's", "here's", "for", "to", "of", "as",
    )
    private val POINTS = Regex("\\b(?:that|this|it|these|those)\\b")
    private val OTHER_QUESTION = Regex("^(?:what|what's|whats|how|how's|when|when's|where|where's|who|who's|why|which|is|are|does|do|tell me)\\b")
    private val SENDS = Regex("^(?:(?:please|can|could|will|would|you|just)\\s+)*(?:text|send|tell|message|email|call|ring|give|share|forward|let(?!')|read)\\b")
    private val NOT_WANTED = Regex(
        "(?<!\\bi )\\b(?:don't|dont|do not|no need to|needn't|shouldn't)\\s+(?:you\\s+)?(?:(?:need|have) to\\s+|ever\\s+)?(?:remember|save|store|note|keep|memori[sz]e|write)\\s+(?:that|this|it|them)\\b",
    )
}

/** The chat summary's side of [UnaskedSecrets]. */
class UnaskedSecretsFilter @Inject constructor() : SummaryFilter {
    override fun keep(sentences: List<String>, messages: List<MessageEntity>): List<String> {
        val chat = messages.map { UnaskedSecrets.Said(it.role == "user", it.content) }
        return sentences.map { UnaskedSecrets.without(it, chat) }.filter { it.isNotBlank() }
    }
}
