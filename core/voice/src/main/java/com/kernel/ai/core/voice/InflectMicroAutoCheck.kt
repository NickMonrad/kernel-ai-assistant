package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroChatModelState
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.KOKORO_CHECK_UNAVAILABLE_MESSAGE
import com.kernel.ai.core.voice.kokoro.KOKORO_NO_CHAT_MODEL_MESSAGE
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The background Inflect check a setup pick leaves pending (#2494), the Inflect counterpart of KokoroAutoCheck (#2173).
 * It waits until the Inflect graphs and the chat model are ready, measures with the same speed and memory gate, then
 * selects Inflect on a pass and keeps the voice the user already had otherwise. The pending flag is cleared after the run.
 */
@Singleton
class InflectMicroAutoCheck @Inject constructor(
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val inflectController: InflectMicroVoiceOutputController,
    @ApplicationContext private val context: Context,
) {
    /** Starts waiting for the pending check; [loadChatModel] is called once the conditions hold. */
    fun start(
        scope: CoroutineScope,
        chatModelReady: Flow<Boolean>,
        graphsReady: Flow<Boolean>,
        inferenceIdle: Flow<Boolean>,
        loadChatModel: suspend () -> KokoroChatModelState,
    ) {
        scope.launch {
            combine(chatModelReady, graphsReady, voiceOutputPreferences.pendingInflectCheck) { chat, graphs, pending ->
                chat && graphs && pending
            }
                .distinctUntilChanged()
                .filter { it }
                .collect { runOnce(loadChatModel, inferenceIdle) }
        }
    }

    internal suspend fun runOnce(
        loadChatModel: suspend () -> KokoroChatModelState,
        inferenceIdle: Flow<Boolean>,
    ) {
        if (!voiceOutputPreferences.pendingInflectCheck.first()) return
        val engineAtStart = voiceOutputPreferences.selectedEngine.first()
        val passKey = inflectSpeedCheckKey(context)
        // A pass stored on this build stands: no measurement, straight to Inflect (as Kokoro's cache does, #2174).
        val alreadyPassed = voiceOutputPreferences.inflectSpeedPass.first() == passKey
        val measured: KokoroSpeedResult? = if (alreadyPassed) null else measure(loadChatModel, inferenceIdle)
        when {
            measured == null -> Unit
            inflectCheckPasses(measured) -> voiceOutputPreferences.setInflectSpeedPass(passKey)
            else -> voiceOutputPreferences.setInflectSpeedPass(null)
        }
        val engineNow = voiceOutputPreferences.selectedEngine.first()
        // A voice the user changed while the check ran stands: no selection.
        val select = engineNow == engineAtStart && (alreadyPassed || inflectCheckPasses(measured!!))
        if (select) {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental)
        } else if (engineNow != VoiceOutputEngine.InflectMicroExperimental) {
            inflectController.unloadEngine()
        }
        voiceOutputPreferences.setPendingInflectCheck(false)
    }

    private suspend fun measure(
        loadChatModel: suspend () -> KokoroChatModelState,
        inferenceIdle: Flow<Boolean>,
    ): KokoroSpeedResult = when (loadChatModel()) {
        KokoroChatModelState.READY -> {
            inferenceIdle.first { it }
            inflectController.measureSpeed()
        }
        KokoroChatModelState.NO_MODEL -> KokoroSpeedResult.Unavailable(KOKORO_NO_CHAT_MODEL_MESSAGE)
        KokoroChatModelState.FAILED -> KokoroSpeedResult.Unavailable(KOKORO_CHECK_UNAVAILABLE_MESSAGE)
    }
}
