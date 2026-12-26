package com.kernel.ai.feature.settings

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.inference.download.ConversationModelRules
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.model.availability.AvailabilitySummary
import com.kernel.ai.core.model.availability.GatedModelStatus
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.model.availability.computeAvailabilitySummary
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.prefs.ModelPreferences
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.prefs.USE_SYSTEM_COLORS_DEFAULT
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val hardwareProfileDetector: HardwareProfileDetector,
    private val modelDownloadManager: ModelDownloadManager,
    private val modelPreferences: ModelPreferences,
    private val gatedModelStatusRepository: GatedModelStatusRepository,
    private val chatPreferences: ChatPreferences,
) : ViewModel() {

    data class SettingsUiState(
        val activeModelLabel: String = "",
        val activeBackend: String = "",
        val activeTier: String = "",
        val preferredModel: KernelModel? = null,   // null = auto
        val e2bDownloaded: Boolean = false,
        val e4bDownloaded: Boolean = false,
        val modelAvailabilitySummary: AvailabilitySummary = AvailabilitySummary(total = 0),
    )

    private val _gatedStatuses = MutableStateFlow<Map<KernelModel, GatedModelStatus>>(emptyMap())

    val uiState: StateFlow<SettingsUiState> = combine(
        modelPreferences.preferredConversationModel,
        modelDownloadManager.downloadStates,
        modelDownloadManager.downloadSources,
        _gatedStatuses,
    ) { array ->
        @Suppress("UNCHECKED_CAST")
        val preferredModel = array[0] as KernelModel?
        @Suppress("UNCHECKED_CAST")
        val downloadStates = array[1] as Map<KernelModel, DownloadState>
        @Suppress("UNCHECKED_CAST")
        val downloadSources = array[2] as Map<KernelModel, com.kernel.ai.core.inference.download.DownloadSource>
        @Suppress("UNCHECKED_CAST")
        val gatedStatuses = array[3] as Map<KernelModel, GatedModelStatus>
        val profile = hardwareProfileDetector.profile
        val e4bDownloaded = downloadStates[KernelModel.GEMMA_4_E4B] is DownloadState.Downloaded
        val e2bDownloaded = downloadStates[KernelModel.GEMMA_4_E2B] is DownloadState.Downloaded

        fun isDownloadedInStates(model: KernelModel) = downloadStates[model] is DownloadState.Downloaded

        // Same rule the engine uses. A saved pick this tier cannot select is ignored, so the hub
        // reports Auto and the model that actually answers.
        val selectablePreference = preferredModel?.takeIf {
            it in ConversationModelRules.selectableConversationModels(profile.tier)
        }
        val activeModel: KernelModel = ConversationModelRules.effectiveConversationModel(
            userPreference = preferredModel,
            tier = profile.tier,
            isDownloaded = { isDownloadedInStates(it) },
        )

        val summary = computeAvailabilitySummary(
            models = KernelModel.entries.filter { it.showInModelManagement && !it.isDeprecated },
            downloadStates = downloadStates,
            downloadSources = downloadSources,
            gatedStatuses = gatedStatuses,
        )

        SettingsUiState(
            activeModelLabel = activeModel.displayName,
            activeBackend = profile.recommendedBackend.name,
            activeTier = profile.tier.name,
            preferredModel = selectablePreference,
            e2bDownloaded = e2bDownloaded,
            e4bDownloaded = e4bDownloaded,
            modelAvailabilitySummary = summary,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(),
    )

    private val _saveError = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val saveError: SharedFlow<String> = _saveError.asSharedFlow()

    private val _saveSuccess = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val saveSuccess: SharedFlow<String> = _saveSuccess.asSharedFlow()

    init {
        viewModelScope.launch {
            val gatedModels = KernelModel.entries.filter {
                it.showInModelManagement && !it.isDeprecated && it.isGated
            }
            gatedModels.forEach { model ->
                launch {
                    gatedModelStatusRepository.get(model).collect { status ->
                        _gatedStatuses.update { it.toMutableMap().apply { put(model, status) } }
                    }
                }
            }
        }
    }

    fun setPreferredModel(model: KernelModel?) {
        viewModelScope.launch {
            val current = uiState.value.preferredModel
            if (model == current) return@launch  // no change — don't show toast
            try {
                modelPreferences.setPreferredModel(model)
                val label = model?.displayName ?: "Auto"
                _saveSuccess.tryEmit("Preference set to $label — takes effect on next launch")
            } catch (e: IOException) {
                Log.e("KernelAI", "SettingsViewModel: failed to save model preference", e)
                _saveError.tryEmit("Couldn't save preference — please try again")
            }
        }
    }

    fun downloadModel(model: KernelModel) {
        modelDownloadManager.startDownload(model)
        _saveSuccess.tryEmit("Downloading ${model.displayName}…")
    }

    /** True when the phone's wallpaper (Android 12+ dynamic) colours are used instead of Jandal. */
    val useSystemColors: StateFlow<Boolean> = chatPreferences.useSystemColors
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), USE_SYSTEM_COLORS_DEFAULT)

    fun setUseSystemColors(enabled: Boolean) {
        viewModelScope.launch { chatPreferences.setUseSystemColors(enabled) }
    }
}
