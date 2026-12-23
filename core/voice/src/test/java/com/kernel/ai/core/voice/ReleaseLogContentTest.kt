package com.kernel.ai.core.voice

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3096: a log line in these files may show what the user said, Jandal's reply or a conversation title only in a debug
 * build (`BuildConfig.DEBUG`, or `DebugVerboseLog.active()` in core:inference). Elsewhere it gives a length. Source scan: unit tests run
 * as debug builds, so the release side is checked by reading, not by running. The paths are relative to this module.
 */
class ReleaseLogContentTest {

    private val files = listOf(
        "src/main/java/com/kernel/ai/core/voice/NativeAndroidVoiceInputController.kt",
        "src/main/java/com/kernel/ai/core/voice/SelectableVoiceInputController.kt",
        "src/main/java/com/kernel/ai/core/voice/TranscriptNormaliser.kt",
        "../inference/src/main/java/com/kernel/ai/core/inference/LiteRtInferenceEngine.kt",
        "../skills/src/main/java/com/kernel/ai/core/skills/mealplan/MealPlannerCoordinator.kt",
        "../../feature/chat/src/main/java/com/kernel/ai/feature/chat/ChatViewModel.kt",
        "../../feature/widget/src/main/java/com/kernel/ai/feature/widget/VoiceCommandService.kt",
        "../../feature/widget/src/main/java/com/kernel/ai/feature/widget/VoiceCommandHandler.kt",
        "../../feature/widget/src/main/java/com/kernel/ai/feature/widget/VoiceCommandActivity.kt",
        "../../feature/widget/src/main/java/com/kernel/ai/feature/widget/WidgetTextInputActivity.kt",
    )

    // Four levels of brackets: the STT and callback lines nest a gate inside the call.
    private val logCall = Regex("""\bLog\.[dviwe]\((?:[^()]|\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\))*\)""")

    // A content variable interpolated as text. `.length` and `?.length` are allowed.
    private val contentWords = Regex(
        """\$\{?(?:\w+\.)?(transcript|trimmed|before|out|raw|title|corrected|text|channelDelta)\b(?!\??\.length)""",
    )

    @Test
    fun `log lines show content only behind the debug gate`() {
        val calls = files.associateWith { path -> logCall.findAll(File(path).readText()).map { it.value }.toList() }
        val offenders = calls.flatMap { (path, list) ->
            list.filter { contentWords.containsMatchIn(it) && !isGated(it) }.map { "$path: ${it.lines().first().trim()}" }
        }
        assertTrue(offenders.isEmpty(), "release-visible log lines with content:\n" + offenders.joinToString("\n"))

        // The scan must see the lines it guards, or it passes for the wrong reason.
        val all = calls.values.flatten()
        assertTrue(all.any { "Android native STT result" in it }, "scan does not see the STT result line")
        assertTrue(all.any { "type=callback" in it }, "scan does not see the callback line")
        assertTrue(all.any { "STT glossary" in it }, "scan does not see the glossary line")
    }

    private fun isGated(call: String) = call.contains("BuildConfig.DEBUG") || call.contains("DebugVerboseLog.active()")
}
