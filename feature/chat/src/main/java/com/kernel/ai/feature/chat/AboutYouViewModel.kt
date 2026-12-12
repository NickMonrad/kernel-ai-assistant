package com.kernel.ai.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.model.availability.ConversationModelReadiness
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Drives the "Introduce yourself to Jandal" card on the Chats welcome (#2530). It reads the same
 * [UserProfileRepository] that Settings › User Profile uses, and the intro chat writes through it too.
 */
@HiltViewModel
class AboutYouViewModel @Inject constructor(
    private val repository: UserProfileRepository,
    private val chatPreferences: ChatPreferences,
    private val downloadManager: ModelDownloadManager,
) : ViewModel() {

    /** The card to show, or null when it is hidden (profile not empty, dismissed, or not yet loaded). */
    val prompt: StateFlow<AboutYouPromptState?> = combine(
        repository.observe(),
        chatPreferences.aboutYouDismissed,
        downloadManager.downloadStates,
    ) { profileText, dismissed, states ->
        AboutYouProfile.promptFor(profileText, dismissed, modelReady(states))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** "Not now": hides the card for good. Nothing is written to the profile. */
    fun dismiss() {
        viewModelScope.launch { chatPreferences.setAboutYouDismissed(true) }
    }

    /** The conversation model can chat now, the same readiness the welcome shows as "Ready". */
    private fun modelReady(states: Map<KernelModel, DownloadState>): Boolean =
        welcomeDownloadFor(ConversationModelReadiness.compute(downloadManager.deviceTier, states)) == WelcomeDownload.Ready
}
