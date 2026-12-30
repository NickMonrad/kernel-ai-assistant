package com.kernel.ai.feature.settings

import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * #3000: each personal-content log format still in the app, with made-up content, must leave no content behind in
 * the support export. The made-up name is [NAME]; the made-up number and address are [NUMBER] and [ADDRESS]. Each
 * entry is a real tag and a message; none of the content has quotation marks of its own.
 */
class DiagnosticLogPersonalContentTest {

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("personalLines")
    fun `personal content does not survive the support export`(tag: String, message: String) {
        val redacted = DiagnosticLogRedactor.redactMessage(message)
        assertFalse(redacted.contains(NAME), "content survived: $redacted")
        val header = "11-14 09:12:01.100  4321  4321 D $tag: "
        val logcat = message.split('\n').joinToString("\n") { header + it }
        val exported = DiagnosticLogRedactor.redactLogcat(logcat)
        for (secret in listOf(NAME, NUMBER, ADDRESS)) {
            assertFalse(exported.contains(secret), "content survived in the export: $exported")
        }
    }

    private companion object {
        const val NAME = "Zorvath"
        const val NUMBER = "021 555 1234"
        const val ADDRESS = "zorvath@example.com"

        @JvmStatic
        fun personalLines(): Stream<Arguments> = Stream.of(
            Arguments.of("KernelAI", "OrchTest: forced recovery for intent=add_list input=Zorvath note"),
            Arguments.of("ChatViewModel", """ChatVoiceGiveUp kind=slot reply="Zorvath""""),
            Arguments.of("ChatViewModel", "Skipping duplicate initial query after restore: Zorvath call"),
            Arguments.of("KernelAI", "ADB_INTENT_TRACE cancel_generation=true input=Zorvath stop"),
            Arguments.of("KernelAI", "Synced meal-plan conversation title for conv-1 to Zorvath dinner"),
            Arguments.of("KernelAI", "Generating title for conv-1 with prompt: Zorvath lists and more"),
            Arguments.of("KernelAI", """Raw title output: "Zorvath""""),
            Arguments.of("KernelAI", "Auto-titled conversation conv-1: Zorvath"),
            Arguments.of("KernelAI", """Title generation produced blank result from raw: "Zorvath""""),
            Arguments.of("ChatViewModel", """Stop command intercepted in back-and-forth loop: "Zorvath""""),
            Arguments.of("KernelAI", "SlotValidation: blocked add_reminder — Zorvath needs a time"),
            Arguments.of("ActionsViewModel", """ActionsViewModel: suppressing duplicate rapid voice command "Zorvath""""),
            Arguments.of("ActionsViewModel", """ADB_SLOT_STATE action=reply intent=x slot=y reply="Zorvath""""),
            Arguments.of("TranscriptNormaliser", """KIWI_PHONETIC applied to "Zorvath" → "Zorvath""""),
            Arguments.of("TranscriptNormaliser", """MISHEARD_ADD applied to "Zorvath" → "Zorvath""""),
            Arguments.of("SelectableVoiceInputController", """STT glossary raw="Zorvath" corrected="Zorvath""""),
            Arguments.of("VoiceCommandService", """handling transcript="Zorvath" mode=VOICE"""),
            Arguments.of("VoiceCommandHandler", """routing transcript="Zorvath""""),
            Arguments.of("VoiceCommandActivity", """final transcript="Zorvath""""),
            Arguments.of("WidgetTextInputActivity", """submitting text="Zorvath""""),
            Arguments.of("SaveMemorySkill", """normalised content from "Zorvath" to "Zorvath""""),
            Arguments.of("SaveMemorySkill", "stored core memory — 'Zorvath'"),
            Arguments.of("RunJsSkill", "executing skill=x args=Zorvath"),
            Arguments.of("JsSkillRunner", "loading skill=x args={place: Zorvath}"),
            Arguments.of("MiniLMIntentClassifier", "classify('Zorvath') — running against 4 intents"),
            Arguments.of("MiniLMPhraseVectorizer", "Embed failed for 'Zorvath'"),
            Arguments.of("MealPlannerCoordinator", "Plan generation failed: sessionId=s1, attempt=1/3, errorCode=X, responsePreview=Zorvath dinner"),
            Arguments.of("MealPlannerCoordinator", "Recipe generation success: sessionId=s1, dayIndex=1, title=Zorvath pie"),
            Arguments.of("MealPlannerCoordinator", "Replacement day generated: sessionId=s1, dayIndex=1, title=Zorvath"),
            Arguments.of("MealPlannerCoordinator", "Recipe generation started: sessionId=s1, dayIndex=1, dayTitle=Zorvath"),
            Arguments.of("UserProfileExtractionUseCase", "Profile LLM extraction succeeded:\nname: Zorvath"),
            Arguments.of("UserProfileExtractionUseCase", "Profile LLM extraction: JSON parse failed. Raw response:\nZorvath"),
            Arguments.of("UserProfileRepository", "Profile regex fallback:\nname: Zorvath"),
            Arguments.of("EpisodicDistillationUseCase", "Episodic distillation dropped ungrounded sentence: Zorvath went home"),
            Arguments.of("NativeIntentHandler", "resolveTime: could not parse 'Zorvath' (expanded='x')"),
            // Current forms, with the content the old lines carried removed.
            Arguments.of("NativeIntentHandler", "ToolSet: runIntent(add_list, paramsLen=12)"),
            Arguments.of("GetWeatherSkill", "GetWeatherSkill: fetched 3-day forecast"),
            Arguments.of("KernelAI", "llm_tools_assistant_reply: len=9"),
            Arguments.of("KernelAI", "DirectReply: len=9"),
            // Old forms: the rules must still catch them if they come back.
            Arguments.of("KernelAI", "DirectReply: Zorvath"),
            Arguments.of("KernelAI", "llm_tools_assistant_reply: Zorvath"),
            Arguments.of("KernelAI", "verbose_params: intent=x params=Zorvath"),
            Arguments.of("KernelAI", """Set placeholder title for conv-1: "Zorvath""""),
            Arguments.of("NativeIntentHandler", "Contact resolved: 'Zorvath' → 021 555 1234"),
            Arguments.of("NativeIntentHandler", "Email resolved: 'Zorvath' → zorvath@example.com"),
        )
    }
}
