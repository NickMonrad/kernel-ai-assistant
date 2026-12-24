package com.kernel.ai.core.skills

import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject

/** A call, a text or an email that Jandal really started (#3187). A text and an email only wait in their app until the user sends them. */
data class StartedContact(val intent: String, val contact: String, val atMillis: Long = System.currentTimeMillis()) {
    val isCall: Boolean get() = intent == "make_call"

    /** The dialler was opened for an emergency number or service. */
    val isEmergency: Boolean get() = isCall && EmergencyCall.target(contact) != null

    fun isJustNow(now: Long = System.currentTimeMillis()): Boolean = now - atMillis in 0..JUST_MILLIS

    private companion object {
        const val JUST_MILLIS = 15 * 60_000L
    }
}

/**
 * What was started since the last reply that the chat stored. [SkillOutcomeEvents.execute] is the one place every action runs, the
 * router's and the model's, so it notes it here. The chat keeps it with the reply, in the stored row too, so it outlives the app.
 */
object StartedContacts {
    private const val KEY = "startedContacts"
    private val INTENTS = setOf("make_call", "send_sms", "send_email")
    private val notStored = CopyOnWriteArrayList<StartedContact>()

    fun note(call: SkillCall, result: SkillResult) {
        if (result !is SkillResult.Success && result !is SkillResult.DirectReply) return
        val intent = call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) } ?: call.skillName
        if (intent in INTENTS) notStored += StartedContact(intent, call.arguments["contact"].orEmpty())
    }

    fun notStored(): List<StartedContact> = notStored.toList()

    /** [contacts] are stored with a reply now. */
    fun stored(contacts: List<StartedContact>) {
        notStored.removeAll(contacts)
    }

    /** [toolCallJson] of a stored reply, with [contacts]. The chat shows nothing of it. */
    fun marked(toolCallJson: String?, contacts: List<StartedContact>): String? = if (contacts.isEmpty()) toolCallJson else
        (toolCallJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject())
            .put(KEY, JSONArray(contacts.map { JSONObject().put("intent", it.intent).put("contact", it.contact).put("at", it.atMillis) })).toString()

    fun of(toolCallJson: String?): List<StartedContact> = runCatching {
        val all = JSONObject(toolCallJson.orEmpty()).getJSONArray(KEY)
        List(all.length()) { all.getJSONObject(it).run { StartedContact(getString("intent"), getString("contact"), getLong("at")) } }
    }.getOrDefault(emptyList())
}
