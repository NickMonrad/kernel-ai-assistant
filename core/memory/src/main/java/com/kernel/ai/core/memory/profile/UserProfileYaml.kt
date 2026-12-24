package com.kernel.ai.core.memory.profile

import org.json.JSONObject

/**
 * Structured representation of the user profile, derived from free-text.
 * Injected into the system prompt as compact YAML for token efficiency.
 */
data class UserProfileYaml(
    val name: String? = null,
    val role: String? = null,
    val location: String? = null,
    val environment: List<String> = emptyList(),
    val context: List<String> = emptyList(),
    val rules: List<String> = emptyList(),
    /** Miscellaneous profile facts not captured by other fields. */
    val facts: List<String> = emptyList(),
) {
    /** Render as compact YAML block for system prompt injection. */
    fun toYaml(): String = buildString {
        name?.let { appendLine("name: $it") }
        role?.let { appendLine("role: $it") }
        location?.let { appendLine("location: $it") }
        if (environment.isNotEmpty()) {
            appendLine("environment:")
            environment.forEach { appendLine("  - $it") }
        }
        if (facts.isNotEmpty()) {
            appendLine("facts:")
            facts.forEach { appendLine("  - $it") }
        }
        if (context.isNotEmpty()) {
            appendLine("context:")
            context.forEach { appendLine("  - $it") }
        }
        if (rules.isNotEmpty()) {
            appendLine("rules:")
            rules.forEach { appendLine("  - $it") }
        }
    }.trimEnd()

    fun isEmpty(): Boolean =
        name == null && role == null && location == null &&
            environment.isEmpty() && context.isEmpty() && rules.isEmpty() && facts.isEmpty()

    fun toJson(): String = buildString {
        append("{")
        val parts = mutableListOf<String>()
        name?.let { parts.add("\"name\":\"${it.escapeJson()}\"") }
        role?.let { parts.add("\"role\":\"${it.escapeJson()}\"") }
        location?.let { parts.add("\"location\":\"${it.escapeJson()}\"") }
        if (environment.isNotEmpty()) parts.add("\"environment\":[${environment.joinToString(",") { "\"${it.escapeJson()}\"" }}]")
        if (facts.isNotEmpty()) parts.add("\"facts\":[${facts.joinToString(",") { "\"${it.escapeJson()}\"" }}]")
        if (context.isNotEmpty()) parts.add("\"context\":[${context.joinToString(",") { "\"${it.escapeJson()}\"" }}]")
        if (rules.isNotEmpty()) parts.add("\"rules\":[${rules.joinToString(",") { "\"${it.escapeJson()}\"" }}]")
        append(parts.joinToString(","))
        append("}")
    }

    companion object {
        /** What the model writes for a field it has no value for. */
        private val NO_VALUE = setOf("", "null", "unknown", "n/a", "none")

        /**
         * Reads the model's JSON, or a stored structure. A null or a word for "no value" is no value (#3159). Not `optString`
         * or `getString`: on Android they give the text "null" for a JSON null.
         */
        fun fromJson(text: String): UserProfileYaml? = runCatching {
            val obj = JSONObject(text)
            UserProfileYaml(
                name = obj.text("name"),
                role = obj.text("role"),
                location = obj.text("location"),
                environment = obj.texts("environment"),
                context = obj.texts("context"),
                rules = obj.texts("rules"),
                facts = obj.texts("facts"),
            )
        }.getOrNull()

        internal fun isNoValue(text: String): Boolean = text.trim().lowercase() in NO_VALUE

        private fun JSONObject.text(key: String): String? = textOf(opt(key))

        private fun JSONObject.texts(key: String): List<String> =
            optJSONArray(key)?.let { arr -> (0 until arr.length()).mapNotNull { textOf(arr.opt(it)) } }.orEmpty()

        private fun textOf(value: Any?): String? =
            value?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeUnless(::isNoValue)

        private fun String.escapeJson(): String =
            replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    }
}
