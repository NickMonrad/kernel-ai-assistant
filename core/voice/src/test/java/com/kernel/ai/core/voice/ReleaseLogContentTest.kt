package com.kernel.ai.core.voice

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3096: a log line in these files may show what the user said, Jandal's reply or a conversation title only behind
 * `DebugVerboseLog.active()` (debug builds, harness token). Elsewhere it gives a length. Source scan: unit tests run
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

    private val logCall = Regex("""\bLog\.[dviwe]\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)""")

    // A content variable interpolated as text. `.length` and `?.length` are allowed.
    private val contentWords = Regex(
        """\$\{?(?:\w+\.)?(transcript|trimmed|before|out|raw|title|corrected|text|channelDelta)\b(?!\??\.length)""",
    )

    @Test
    fun `log lines show content only behind the debug gate`() {
        val offenders = files.flatMap { path ->
            logCall.findAll(File(path).readText()).map { it.value }
                .filter { contentWords.containsMatchIn(it) && !it.contains("DebugVerboseLog.active()") }
                .map { "$path: ${it.lines().first().trim()}" }
                .toList()
        }
        assertTrue(offenders.isEmpty(), "release-visible log lines with content:\n" + offenders.joinToString("\n"))
    }
}
