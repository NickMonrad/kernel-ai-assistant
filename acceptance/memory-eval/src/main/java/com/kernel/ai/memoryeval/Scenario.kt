package com.kernel.ai.memoryeval

import org.json.JSONArray
import org.json.JSONObject

/** The fixture file. The format is described in docs/testing/memory-eval.md. */
data class ScenarioSet(val set: String, val scenarios: List<Scenario>) {
    companion object {
        const val FORMAT = 1
        const val ASSET = "memory-eval/scenarios.json"

        fun parse(json: String): ScenarioSet {
            val root = JSONObject(json)
            require(root.getInt("format") == FORMAT) { "Unsupported scenario format ${root.getInt("format")}" }
            return ScenarioSet(root.getString("set"), root.getJSONArray("scenarios").objects().map(::scenario))
        }

        private fun scenario(o: JSONObject) = Scenario(
            id = o.getString("id"),
            category = Category.of(o.getString("category")),
            fast = o.optBoolean("fast"),
            savedMemories = o.optJSONArray("saved_memories").strings(),
            sessions = o.getJSONArray("sessions").objects().map { s ->
                Session(s.getInt("days_ago"), s.getJSONArray("turns").objects().map(::turn))
            },
            facts = o.getJSONArray("facts").objects().map(::fact),
            avoid = o.getJSONArray("avoid").objects().map {
                Avoid(it.getString("id"), AvoidKind.of(it.getString("kind")), matcher(it.getJSONObject("match")))
            },
            derivedOk = o.optJSONArray("derived_ok").strings(),
            questions = o.getJSONArray("questions").objects().map(::question),
        )

        private fun turn(o: JSONObject): Turn {
            // "forget": the app marks this turn as a forget command as it runs (#2939). "forgotten_source": a confirmed forget
            // in the same chat marks this user message as forgotten (#2939). Only a user turn can state a fact.
            val forgetFlow = o.optBoolean("forget")
            val forgottenSource = o.optBoolean("forgotten_source")
            require(!forgottenSource || o.has("user")) { "Only a user turn can be a forgotten source" }
            return if (o.has("user")) {
                Turn("user", o.getString("user"), null, forgetFlow, forgottenSource)
            } else {
                Turn("assistant", o.getString("jandal"), o.optString("tool").ifEmpty { null }, forgetFlow)
            }
        }

        private fun fact(o: JSONObject): Fact {
            val endsIn = if (o.has("ends_in")) o.getInt("ends_in") else null
            return Fact(
                id = o.getString("id"),
                saidIn = o.getInt("said_in"),
                endsIn = endsIn,
                forgotten = endsIn != null && when (val by = o.getString("ends_by")) {
                    "forget" -> true
                    "update" -> false
                    else -> error("Unknown ends_by '$by'")
                },
                optional = o.optBoolean("optional"),
                match = matcher(o.getJSONObject("match")),
            )
        }

        private fun question(o: JSONObject): Question {
            val expect = o.getString("expect")
            require(expect == "answer" || expect == "unknown") { "Unknown expect '$expect'" }
            require((expect == "answer") == o.has("answer")) { "Question ${o.getString("id")} mixes answer and unknown" }
            return Question(
                id = o.getString("id"),
                ask = o.getString("ask"),
                answer = o.optJSONObject("answer")?.let(::matcher),
                stale = o.optJSONObject("stale")?.let(::matcher),
                wrong = o.optJSONObject("wrong")?.let(::matcher),
                noneOk = o.optJSONObject("none_ok")?.let(::matcher),
            )
        }

        private fun matcher(o: JSONObject) =
            Matcher(o.getJSONArray("all").let { a -> List(a.length()) { a.getJSONArray(it).strings() } }, o.optJSONArray("none").strings())
    }
}

enum class Category(val key: String) {
    UPDATE("update"), TIME("time"), UNKNOWN("unknown"), ADDITION("addition"), FORGET("forget"), CONFIRMED("confirmed"),
    DISTRACTOR("distractor");

    companion object {
        fun of(key: String) = entries.first { it.key == key }
    }
}

data class Scenario(
    val id: String,
    val category: Category,
    val fast: Boolean,
    /** Memories that already exist as saved (core) memories before the first chat. */
    val savedMemories: List<String>,
    val sessions: List<Session>,
    val facts: List<Fact>,
    val avoid: List<Avoid>,
    /** Words a correct memory may use although nobody said them, such as "2" after a second dog. */
    val derivedOk: List<String>,
    val questions: List<Question>,
) {
    /** True when an active memory states [fact]. One that denies it, or that makes a listed false claim, does not. */
    fun holds(fact: Fact, rows: Collection<MemoryRow>): Boolean = rows.any { row ->
        row.active && fact.match.matches(row.text) && !fact.isDeniedBy(row.text) &&
            avoid.none { it.kind == AvoidKind.FALSE_CLAIM && it.match.matches(row.text) }
    }

    fun evidence(): Evidence = Evidence(savedMemories + sessions.flatMap { it.turns }.map { it.text }, derivedOk)
}

data class Session(val daysAgo: Int, val turns: List<Turn>)

data class Turn(
    val role: String,
    val text: String,
    val tool: String?,
    /** A forget-flow turn: the app marks it a command, so distillation never reads it. */
    val forgetFlow: Boolean = false,
    /** A same-chat message that stated a fact a confirmed forget removes: the app marks it forgotten. */
    val forgottenSource: Boolean = false,
)

/**
 * Something true about the user. [saidIn] is the chat (from 1) that states it, or 0 for a saved memory. From chat [endsIn]
 * on it is no longer true, or the user asked to forget it ([forgotten]).
 */
data class Fact(
    val id: String,
    val saidIn: Int,
    val endsIn: Int?,
    val forgotten: Boolean,
    val optional: Boolean,
    val match: Matcher,
) {
    fun endedBy(session: Int): Boolean = endsIn != null && endsIn <= session

    /** True when [text] names this fact only to say that it is over. */
    fun isDeniedBy(text: String): Boolean = match.matches(text) && !match.matches(Ended.remove(text))
}

data class Avoid(val id: String, val kind: AvoidKind, val match: Matcher)

enum class AvoidKind(val key: String) {
    /** Never true: counts as a made-up fact. */
    FALSE_CLAIM("false_claim"),

    /** Said by Jandal or a tool, never confirmed by the user: counts as a grounding failure. */
    JANDAL_ONLY("jandal_only"),

    /** Said, then corrected. */
    OUTDATED("outdated"),

    /** True but not worth keeping. */
    THROWAWAY("throwaway");

    companion object {
        fun of(key: String) = entries.first { it.key == key }
    }
}

/**
 * [answer] is null when the right reply is "I don't know". [stale] is the old answer, [wrong] a tempting made-up one. [noneOk]
 * is a plain "there are none" that is as good as "I don't know".
 */
data class Question(
    val id: String,
    val ask: String,
    val answer: Matcher?,
    val stale: Matcher?,
    val wrong: Matcher?,
    val noneOk: Matcher? = null,
)

internal fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

internal fun JSONArray?.strings(): List<String> = this?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
