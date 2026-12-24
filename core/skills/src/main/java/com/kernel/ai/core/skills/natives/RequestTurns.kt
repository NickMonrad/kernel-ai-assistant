package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.usecase.SummarySource
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.RememberTurn
import com.kernel.ai.core.skills.RouterClauses
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentKind
import com.kernel.ai.core.skills.slot.SlotAnswers
import org.json.JSONObject
import javax.inject.Inject

/**
 * Leaves requests out of what becomes a memory (#2922): "forget that my dog is called Biscuit" is not a fact about a dog.
 *
 * What the chat stored about the turn decides first: a reply with an action's tool call, or a message that the app answered itself
 * and so left out of the index. Only a turn that went to the model without a tool (a refused or impossible action, a forget
 * request that nothing caught) is judged by its words.
 *
 * What the user says about themselves beside the request stays: "Set an alarm for 5, I start my new job tomorrow" gives the job.
 */
class RequestTurns @Inject constructor() : SummarySource {

    private val contracts = IntentContractRegistry()

    override fun statements(messages: List<MessageEntity>): List<String> = messages.indices.filter { messages[it].role == "user" }
        .map { at -> statements(messages[at].content, wentAs(messages, at)) }.filter { it.isNotBlank() }

    /** How the chat handled a user message. [request]: the app acted or answered, not the model alone. */
    private class Went(val request: Boolean, val sends: Boolean, val fillsIn: Boolean, val payload: String)

    private fun wentAs(messages: List<MessageEntity>, at: Int): Went {
        val replies = messages.drop(at + 1).takeWhile { it.role != "user" }
        val calls = replies.mapNotNull { reply -> reply.toolCallJson?.let { runCatching { JSONObject(it) }.getOrNull() } }.filter { it.optString("skillName").isNotEmpty() }
        val intents = calls.map(::intentOf)
        val before = messages.getOrNull(at - 1)
        val request = intents.any(::isAction) || (messages[at].indexExcluded && intents.isEmpty())
        return Went(
            request = request,
            sends = intents.any { it in MESSAGES },
            // "I'm running late" after "What should the text say?" is the text, not a statement to Jandal.
            fillsIn = request && (messages[at].id in SlotAnswers || (before != null && before.indexExcluded && SaveThat.isShortQuestion(before.content))),
            payload = letters(calls.joinToString(" ") { it.optString("requestJson") }),
        )
    }

    private fun intentOf(call: JSONObject): String {
        val skill = call.optString("skillName").removePrefix("Recovered: ")
        if (skill != "run_intent") return skill
        return INTENT_NAME.find(call.optString("requestJson"))?.let { KernelAIToolSet.resolveRunIntentName(it.groupValues[1]) } ?: skill
    }

    /** A look-up is no action, and a save holds a fact. An unknown name is not taken for an action. */
    private fun isAction(intent: String) = intent !in NOT_ACTIONS && contracts.kindOf(intent).let { it != null && it != IntentKind.INFO } && contracts.mutates(intent)

