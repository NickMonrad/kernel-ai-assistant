package com.kernel.ai.feature.settings

import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.voice.SherpaPiperVoice

/**
 * Confirmation text when deleting [voice] would stop Inflect Micro (#2085). Inflect reads pronunciation data from the
 * selected Sherpa voice pack, so deleting that pack leaves Inflect unusable until it is downloaded again. Null when
 * nothing depends on [voice].
 */
internal fun inflectDeleteWarning(
    voice: SherpaPiperVoice,
    selectedSherpaVoice: SherpaPiperVoice,
    inflectGraphStates: Collection<DownloadState>,
): String? {
    val inflectInstalled = inflectGraphStates.any { it is DownloadState.Downloaded }
    if (voice != selectedSherpaVoice || !inflectInstalled) return null
    return "Inflect Micro also stops working until ${voice.displayName} is downloaded again."
}
