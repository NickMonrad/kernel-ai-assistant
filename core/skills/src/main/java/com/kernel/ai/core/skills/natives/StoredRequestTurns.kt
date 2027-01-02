package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.usecase.RequestOnlyTurns
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentKind
import org.json.JSONObject
import javax.inject.Inject

/**
 * Finds request-only turns by what the chat stored about them (#2922): an action's tool call on the reply, or a message that the app
 * answered itself and so left out of the index. A turn without either is never one.
 *
 * Such a turn still counts as more than a request when any part of it may say something. In doubt it does, because a lost fact is
 * worse than a kept request.
 */
class StoredRequestTurns @Inject constructor() : RequestOnlyTurns {

    private val contracts = IntentContractRegistry()

    override fun find(messages: List<MessageEntity>): Set<String> =
        messages.indices.filter { messages[it].role == "user" && isOnlyRequest(messages, it) }.map { messages[it].id }.toSet()

    private fun callsFor(messages: List<MessageEntity>, at: Int): List<JSONObject> = messages.drop(at + 1).takeWhile { it.role != "user" }
        .mapNotNull { reply -> reply.toolCallJson?.let { runCatching { JSONObject(it) }.getOrNull() } }
        .filter { it.optString("skillName").isNotEmpty() }

    /** Something was done for the message at [at], other than keep a fact (#3422). It may say more than the request. */
    internal fun ranAction(messages: List<MessageEntity>, at: Int): Boolean {
        val intents = callsFor(messages, at).map(::intentOf)
        return if (intents.isEmpty()) messages[at].indexExcluded else intents.any { it !in SAVES && isAction(it) }
    }

    /** The same for one stored call. */
    fun isActionCall(skillName: String, requestJson: String): Boolean = intentOf(skillName, requestJson).let { it !in SAVES && isAction(it) }

    /** One stored call kept a fact. */
    fun isSaveCall(skillName: String, requestJson: String): Boolean = intentOf(skillName, requestJson) in SAVES

    private fun isOnlyRequest(messages: List<MessageEntity>, at: Int): Boolean {
        val calls = callsFor(messages, at)
        val intents = calls.map(::intentOf)
        if (intents.any { it in SAVES }) return false
        if (!intents.any(::isAction) && !(messages[at].indexExcluded && intents.isEmpty())) return false
        fun stored(kinds: Set<String>) = calls.filterIndexed { i, _ -> intents[i] in kinds }.map { it.optString("requestJson") }
        val text = messages[at].content.replace('\u2019', '\'')
        return text.length <= MAX_LENGTH && !saysMore(withoutBody(text, stored(SENDS)), letters(stored(LISTS).joinToString(" ")), calls.mapIndexed { i, call -> words("${intents[i]} ${call.optString("requestJson")}") })
    }

    private fun intentOf(call: JSONObject): String = intentOf(call.optString("skillName"), call.optString("requestJson"))

    private fun intentOf(skillName: String, requestJson: String): String {
        val skill = skillName.removePrefix("Recovered: ")
        if (skill != "run_intent") return skill
        return INTENT_NAME.find(requestJson)?.let { KernelAIToolSet.resolveRunIntentName(it.groupValues[1]) } ?: skill
    }

    /** A look-up is no action. An unknown name is not taken for an action. */
    private fun isAction(intent: String) =
        intent != "run_js" && contracts.kindOf(intent).let { it != null && it != IntentKind.INFO } && contracts.mutates(intent)

    /**
     * The words of a text or an email are told to someone else, and the contact is no fact. Each value of the calls is taken out
     * once, whole. When one is not in the text word for word, only the longest run of words that the calls hold is.
     */
    private fun withoutBody(text: String, sends: List<String>): String {
        if (sends.isEmpty()) return text
        val words = text.split(SPACE)
        val sent = sends.map(::sentValues)
        if (sent.any { it.keys.none { key -> key != "contact" } }) return withoutLongestRun(words, sends)
        // The longest first, so a name inside the message is not taken for the contact.
        val left = sent.flatMap { it.values }.distinct().sortedByDescending { it.length }.fold(words as List<String>?) { rest, value -> rest?.let { withoutValue(it, value) } }
        return left?.joinToString(" ") ?: withoutLongestRun(words, sends)
    }

    /** The contact and the words of a stored call, as letters. The model's calls are JSON, the router's are a printed map. */
    private fun sentValues(request: String): Map<String, String> {
        val values = if (JSON_START.containsMatchIn(request)) {
            val call = runCatching { JSONObject(request) }.getOrNull() ?: return emptyMap()
            val params = call.optJSONObject("parameters") ?: call
            SENT_KEYS.associateWith { params.optString(it) }
        } else {
            SENT_VALUE.findAll(request).associate { it.groupValues[1] to it.groupValues[2] }
        }
        return values.mapValues { letters(it.value) }.filterValues { it.isNotEmpty() }
    }

    /** [words] without the first run that is exactly [value], or null when there is none. */
    private fun withoutValue(words: List<String>, value: String): List<String>? {
        for (from in words.indices) {
            var run = ""
            for (to in from until words.size) {
                run += letters(words[to])
                if (run == value) return words.take(from) + words.drop(to + 1)
                if (!value.startsWith(run)) break
            }
        }
        return null
    }

