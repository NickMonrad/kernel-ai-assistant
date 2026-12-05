package com.kernel.ai.feature.widget

import android.content.Context
import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.SpeechPause
import com.kernel.ai.core.skills.ToolPresentationJson
import com.kernel.ai.core.skills.toSpokenSummary
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceSpeakRequest
import javax.inject.Inject

private const val TAG = "KernelAI"

class VoiceCommandHandler @Inject constructor(
    private val quickIntentRouter: QuickIntentRouter,
    private val skillRegistry: SkillRegistry,
    private val voiceOutputController: VoiceOutputController,
    private val quickActionDao: QuickActionDao,
    private val navigator: WidgetNavigator,
    private val placeQuestionOffers: PlaceQuestionOffers,
) {
    suspend fun handle(transcript: String, context: Context) {
        Log.d(TAG, "VoiceCommandHandler: routing transcript=\"$transcript\"")
        when (val result = quickIntentRouter.route(transcript)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> {
                Log.d(TAG, "VoiceCommandHandler: RegexMatch → ${result.intent.intentName}")
                if (result.intent.intentName == "start_meal_planner") {
                    navigator.navigateToChat(context, transcript)
                } else {
                    executeIntentInPlace(transcript, result.intent.intentName, result.intent.params, context, IntentRoute.QUICK_REGEX)
                }
            }
            is QuickIntentRouter.RouteResult.ClassifierMatch -> {
                Log.d(TAG, "VoiceCommandHandler: ClassifierMatch → ${result.intent.intentName} (${result.confidence})")
                if (result.needsConfirmation) {
                    // Matches that need confirmation go to chat, which asks first; the widget runs nothing in place (#2279 review).
                    navigator.navigateToChat(context, transcript)
                } else if (result.intent.intentName == "start_meal_planner") {
                    navigator.navigateToChat(context, transcript)
                } else {
                    executeIntentInPlace(transcript, result.intent.intentName, result.intent.params, context, IntentRoute.QUICK_CLASSIFIER)
                }
            }
            is QuickIntentRouter.RouteResult.NeedsSlot -> {
                Log.d(TAG, "VoiceCommandHandler: NeedsSlot → opening ActionsScreen")
                navigator.navigateToActions(context, transcript)
            }
            is QuickIntentRouter.RouteResult.FallThrough -> {
                Log.d(TAG, "VoiceCommandHandler: FallThrough → opening chat")
                navigator.navigateToChat(context, transcript)
            }
        }
    }

    private suspend fun executeIntentInPlace(
        transcript: String,
        intentName: String,
        params: Map<String, String>,
        context: Context,
        route: IntentRoute,
    ) {
        // A deterministic slot question must open the Actions slot sheet, which owns the SlotReply mic (#2082).
        if (quickIntentRouter.pendingSlotFor(intentName, params) != null) {
            Log.d(TAG, "VoiceCommandHandler: in-place $intentName needs a slot → opening ActionsScreen")
            navigator.navigateToActions(context, transcript)
            return
        }
        val directSkill = skillRegistry.get(intentName)
        val (skill, callParams) = when {
            directSkill != null -> directSkill to params
            else -> skillRegistry.get("run_intent") to (mapOf("intent_name" to intentName) + params)
        }

        if (skill == null) {
            Log.w(TAG, "VoiceCommandHandler: no skill found for '$intentName'")
            val entity = QuickActionEntity(
                userQuery = transcript,
                skillName = intentName,
                resultText = "Action recognised but not yet implemented.",
                isSuccess = false,
            )
            quickActionDao.insert(entity)
            voiceOutputController.speak(VoiceSpeakRequest("Action not yet implemented."))
            return
        }
        // #2233: a place offer left by an earlier turn must not prompt this command.
        placeQuestionOffers.take()

        val skillResult = SkillOutcomeEvents.execute(skill, callParams, route)
        // #2233: a geocoder-miss "Did you mean …?" needs the Actions slot sheet's mic (#2082); the widget opens no mic.
        if (placeQuestionOffers.take() != null) {
            Log.d(TAG, "VoiceCommandHandler: '$intentName' offered a place question → opening ActionsScreen")
            navigator.navigateToActions(context, transcript)
            return
        }
        if (skillResult is SkillResult.Failure && skillResult.fallThroughToModel) {
            Log.d(TAG, "VoiceCommandHandler: '$intentName' missed with model fallthrough → opening chat")
            navigator.navigateToChat(context, transcript)
            return
        }
        val entity = buildEntity(transcript, intentName, skillResult).copy(
            spokenSummary = spokenSummaryFrom(skillResult),
        )
        quickActionDao.insert(entity)
        // The widget speaks in one call, so a calendar intro pause (SpeechPause) becomes a plain space.
        val spokenText = SpeechPause.strip(entity.spokenSummary ?: entity.resultText)
        voiceOutputController.speak(VoiceSpeakRequest(spokenText))
    }

    private fun buildEntity(query: String, skillName: String, result: SkillResult): QuickActionEntity = when (result) {
        is SkillResult.DirectReply -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = result.content, isSuccess = true,
            presentationJson = result.presentation?.let(ToolPresentationJson::toJsonString),
        )
        is SkillResult.Success -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = result.content, isSuccess = true,
            presentationJson = result.presentation?.let(ToolPresentationJson::toJsonString),
        )
        is SkillResult.Failure -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = result.error, isSuccess = false,
        )
        is SkillResult.UnknownSkill -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = "Unknown skill: ${result.skillName}", isSuccess = false,
        )
        is SkillResult.ParseError -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = "Parse error: ${result.reason}", isSuccess = false,
        )
        is SkillResult.CapabilityRequired -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = capabilityRequiredText(result.capabilityKey), isSuccess = false,
        )
    }

    /** Plain-language reply for a voice quick action that needs a permission (#2352); mirrors ChatViewModel. */
    private fun capabilityRequiredText(key: CapabilityKey): String = when (key) {
        CapabilityKey.WeatherCurrentLocation ->
            "Jandal needs Location access for local weather. Turn on Location in app permissions, or ask for weather in a named city."
        CapabilityKey.DoNotDisturbControl -> "I need Do Not Disturb access to do that. Open Settings to allow it."
        CapabilityKey.ModifySystemSettings -> "I need permission to change settings to do that. Open Settings to allow it."
        CapabilityKey.ContactLookup -> "I need contact access to do that. Open Settings to allow it."
        CapabilityKey.HandsFreeCalling -> "I need phone access to make calls. Open Settings to allow it."
        CapabilityKey.CalendarLookup, CapabilityKey.CalendarWrite -> "I need calendar access to do that. Open Settings to allow it."
        CapabilityKey.VoiceInput, CapabilityKey.HeyJandal -> "I need microphone access to do that. Open Settings to allow it."
        CapabilityKey.DefaultAssistant -> "I need to be your default assistant to do that. Open Settings to allow it."
        CapabilityKey.JandalAlarmsTimers -> "I need permission to set alarms and timers. Open Settings to allow it."
    }

    private fun spokenSummaryFrom(result: SkillResult): String? = when (result) {
        is SkillResult.DirectReply -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        is SkillResult.Success -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        else -> null
    }
}
