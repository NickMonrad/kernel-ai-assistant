package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #2938: a message that only says what somebody plays ([PlayAsChat]) or only mentions the weather ([WeatherRemark]) starts neither
 * playback nor a weather lookup, whoever chose it: the router, its classifier or the model.
 */
object ChatNotRequest {

    /**
     * [result] of [input] without playback or a weather card for chat: the model gets it, without a guess. In "I play netball on Tuesdays.
     * Turn on the torch." only the first part is chat, so the torch still goes on and the model gets the rest.
     */
    internal fun leaveToModel(input: String, result: RouteResult): RouteResult {
        if (result is RouteResult.Clauses) {
            val clauses = result.clauses.map { it.copy(result = leaveToModel(it.text, it.result)) }
            val isAllLeft = result.handOff == null && result.skipped.isEmpty() && clauses != result.clauses && clauses.all { it.result is RouteResult.FallThrough }
            return if (isAllLeft) RouteResult.FallThrough(input = input.trim()) else result.copy(clauses = clauses)
        }
        val intentName = when (result) {
            is RouteResult.RegexMatch -> result.intent.intentName
            is RouteResult.NeedsSlot -> result.intent.intentName
            is RouteResult.ClassifierMatch -> result.intent.intentName
            is RouteResult.FallThrough -> result.bestGuess?.intentName
            is RouteResult.Clauses -> null
        } ?: return result
        if (!isNotAskedFor(intentName, input)) return result
        return if (result is RouteResult.FallThrough) result.copy(bestGuess = null, bestConfidence = 0f) else RouteResult.FallThrough(input = input.trim())
    }

    /** What the model is told, and the user is not, when its call to [name] (a tool or an intent) was not asked for in [message]. Null when it may run. */
    fun refusal(name: String?, message: String?): String? = when {
        name == null || message == null || !isNotAskedFor(name, message) -> null
        name.startsWith("play_") -> "Nothing was played: the user told you what somebody plays and did not ask for media. Answer what they said."
        else -> "No weather was looked up: the user only mentioned the weather. Answer what they said, and do not state current weather or a forecast."
    }

    private fun isNotAskedFor(name: String, message: String): Boolean = when {
        name.startsWith("play_") -> PlayAsChat.isChat(message)
        name == "get_weather" || name == "get_weather_gps" -> WeatherRemark.isRemark(message)
        else -> false
    }
}
