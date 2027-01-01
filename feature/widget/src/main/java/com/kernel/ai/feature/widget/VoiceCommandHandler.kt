package com.kernel.ai.feature.widget

import android.content.Context
import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.permissions.requiredReply
import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.isAlarmQuestion
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.SpeechPause
import com.kernel.ai.core.skills.ToolPresentationJson
import com.kernel.ai.core.skills.toSpokenSummary
import com.kernel.ai.core.voice.HelpNumberSpeech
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
        Log.d(TAG, "VoiceCommandHandler: routing transcriptLen=${transcript.length}")
        // #3198: a message about suicide or self-harm gets the fixed reply here, without the model. Only a call for help goes first.
        val reply = if (HelpReply.isFor(transcript)) HelpReply.text() else null
        val isEmergency = reply != null && quickIntentRouter.isEmergencyCall(transcript)
        // A call to a helpline goes first too, as if it were said alone.
        val helpline = if (reply != null && !isEmergency) HelpReply.helplineCall(transcript) else null
        if (reply != null && !isEmergency && helpline == null) {
            voiceOutputController.speak(VoiceSpeakRequest(HelpNumberSpeech.spell(reply)))
            quickActionDao.insert(QuickActionEntity(userQuery = transcript, resultText = reply, isSuccess = true))
            return
        }
        route(helpline ?: transcript, context, helpReplyBelow = reply != null)
        // Beside a call for help the reply is shown below it, not spoken over it. It is spoken when the call needs a permission.
        if (reply != null) quickActionDao.insert(QuickActionEntity(userQuery = transcript, resultText = reply, isSuccess = true))
    }

    private suspend fun route(transcript: String, context: Context, helpReplyBelow: Boolean) {
        // #3064: an emergency call in a joined request runs in place, like a single one.
        val routed = quickIntentRouter.route(transcript)
        val emergencyNote = (routed as? QuickIntentRouter.RouteResult.Clauses)?.emergencyNote.takeUnless { helpReplyBelow }
        when (val result = (routed as? QuickIntentRouter.RouteResult.Clauses)?.emergencyCall ?: routed) {
            is QuickIntentRouter.RouteResult.RegexMatch -> {
                Log.d(TAG, "VoiceCommandHandler: RegexMatch → ${result.intent.intentName}")
                if (result.intent.intentName in setOf("start_meal_planner", "forget_memory", "undo_forget")) {
                    navigator.navigateToChat(context, transcript)
                } else {
                    executeIntentInPlace(transcript, result.intent.intentName, result.intent.params, context, IntentRoute.QUICK_REGEX, emergencyNote, helpReplyBelow)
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
            // A joined request (Clauses) is not produced until a2.2; it opens chat like a fall-through.
            is QuickIntentRouter.RouteResult.Clauses, is QuickIntentRouter.RouteResult.FallThrough -> {
                val reply = (result as? QuickIntentRouter.RouteResult.Clauses)?.replyOnly
                if (reply != null) {
                    // #3007: the command was taken back. Nothing runs and no chat opens.
                    quickActionDao.insert(QuickActionEntity(userQuery = transcript, resultText = reply, isSuccess = true))
                    voiceOutputController.speak(VoiceSpeakRequest(reply))
                } else {
                    Log.d(TAG, "VoiceCommandHandler: FallThrough → opening chat")
                    navigator.navigateToChat(context, transcript)
                }
            }
        }
    }

    private suspend fun executeIntentInPlace(
        transcript: String,
        intentName: String,
        params: Map<String, String>,
        context: Context,
        route: IntentRoute,
        note: String? = null,
        helpReplyBelow: Boolean = false,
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

        val skillResult = SkillOutcomeEvents.execute(skill, callParams, route, outsideChat = true)
        // #2233: a geocoder-miss "Did you mean …?" needs the Actions slot sheet's mic (#2082); the widget opens no mic.
        if (placeQuestionOffers.take() != null) {
            Log.d(TAG, "VoiceCommandHandler: '$intentName' offered a place question → opening ActionsScreen")
            navigator.navigateToActions(context, transcript)
            return
        }
        // #2980: a did-you-mean question (a close contact match) needs the sheet's mic and its reply; the widget
        // opens no mic and writes no history row for an unanswered question.
        if (skillResult is SkillResult.SlotQuestion && (skillResult.request.missingSlot.name == CONTACT_CHOICE_SLOT || isAlarmQuestion(skillResult.request))) {
            Log.d(TAG, "VoiceCommandHandler: '$intentName' asked a question → opening ActionsScreen")
            navigator.navigateToActions(context, transcript)
            return
        }
        if (skillResult is SkillResult.Failure && skillResult.fallThroughToModel) {
            Log.d(TAG, "VoiceCommandHandler: '$intentName' missed with model fallthrough → opening chat")
            navigator.navigateToChat(context, transcript)
            return
        }
        val built = buildEntity(transcript, intentName, skillResult)
        val entity = built.copy(
            resultText = listOfNotNull(built.resultText, note).joinToString(" "),
            spokenSummary = spokenSummaryFrom(skillResult)?.let { listOfNotNull(it, note).joinToString(" ") },
        )
        quickActionDao.insert(entity)
        // The widget speaks in one call, so a calendar intro pause (SpeechPause) becomes a plain space.
        val result = SpeechPause.strip(entity.spokenSummary ?: entity.resultText)
        // #3198: no call starts without the phone permission, so the help reply shown below is spoken too.
        val noCall = helpReplyBelow && (skillResult as? SkillResult.CapabilityRequired)?.capabilityKey == CapabilityKey.HandsFreeCalling
        val spokenText = if (noCall) "$result ${HelpNumberSpeech.spell(HelpReply.text())}" else result
        voiceOutputController.speak(VoiceSpeakRequest(spokenText))
    }

    private fun buildEntity(query: String, skillName: String, result: SkillResult): QuickActionEntity = when (result) {
        is SkillResult.DirectReply -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = result.content, isSuccess = true,
            presentationJson = result.presentation?.let(ToolPresentationJson::toJsonString),
        )
        // #2789 — the widget speaks one call and registers no slot, so the which-one question is spoken as the result.
        is SkillResult.SlotQuestion -> QuickActionEntity(
            userQuery = query, skillName = skillName,
            resultText = result.request.promptMessage, isSuccess = true,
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
            resultText = result.capabilityKey.requiredReply(), isSuccess = false,
        )
    }

    private fun spokenSummaryFrom(result: SkillResult): String? = when (result) {
        is SkillResult.DirectReply -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        is SkillResult.Success -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        else -> null
    }
}
