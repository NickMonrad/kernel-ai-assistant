package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.usecase.SummaryFilter
import com.kernel.ai.core.skills.RouterClauses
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
        val messages = chat.map { said -> Message(said, secrets.map { it.text }.toSet()) }
        val asked = mutableSetOf<String>()
        val unasked = mutableSetOf<String>()
        for ((i, message) in messages.withIndex()) {
            if (!message.said.byUser) continue
            // "4821" on its own answers "What's the code?" after "save my gate code".
            val answers = if (isShortAnswer(messages, i)) SecretText.tokens("PIN " + message.said.text).let(SecretText::secrets).map { it.text } else emptyList()
            for (value in (message.secrets.map { it.text } + answers).toSet()) (if (isAsked(messages, i, value)) asked else unasked) += value
        }
        val held = secrets.filter { it.text !in asked }.map { it.span } + SecretText.mentions(tokens, unasked - asked)
        return if (held.isEmpty()) text else rest(tokens, held)
    }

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

    // Did the user ask?

    /** One message, with the secrets it names and the places where it says one of the values [looksFor] without a name. */
    private class Message(val said: Said, looksFor: Set<String>) {
        val tokens = if (said.byUser) SecretText.tokens(said.text) else emptyList()
        val nouns = SecretText.nouns(tokens)
        val secrets = SecretText.secrets(tokens).let { named ->
            named + SecretText.mentions(tokens, looksFor - named.map { it.text }.toSet()).map { SecretText.Secret(SecretText.textAt(tokens, it), it, it.first, it.last) }
        }
        val named = nouns.flatMap { it.range }.toSet() + secrets.flatMap { it.value }
        val sentences = tokens.indices.groupBy { tokens[it].sentence }
        val isUnwanted by lazy { NOT_WANTED.containsMatchIn(plain(this, tokens.indices)) }
    }

    /** The user asked to keep [value], said in message [at]: in that message, right after it, or later by its name ("save the gate code"). */
    private fun isAsked(messages: List<Message>, at: Int, value: String): Boolean {
        val message = messages[at]
        val secret = message.secrets.firstOrNull { it.text == value }
        if (secret != null && asksWithin(message, secret)) return true
        val names = message.nouns.map { it.key }
        val before = messages.take(at).lastOrNull { it.said.byUser }
        if (isShortAnswer(messages, at) && before != null) return true
        val after = messages.drop(at + 1).filter { it.said.byUser }
        after.firstOrNull()?.let { next ->
            val reply = messages.subList(at + 1, messages.indexOf(next)).lastOrNull { !it.said.byUser }?.said?.text
            val accepts = SaveRequest.isAsked(next.said.text, reply) && !SaveRequest.isAsked(next.said.text, null)
            if (accepts || (next.nouns.isEmpty() && next.secrets.isEmpty() && pointsBack(next))) return true
        }
        return after.any { later -> later.nouns.any { noun -> names.any { isSameName(it, noun.key) } } && later.secrets.isEmpty() && pointsBack(later) }
    }

    /** "The gate code" can be "the front gate code", or just "the code". */
    private fun isSameName(a: String, b: String): Boolean {
        val (one, two) = a.split(' ') to b.split(' ')
        return one.last() == two.last() && (one.size == 1 || two.size == 1 || one.dropLast(1).any { it in two })
    }

    /** The message only gives the value, after the user asked to keep something: "save my PIN", "What is it?", "4821". */
    private fun isShortAnswer(messages: List<Message>, at: Int): Boolean {
        val before = messages.take(at).lastOrNull { it.said.byUser } ?: return false
        if (messages[at].tokens.size > SHORT_ANSWER || before.secrets.isNotEmpty()) return false
        val asksForMore = before.nouns.isNotEmpty() || before.tokens.any { it.word == "something" }
        return asksForMore && pointsBack(before)
    }

    private fun asksWithin(message: Message, secret: SecretText.Secret): Boolean {
        val tokens = message.tokens
        val sentence = tokens[secret.value.first].sentence
        val first = tokens[secret.span.first].sentence
        if (message.isUnwanted) return false
        // "Remember my PIN is 4821", but not "remember that Mum is vegan and text her the gate code 4821".
        val whole = (first..sentence).flatMap { message.sentences[it].orEmpty() }
        val lead = whole.filter { it <= secret.value.last }
        val pieces = plain(message, lead).split(PIECE).filter { it.isNotBlank() }
        val ask = pieces.indices.lastOrNull { SaveRequest.isAsked(pieces[it], null) } ?: -1
        // "Save the photo" does not ask for the code after it.
        if (ask >= 0 && !(SAVES.containsMatchIn(pieces[ask]) && !POINTS.containsMatchIn(pieces[ask])) && pieces.drop(ask).none { SENDS.containsMatchIn(it) }) {
            if (KEEPS.containsMatchIn(pieces[ask])) return true
            // "Put my PIN 4821 in the text to Mum" keeps nothing.
            if (plain(message, whole).split(PIECE).any(SaveRequest::isSaveThat)) return true
        }
        // "My PIN is 4821, can you remember that?", up to the next statement.
        for (s in sentence..sentence + NEXT_SENTENCES) {
            val rest = message.sentences[s].orEmpty().filter { it > secret.span.last }
            val text = plain(message, rest)
            val pieces = " $text".split(PIECE)
            if ((if (s > sentence) pieces.takeWhile { !isFact(it) } else pieces).any { SaveRequest.isSaveThat(it) || ONLY_REMEMBER.matches(it) }) return true
            if (pieces.any(::isFact) && s > sentence) break
        }
        // "Remember this. My PIN is 4821."
        val previous = plain(message, message.sentences[first - 1].orEmpty())
        return previous.split(PIECE).any(SaveRequest::isSaveThat)
    }

    /** The message asks to keep something it only points at or names, and adds no fact first. */
    private fun pointsBack(message: Message): Boolean {
        return !message.isUnwanted && plain(message, message.tokens.indices).split(PIECE).takeWhile { !isFact(it) }.any(SaveRequest::isSaveThat)
    }

    /** A fact of its own, which a later "remember that" is about. "It's important" is still about the code. */
    private fun isFact(piece: String): Boolean {
        if (SaveThat.statement(piece) != null) return true
        if (ABOUT_IT.containsMatchIn(piece)) return false
        val words = SavedMemoryText.words(piece).map { it.norm }
        // "She likes olives", "Mum likes olives".
        return RouterClauses.isStatement(piece.trim()) || (words.firstOrNull() in SUBJECTS && words.size > 2) || (words.size > 2 && SavedMemoryText.looksLikeVerb(words[1]))
    }

    /** The words at [at], with "that" for the secret and for its name, so that "store my gate code 4821" reads as "store that". */
    private fun plain(message: Message, at: Iterable<Int>): String {
        val out = StringBuilder()
        var wasNamed = false
        for (i in at) {
            val token = message.tokens[i]
            val isNamed = i in message.named || token.word == "something"
            if (token.word !in FILLERS && !(isNamed && wasNamed)) {
                if (out.isNotEmpty()) out.append(' ')
                out.append(if (isNamed) "that" else token.word)
            }
            if (token.breaks) out.append(token.raw.last { !it.isLetterOrDigit() && it != '"' && it != '\'' && it != ')' })
            wasNamed = isNamed && !token.breaks
        }
        return ASKS_TOO.replace(out, "please remember")
    }

    private const val SHORT_ANSWER = 6
    private const val NEXT_SENTENCES = 3
    private val SUBJECTS = setOf("he", "she", "they", "we", "my", "our", "his", "her", "their")
    private val CONNECTORS = setOf("and", "but", "so")
    private val FILLERS = setOf("also", "quickly", "kindly", "maybe", "always", "number")

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val PIECE = Regex("[,.;!?:]+\\s*|\\s+(?:and|but|so|then|because|cos|since)\\s+")
    private val ASKS_TOO = Regex(
        "\\b(?:(?:don't|dont) let me forget|help me (?:to )?remember|keep (?:a )?(?:record|track|note) of|h(?:ang|old) on ?to|(?:make|be) sure (?:you|to) remember|jot down|note to self)\\b",
    )
    private val ONLY_REMEMBER = Regex("\\s*(?:please )?(?:remember|memori[sz]e|(?:don't|dont) forget)(?: please)?\\s*")
    private val ABOUT_IT = Regex("^\\s*(?:it|that|this)\\b")
    private val KEEPS = Regex("\\b(?:remember|save|store|note|memori[sz]e|forget|write down)\\b")
    private val SAVES = Regex("\\b(?:save|store)\\b")
    private val POINTS = Regex("\\b(?:that|this|it|these|those)\\b")
    private val SENDS = Regex("^(?:(?:please|can|could|will|would|you|just)\\s+)*(?:text|send|tell|message|email|call|ring|give|share|forward|let|read)\\b")
    private val NOT_WANTED = Regex(
        "(?<!\\bi )\\b(?:don't|dont|do not|no need to|needn't|shouldn't)\\s+(?:you\\s+)?(?:(?:need|have) to\\s+|ever\\s+)?(?:remember|save|store|note|keep|memori[sz]e|write)\\b",
    )
}

/** The chat summary's side of [UnaskedSecrets]. */
class UnaskedSecretsFilter @Inject constructor() : SummaryFilter {
    override fun keep(sentences: List<String>, messages: List<MessageEntity>): List<String> {
        val chat = messages.map { UnaskedSecrets.Said(it.role == "user", it.content) }
        return sentences.map { UnaskedSecrets.without(it, chat) }.filter { it.isNotBlank() }
    }
}