    private fun withoutLongestRun(words: List<String>, sends: List<String>): String {
        val sent = letters(sends.joinToString(" "))
        var body = IntRange.EMPTY
        for (from in words.indices) {
            var run = ""
            for (to in from until words.size) {
                run += letters(words[to])
                if (run !in sent) break
                if (to - from > body.last - body.first) body = from..to
            }
        }
        return words.filterIndexed { i, _ -> i !in body }.joinToString(" ")
    }

    /** A second part is taken to say more, unless it is one of the [listed] items, a detail like "11 minutes", or one of several [calls] holds it. */
    private fun saysMore(text: String, listed: String, calls: List<Set<String>>): Boolean {
        val request = LEAD.replace(text.trim(), "")
        if (STATEMENT.containsMatchIn(request)) return true
        return LIST_NAME.replace(request, "").split(BREAK).filter { it.isNotBlank() }.drop(1).any { part ->
            PERSON.containsMatchIn(part) || (!DETAIL.containsMatchIn(part) && letters(part) !in listed && !(calls.size > 1 && isHeld(part, calls)))
        }
    }

    /** One call holds every word of [part] but the verb: "add milk to the list", and not "new job at the bakery". */
    private fun isHeld(part: String, calls: List<Set<String>>): Boolean {
        val named = words(LEAD.replace(part.trim(), "")).drop(1).filter { it.length > 2 && it !in SMALL_WORDS }
        return named.isNotEmpty() && calls.any { it.containsAll(named) }
    }

    private fun words(text: String) = text.lowercase().split(NOT_LETTER).filter { it.isNotEmpty() }.toSet()

    private fun letters(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    companion object {
        /**
         * What a reply without a call card stores about a text or an email (#2922), or null for any other intent. It has no result,
         * so the chat shows no card for it.
         */
        fun messageCall(intent: String, params: Map<String, String>): String? =
            if (intent in SENDS) JSONObject(mapOf("skillName" to intent, "requestJson" to params.toString())).toString() else null

        /** A save holds a fact, also when it failed. */
        private val SAVES = setOf("save_memory", "save_important_date")
        private val SENDS = setOf("send_sms", "send_email")
        private val SENT_KEYS = listOf("contact", "message", "subject", "body")
        private val SENT_VALUE = Regex("(?:^\\{|, )(contact|message|subject|body)=(.*?)(?=, \\w+=|\\}$)", RegexOption.DOT_MATCHES_ALL)
        private val JSON_START = Regex("^\\s*\\{\\s*\"")
        private val LISTS = setOf("add_to_list", "bulk_add_to_list")
        private val INTENT_NAME = Regex("intent_?name[\"']?\\s*[=:]\\s*[\"']?([A-Za-z_]+)", RegexOption.IGNORE_CASE)

        /** Longer messages are pasted text. */
        private const val MAX_LENGTH = 1_000
        private val SMALL_WORDS = setOf("the", "and", "for", "off", "please")
        private val NOT_LETTER = Regex("[^\\p{L}\\p{N}]+")
        private val SPACE = Regex("\\s+")
        private val BREAK = Regex("[.,;:!?]+(?:\\s+|$)|\\s+[\u2013\u2014-]\\s+")

        /** "Hey Jandal, can you ...", "I'd like a ...". */
        private val LEAD = Regex(
            "^(?:(?:hey|hi|jandal|ok|okay|please|yes|no|and|now|just|(?:can|could|would|will|may) (?:you|i|we)|" +
                "i(?:'d| would)? (?:want|need|like|love)(?= (?:an?|the|some|you|\\d)\\b))\\b[,.!]?\\s*)+",
            RegexOption.IGNORE_CASE,
        )

        private val LIST_NAME = Regex("\\s(?:to|on|onto|into|from|off) (?:my|the|our) .{0,30}\\blist\\b", RegexOption.IGNORE_CASE)

        /** Any sign of a statement: a subject, "call me Bex", a verb form that needs one, a reason, or a second phrase with no comma before it. */
        private val STATEMENT = Regex(
            "\\b(?:i|we|he|she|they|it's|that's|there's|is|are|was|were|am|has|had|who|because|cos|since|so|but)\\b|n't\\b|\\b(?:call|text) me\\b|" +
                // "Wake me at 6" and "a timer for me", but not "call centres make me anxious".
                "(?<!^\\p{L}{1,12} )(?<!\\b(?:for|to|with|wake|remind) )\\bme\\b|" +
                "\\b(?:that|as) (?:my|our|the)\\b|\\b(?:\\d+ ?(?:[ap]m)?|today|tomorrow|tonight|(?:the|my|our|an?|some) \\p{L}+) (?:my|our|his|her|the)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val PERSON = Regex("\\b(?:me|my|us|our|him|his|her|it|its|them|their)\\b", RegexOption.IGNORE_CASE)

        /** "..., 11 minutes", "..., please". */
        private val DETAIL = Regex("^\\s*(?:\\d\\S*(?:\\s+\\S+){0,2}\\s*$|(?:please|thanks?|jandal)\\b)", RegexOption.IGNORE_CASE)
    }
}
