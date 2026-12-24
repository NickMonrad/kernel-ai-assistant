package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.usecase.SummarySource
import com.kernel.ai.core.memory.usecase.SummarySource.Statement
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.RememberTurn
import com.kernel.ai.core.skills.RouterClauses
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentKind
import org.json.JSONObject
import javax.inject.Inject

/**
 * Takes the requests to Jandal out of what a chat summary is written from (#2922): "text Sam I'm late" is no fact about the user.
 *
 * What the chat stored about the turn decides first: an action's tool call on the reply, or a message that the app answered itself
 * and so left out of the index. A turn without either is judged by a short rule on its words, and stays whole when that is in doubt.
 *
 * Only the request goes. The rest stays, because a lost fact is worse than a kept request. When the rest says "she" or "it", the
 * request goes along as the explanation: "Add my sister to the list, she's vegan".
 */
class RequestTurns @Inject constructor() : SummarySource {

    private val contracts = IntentContractRegistry()

    override fun statements(messages: List<MessageEntity>): List<Statement> =
        messages.indices.filter { messages[it].role == "user" }.mapNotNull { at -> read(messages[at].content, wentAs(messages, at)) }

    private fun wentAs(messages: List<MessageEntity>, at: Int): Went {
        val calls = messages.drop(at + 1).takeWhile { it.role != "user" }
            .mapNotNull { reply -> reply.toolCallJson?.let { runCatching { JSONObject(it) }.getOrNull() } }.filter { it.optString("skillName").isNotEmpty() }
        val intents = calls.map(::intentOf)
        return Went(
            acted = intents.any(::isAction) || (messages[at].indexExcluded && intents.isEmpty()),
            dictated = letters(calls.filterIndexed { i, _ -> intents[i] in DICTATED }.joinToString(" ") { it.optString("requestJson") }),
        )
    }

    private fun intentOf(call: JSONObject): String {
        val skill = call.optString("skillName").removePrefix("Recovered: ")
        if (skill != "run_intent") return skill
        return INTENT_NAME.find(call.optString("requestJson"))?.let { KernelAIToolSet.resolveRunIntentName(it.groupValues[1]) } ?: skill
    }

    /** A look-up is no action, and a save holds a fact. An unknown name is not taken for an action. */
    private fun isAction(intent: String) = intent !in NOT_ACTIONS && contracts.kindOf(intent).let { it != null && it != IntentKind.INFO } && contracts.mutates(intent)

    /** How the chat handled a message. [dictated]: the words that went into a text, an email or a note. */
    private class Went(val acted: Boolean, val dictated: String)

