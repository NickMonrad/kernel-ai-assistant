package com.kernel.ai.feature.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #3000: each personal-content log format still in the app, with made-up content, must leave no
 * content behind in the support export. The made-up word is [SECRET]; none of these inputs use quotes
 * for the content itself.
 */
class DiagnosticLogPersonalContentTest {

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "OrchTest: forced recovery for intent=add_list input=Zorvath note",
            """ChatVoiceGiveUp kind=slot reply="Zorvath"""",
            "Skipping duplicate initial query after restore: Zorvath call",
            "ADB_INTENT_TRACE cancel_generation=true input=Zorvath stop",
            "Synced meal-plan conversation title for conv-1 to Zorvath dinner",
            "Generating title for conv-1 with prompt: Zorvath lists and more",
            """Raw title output: "Zorvath"""",
            "Auto-titled conversation conv-1: Zorvath",
            """Title generation produced blank result from raw: "Zorvath"""",
            """Stop command intercepted in back-and-forth loop: "Zorvath"""",
            "SlotValidation: blocked add_reminder — Zorvath needs a time",
            """ActionsViewModel: suppressing duplicate rapid voice command "Zorvath"""",
            """ADB_SLOT_STATE action=reply intent=x slot=y reply="Zorvath"""",
            """TranscriptNormaliser: KIWI_PHONETIC applied to "Zorvath" → "Zorvath"""",
            """TranscriptNormaliser: MISHEARD_ADD applied to "Zorvath" → "Zorvath"""",
            """SelectableVoiceInput: STT glossary raw="Zorvath" corrected="Zorvath"""",
            """VoiceCommandService: handling transcript="Zorvath" mode=VOICE""",
            """VoiceCommandHandler: routing transcript="Zorvath"""",
            """VoiceCommandActivity: final transcript="Zorvath"""",
            """WidgetTextInputActivity: submitting text="Zorvath"""",
            """SaveMemorySkill: normalised content from "Zorvath" to "Zorvath"""",
            "SaveMemorySkill: stored core memory — 'Zorvath'",
            "RunJsSkill: executing skill=x args=Zorvath",
            "JsSkillRunner: loading skill=x args={place: Zorvath}",
            "MiniLMIntentClassifier: classify('Zorvath') — running against 4 intents",
            "MiniLMPhraseVectorizer: Embed failed for 'Zorvath'",
            "MealPlannerCoordinator: Plan generation failed: sessionId=s1, attempt=1/3, errorCode=X, responsePreview=Zorvath dinner",
            "MealPlannerCoordinator: Recipe generation success: sessionId=s1, dayIndex=1, title=Zorvath pie",
            "MealPlannerCoordinator: Replacement day generated: sessionId=s1, dayIndex=1, title=Zorvath",
            "MealPlannerCoordinator: Recipe generation started: sessionId=s1, dayIndex=1, dayTitle=Zorvath",
            "Profile LLM extraction succeeded:\nname: Zorvath",
            "Profile LLM extraction: JSON parse failed. Raw response:\nZorvath",
            "Profile regex fallback:\nname: Zorvath",
            "Episodic distillation dropped ungrounded sentence: Zorvath went home",
            """NativeIntentHandler: resolveTime: could not parse 'Zorvath' (expanded='x')""",
            "ToolSet: runIntent(add_list, {item: Zorvath})",
            "GetWeatherSkill: fetched 3-day forecast for Zorvath",
            "KernelAI: verbose_reply: Zorvath",
            "KernelAI: DirectReply: Zorvath",
            "KernelAI: llm_tools_assistant_reply: Zorvath",
            "KernelAI: verbose_params: intent=x params=Zorvath",
            """Set placeholder title for conv-1: "Zorvath"""",
            "NativeIntentHandler: Contact resolved: 'Zorvath' → 021 555 1234",
            "NativeIntentHandler: Email resolved: 'Zorvath' → zorvath@example.com",
        ],
    )
    fun `personal content does not survive the support export`(message: String) {
        val redacted = DiagnosticLogRedactor.redactMessage(message)
        assertFalse(redacted.contains(SECRET), "content survived: $redacted")
        val header = "11-14 09:12:01.100  4321  4321 D KernelAI: "
        val logcat = message.split('\n').joinToString("\n") { header + it }
        assertFalse(DiagnosticLogRedactor.redactLogcat(logcat).contains(SECRET))
    }

    private companion object {
        const val SECRET = "Zorvath"
    }
}
