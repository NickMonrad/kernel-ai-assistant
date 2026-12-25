package com.kernel.ai.core.skills

import org.json.JSONObject

/**
 * The arguments of a model's tool call as text. A JSON null is left out, like an argument the model did not give:
 * `optString` gives the text "null" for it on Android (#3159).
 */
internal fun JSONObject.toolArguments(): Map<String, String> =
    keys().asSequence().filterNot(::isNull).associateWith { optString(it) }