    companion object {
        private val NOT_ACTIONS = setOf("save_memory", "save_important_date", "run_js")
        private val DICTATED = setOf("send_sms", "send_email", "create_note")
        private val INTENT_NAME = Regex("intent_?name[\"']?\\s*[=:]\\s*[\"']?([A-Za-z_]+)", RegexOption.IGNORE_CASE)

        /** Longer messages are pasted text. They are not taken apart. */
        private const val MAX_LENGTH = 1_000

        /**
         * [text] is certainly no request to save: it asks to forget something, or for one of a few actions that never mean "save", and says
         * nothing else. "Set my home town to Bluff" and "add that I'm a welder" are not in it.
         */
        fun isOnlyRequest(text: String): Boolean =
            !KEEPS.containsMatchIn(text) && read(text, Went(acted = false, dictated = "")) == null &&
                (ForgetWording.read(text) != null || NEVER_SAVES.containsMatchIn(LEADS.replace(text.trim(), "")))

        // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
        private val KEEPS = Regex(
            "\\b(?:sav(?:e|ed|ing)|stor(?:e|ed|ing)|remember|memor\\p{L}*|notes?|noted|profile|keep|kept|record|log|file|mind|brain|yourself|about me|know|learn|down|(?:don't|dont|do not|never) forget)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val NEVER_SAVES = Regex("^(?:text|message|email|remind|wake|play|cancel|turn (?:on|off|up|down)|set (?:an?|the|my) (?:alarm|timer|reminder))\\b", RegexOption.IGNORE_CASE)
        private const val SUBJECT = "i|we|he|she|they|it|my|our|his|her|their"
        private const val SHORT = "i'm|i've|i'll|we're|we've|he's|she's|they're|it's|i am|we are|he is|she is|they are|it is|i have|he has|she has"
        private val BREAK = Regex(
            "[,;:]\\s*|\\s+[\u2013\u2014-]\\s+|\\s+(?:and|but|so|then|please|because|cos|cause|since)\\s+|\\s+(?:that|as)\\s+(?=(?:$SUBJECT|$SHORT)\\s)|" +
                // Speech has no commas: "add my sister to the list she's vegan". Not "when she's home".
                "(?<!\\b(?:when|if|that|before|after|until|where|while|what|who|how|as|than|can|could|may|should|do|did))\\s+(?=(?:$SHORT)\\s)|" +
                "(?<=\\d|\\d ?[ap]m|\\btomorrow|\\btonight|\\blist)\\s+(?=(?:$SUBJECT)\\s)",
            RegexOption.IGNORE_CASE,
        )
        private val LEADS = Regex(
            "^(?:(?:and|but|please|just|now|also|so|then|ok|okay|hey|hi|jandal|actually|no|yes|yeah|oh|wait|never mind|don't|dont|do not|" +
                "(?:can|could|would|will) you|i (?:want|need|would like) you to|i'd like you to),?\\s+)+",
            RegexOption.IGNORE_CASE,
        )
        private const val SEND = "text|message|email|send|tell|ask"

        /** An action on something: "lock the door", "text Sam". Not "text messages annoy me", "start work at 6" or "call me Nick". */
        private val ACTION = Regex(
            "^(?i:(?!(?:tell|ask|call) (?:me|us)\\b)(?:$SEND|call|ring|set|cancel|stop|delete|remove|clear|add|put|create|start|book|schedule|" +
                "remind|play|turn|switch|open|close|wake|lock|unlock|order|buy|pay))\\s+" +
                "(?:(?i:the|an?|my|me|us|our|it|them|that|this|these|those|all|him|her|some|on|off|up|down)\\b|\\p{Lu})",
        )
        private val SENDS = Regex("^(?:(?:text|message|email|tell|ask)\\b(?! (?:it|this|that|them|these|those) to\\b)|send\\b.*\\b(?:text|message|email|saying)\\b)", RegexOption.IGNORE_CASE)

        /** Beside a text to Mum, "she turns 70" is about Mum and not to her. */
        private val ABOUT_OTHERS = Regex("^(?:he|she|they|he's|she's|they're)\\s", RegexOption.IGNORE_CASE)
        private val ABOUT_USER = Regex("^(?:i|we|i'm|i've|we're|we've)\\s", RegexOption.IGNORE_CASE)

        private val ME = Regex("\\b(?:me|my|us|our)\\b", RegexOption.IGNORE_CASE)

        /** The start of a command, whatever its verb. Only read this way when the app did act. */
        private val IMPERATIVE = Regex("^(?!(?:$SUBJECT|the|an?|this|that|in|on|at|for|from|with)\\b)\\p{L}+ (?:to|that|the|my|me|everyone|it|\\p{L}+'s)\\b", RegexOption.IGNORE_CASE)

        /** Words that say something: they have a subject of their own, or a verb that needs one. */
        private val SAYS = Regex(
            "^(?:$SUBJECT|$SHORT|i'd|we'll|he'll|she'll|they'll|im|ive|there's|there is|of my|of our)\\s+\\S|" +
                "\\S\\s*(?:'s|\\b(?:is|are|was|were|am|has|have|had|can't|won't|isn't|doesn't|don't|didn't|loves?|likes?|hates?|lives?|works?|turns?|starts?|needs?|gets?|got))\\s+\\S",
            RegexOption.IGNORE_CASE,
        )

        /** A request with a subject. Only read this way when the app did act: "I need the lights on", "can I have a timer". */
        private val WANTS = Regex("^(?:(?:can|could|may|would|will) |(?:i|we)(?:'d| would)? (?:want|need|like|love)\\b|(?:i|we) (?:said|meant?|asked)\\b|(?:my|the) .{1,30} needs? to go\\b)|\\?$", RegexOption.IGNORE_CASE)

        /** The router can take these for a command, but they say something: "call me Nicko", "play rehearsals start in May". */
        private val NO_COMMAND = Regex(
            "^call me (?!(?:an?|the|back|later|at|when|if|in|on|tomorrow|tonight|now)\\b)\\p{L}|^(?!(?:$SEND)\\s)\\p{L}+ \\p{L}+ (?:is|are|was|were|starts?|ends?|runs?)\\s",
            RegexOption.IGNORE_CASE,
        )
        private val POINTS = Regex("\\b(?:he|she|they|it|him|her|his|their|them|there|that)\\b", RegexOption.IGNORE_CASE)

        private fun letters(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

        /** What [message] says beside its request. All of it when it holds no request; null when nothing is left. */
        private fun read(message: String, went: Went): Statement? {
            val text = message.replace('\u2019', '\'').trim()
            if (text.length > MAX_LENGTH) return Statement(message)
            val sentences = RememberTurn.sentences(text).map { it.text }
            val forgets = sentences.map { ForgetWording.read(it) != null }
            val back = sentences.indexOfLast(::takesBack)
            val parts = sentences.map(::parts)
            val asks = parts.map { sentence -> sentence.any(::isRequest) }
            if (!went.acted && forgets.none { it } && asks.none { it } && back <= 0) return Statement(message)
            // The app acted, and no words say on what: each part that says nothing is taken for the request.
            val isUnclear = went.acted && asks.none { it } && forgets.none { it }
            val said = mutableListOf<String>()
            val asked = mutableListOf<String>()
            for ((i, sentence) in sentences.withIndex()) {
                when {
                    forgets[i] -> said += besideForget(sentence)
                    takesBack(sentence) || (i < back && RouterClauses.isExplicitSave(LEADS.replace(sentence, ""))) -> Unit
                    isUnclear || asks[i] -> split(parts[i], isUnclear, went, said, asked)
                    went.dictated.isNotEmpty() && letters(sentence) in went.dictated && !ABOUT_OTHERS.containsMatchIn(sentence) -> asked += sentence
                    else -> said += sentence
                }
            }
            if (said.isEmpty()) return null
            val rest = said.joinToString(" ")
            return Statement(rest, if (POINTS.containsMatchIn(rest)) asked.joinToString(", ") else "")
        }

        /** "Forget my old address, I live in Bluff now". What was forgotten never goes along, so a rest that points to it is dropped. */
        private fun besideForget(sentence: String): List<String> {
            val parts = sentence.split(Regex("[,;]\\s*"))
            if (LEADS.replace(parts[0], "").count { it == ' ' } < 2 || ForgetWording.read(parts[0]) == null) return emptyList()
            return parts.drop(1).filter { ABOUT_USER.containsMatchIn(it) && !POINTS.containsMatchIn(it) && ForgetWording.read(it) == null && !takesBack(it) }
        }

        /** Sorts the parts of a sentence that asks. */
        private fun split(parts: List<String>, isUnclear: Boolean, went: Went, said: MutableList<String>, asked: MutableList<String>) {
            var sends = false
            val rest = mutableListOf<String>()
            for ((i, part) in parts.withIndex()) {
                val bare = LEADS.replace(part, "")
                val asks = isRequest(part) || (isUnclear && !NO_COMMAND.containsMatchIn(part) && (WANTS.containsMatchIn(part) || (i == 0 && IMPERATIVE.containsMatchIn(bare))))
                val isDictated = !ABOUT_OTHERS.containsMatchIn(part) && (if (went.dictated.isEmpty()) sends else letters(part) in went.dictated)
                val says = KeepRequest.find(part) != null || NO_COMMAND.containsMatchIn(part) || SAYS.containsMatchIn(part) ||
                    // In doubt a longer rest is kept: "neither of them eats cheese". If the app acted, only one about the user: "Dad raised me on it".
                    (part.count { it == ' ' } >= 3 && (!went.acted || (i > 0 && ME.containsMatchIn(part))))
                if (says && !asks && !isDictated) rest += part else asked += part
                sends = sends || (asks && SENDS.containsMatchIn(bare))
            }
            if (rest.isNotEmpty()) said += rest.joinToString(", ")
        }

        private fun isRequest(part: String): Boolean {
            val bare = LEADS.replace(part, "")
            // "Put it in your memory" asks to keep a fact. "Text Mum don't forget the milk" does not.
            return ACTION.containsMatchIn(bare) && !NO_COMMAND.containsMatchIn(bare) && (SENDS.containsMatchIn(bare) || KeepRequest.find(part) == null)
        }

        private fun parts(sentence: String): List<String> = sentence.split(BREAK).map { it.trim() }.filter { it.isNotEmpty() }

        private fun takesBack(sentence: String) =
            RememberTurn.commandTakeBack(sentence) != null || RememberTurn.takeBack(sentence) != null || RememberTurn.isBareDont(sentence)
    }
}
