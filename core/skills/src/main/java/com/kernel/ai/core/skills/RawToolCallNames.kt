package com.kernel.ai.core.skills

/**
 * Snake-case names of the skills and LiteRT @Tool entry points the model can call (#2583). The chat detector
 * matches these, as snake_case and camelCase, when a tool call arrives as plain text. [RawToolCallNamesTest]
 * fails when a @Tool method on [KernelAIToolSet] is missing from [snakeCase], so the list cannot drift.
 */
object RawToolCallNames {

    /** Skill names (Skill.name) and @Tool method names in snake_case. */
    val snakeCase: Set<String> = setOf(
        "load_skill",
        "run_intent",
        "run_js",
        "query_wikipedia",
        "convert_currency",
        "get_weather",
        "get_weather_gps",
        "get_system_info",
        "get_date_diff",
        "save_memory",
        "save_important_date",
        "search_memory",
        "meal_planner",
        "read_calendar_events",
        "create_calendar_event",
        "navigate_to",
    )

    /** Every name in [snakeCase] and its camelCase form, as Kotlin @Tool method names are written. */
    val all: Set<String> = snakeCase + snakeCase.map(::snakeToCamel)

    /** The names of the actions that run_intent knows. */
    val intents: Set<String> get() = com.kernel.ai.core.skills.natives.NativeIntentHandler.KNOWN_INTENTS

    /** `query_wikipedia` becomes `queryWikipedia`. */
    fun snakeToCamel(name: String): String =
        name.split('_').mapIndexed { index, part ->
            if (index == 0) part else part.replaceFirstChar { it.uppercaseChar() }
        }.joinToString("")
}