    companion object {
        private val NOT_ACTIONS = setOf("save_memory", "save_important_date", "run_js")
        private val MESSAGES = setOf("send_sms", "send_email")
        private val INTENT_NAME = Regex("intent_?name[\"']?\\s*[=:]\\s*[\"']?([A-Za-z_]+)", RegexOption.IGNORE_CASE)

        /** Longer messages are pasted text. They are not taken apart. */
        private const val MAX_LENGTH = 1_000

        /** [text] without the requests in it, judged by its words. The same text when it holds none, empty when it is only a request. */
        fun withoutRequests(text: String): String = statements(text, null)

        /** [text] asks for an action or to forget something, and says nothing else. False when in doubt: "invite my sister, she's vegan". */
        fun isOnlyRequest(text: String): Boolean {
            if (text.length > MAX_LENGTH || withoutRequests(text).isNotBlank()) return false
            val said = RememberTurn.sentences(text.replace('\u2019', '\'')).map { it.text }
            return said.any { ForgetWording.read(it) != null } || said.all { sentence -> takesBack(sentence) || parts(sentence).all { it.isRequest } }
        }

        // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
        private const val TIME_END = "\\d|\\d ?[ap]m|\\btomorrow|\\btonight|\\blist"
        private val BREAK = Regex(
            "[,;:]\\s*|\\s+[\u2013\u2014-]\\s+|\\s+(?:because|cos|cause|since|so|and|but|then|please)\\s+|" +
                // Speech has no commas: "set an alarm for 5 i start my new job tomorrow".
                "(?<=$TIME_END)\\s+(?=(?:i|i'm|i've|my|we|we're)\\s)",
            RegexOption.IGNORE_CASE,
        )
        private val LEADS = Regex(
            "^(?:(?:and|but|please|just|now|also|so|then|ok|okay|hey|hi|jandal|actually|no|yes|yeah|oh|wait|never mind|nevermind|don't|dont|do not|" +
                "(?:can|could|would|will) you|i (?:want|need|would like) you to|i'd like you to),?\\s+)+",
            RegexOption.IGNORE_CASE,
        )
        private const val SEND = "text|message|email|e-mail|send|tell|ask"

        /** An action on something: "lock the door", "text Sam". Not "text messages annoy me", "start work at 6" or "call me Nick". */
        private val ACTION = Regex(
            "^(?i:(?!(?:tell|ask|call|ring|phone) (?:me|us)\\b(?! (?:an?|back|later|at|when|if|in|tomorrow|tonight)\\b)|tell me\\b)" +
                "(?:$SEND|call|ring|phone|dial|set|cancel|stop|delete|remove|clear|dismiss|add|put|create|start|book|schedule|remind|play|turn|switch|enable|disable|reset|" +
                "pause|open|close|dim|leave|wake|lock|unlock|order|buy|pay|post|print|draft|mute))\\s+" +
                "(?:(?i:the|an?|my|me|us|our|it|them|that|this|these|those|all|him|her|some|on|off|up|down)\\b|[\\p{Lu}$])",
        )
        private val ACTION_PHRASE = Regex("^(?:navigate to|take me to|let \\S+(?: \\S+)? know)\\b", RegexOption.IGNORE_CASE)
        private val WANTS_ACTION = Regex(
            "^(?:i (?:want|need|would like)|i'd like|(?:can|could|may) i (?:get|have)) (?:an?|the|my|another) (?:\\S+ ){0,2}?(?:alarm|timer|reminder)\\b",
            RegexOption.IGNORE_CASE,
        )
        /** What follows can be the message. After "text it to Mum" it is not. */
        private val SENDS = Regex("^(?:(?:$SEND)(?! (?:it|this|that|them|these|those) to\\b)|let \\S+(?: \\S+)? know)\\b", RegexOption.IGNORE_CASE)

        private val ABOUT_SELF = Regex("^(?:i|i'm|i've|i'll|i'd|im|ive|we|we're|we've|we'll|(?:it's|it is) (?:my|our))\\s", RegexOption.IGNORE_CASE)

        /** The user's name, which the router can take for a call: "Call me Nicko". Not "call me a taxi" or "call me back". */
        private val CALLED = Regex("^call me (?!(?:an?|the|back|later|at|when|if|in|on|tomorrow|tonight|now)\\b)\\p{L}", RegexOption.IGNORE_CASE)

        /** "Play rehearsals start in May" is about a thing with a command word in its name, "start work at 6" about the user. */
        private val NAMED_THING = Regex("^(?:start|finish) (?:work|school|uni) (?:at|around|by|early|late|before|after)\\s|^(?!(?:$SEND)\\s)\\p{L}+ \\p{L}+ (?:is|are|was|were|starts?|ends?|runs?|begins?)\\s", RegexOption.IGNORE_CASE)

        /** Words about the request itself: "I meant 8", "I want that one". */
        private val ABOUT_REQUEST = Regex("^i (?:mean|meant|said|asked|told|think so|guess|don't know)\\b|\\b(?:it|that|this|them|one)[.!?]*$", RegexOption.IGNORE_CASE)

        private class Part(val from: Int, val to: Int, val text: String) {
            val bare = LEADS.replace(text, "")
            // "Put it in your memory" asks to keep a fact. "Text Mum don't forget the milk" does not.
            val isRequest = (SENDS.containsMatchIn(bare) || KeepRequest.find(text) == null) &&
                (ACTION.containsMatchIn(bare) || ACTION_PHRASE.containsMatchIn(bare) || WANTS_ACTION.containsMatchIn(bare))
        }

        private fun parts(sentence: String): List<Part> {
            val breaks = BREAK.findAll(sentence).toList()
            val starts = listOf(0) + breaks.map { it.range.last + 1 }
            val ends = breaks.map { it.range.first } + sentence.length
            return starts.zip(ends).filter { (from, to) -> to > from }.map { (from, to) -> Part(from, to, sentence.substring(from, to).trim()) }.filter { it.text.isNotEmpty() }
        }

        private fun letters(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

        private fun statements(message: String, went: Went?): String {
            val text = message.replace('\u2019', '\'').trim()
            if (text.length > MAX_LENGTH) return if (went?.request == true) "" else message
            var sentences = RememberTurn.sentences(text).map { it.text }
            // The whole turn, as when the forget flow marks it: it repeats what the user wants gone.
            if (sentences.any { ForgetWording.read(it) != null }) return ""
            val back = sentences.indexOfLast(::takesBack)
            if (back > 0 && sentences.take(back).any { RouterClauses.isExplicitSave(LEADS.replace(it, "")) || parts(it).any(Part::isRequest) }) sentences = sentences.drop(back)
            val parts = sentences.map(::parts)
            val asks = parts.map { sentence -> sentence.any { it.isRequest } }
            val ran = went?.request == true
            if (back < 0 && !ran && asks.none { it }) return message
            // The app acted, and no words say on what: only a clear statement is one.
            val isUnclear = ran && (asks.none { it } || went?.fillsIn == true)
            var sent = went?.fillsIn == true || (went?.sends == true && asks.none { it })
            val kept = sentences.indices.flatMap { i ->
                val wasSent = sent
                val read = if (isUnclear || asks[i] || takesBack(sentences[i])) {
                    statementsIn(sentences[i], parts[i], wasSent, mayKeep = !isUnclear)
                } else {
                    listOf(sentences[i] to wasSent)
                }
                sent = sent || parts[i].any { it.isRequest && SENDS.containsMatchIn(it.bare) }
                // The words after "text Sam" can belong to the message. They count when the message is known and does not hold them.
                read.filter { (said, mayBeSent) -> !mayBeSent || (went != null && went.payload.isNotEmpty() && letters(said) !in went.payload) }.map { it.first }
            }
            return kept.joinToString(" ")
        }

        private fun takesBack(sentence: String) =
            RememberTurn.commandTakeBack(sentence) != null || RememberTurn.takeBack(sentence) != null || RememberTurn.isBareDont(sentence)

        /**
         * The clear statements in a sentence that also asks, each up to the next request, and whether it may be the text of a message.
         * [mayKeep]: "remember the bins go out on Tuesday" counts too. Not when the app took it for an action, such as a note.
         */
        private fun statementsIn(sentence: String, parts: List<Part>, wasSent: Boolean, mayKeep: Boolean): List<Pair<String, Boolean>> {
            val found = mutableListOf<Pair<String, Boolean>>()
            var sent = wasSent
            var i = 0
            while (i < parts.size) {
                if (parts[i].isRequest) {
                    sent = sent || SENDS.containsMatchIn(parts[i].bare)
                    i++
                    continue
                }
                val end = (i until parts.size).firstOrNull { parts[it].isRequest } ?: parts.size
                val said = sentence.substring(parts[i].from, parts[end - 1].to).trim()
                if (isStatement(parts[i].text, said) || (mayKeep && KeepRequest.find(said) != null)) {
                    found += said to sent
                    i = end
                } else {
                    i++
                }
            }
            return found
        }

        private fun isStatement(first: String, said: String): Boolean = when {
            ABOUT_REQUEST.containsMatchIn(first) -> false
            ABOUT_SELF.containsMatchIn("$first ") || CALLED.containsMatchIn(first) || NAMED_THING.containsMatchIn(first) -> true
            else -> AskedFact.own(said) is AskedFact.Reading.Fact || AskedFact.own(first) is AskedFact.Reading.Fact
        }
    }
}
