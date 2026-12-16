package com.kernel.ai.core.voice

import android.content.Context
import java.io.File

enum class SherpaPiperVoice(
    val displayName: String,
    val description: String,
    val assetDirectoryName: String,
    val downloadKey: String,
    /** Approximate compressed download size in bytes (used for progress UI). */
    val approxDownloadBytes: Long,
    /**
     * Whether this voice can appear in release (Play Store) builds.
     * `false` = debug/internal only; opt in only after per-voice source, dataset, and terms review.
     */
    val releaseVisible: Boolean = false,
    /**
     * Number of speakers in the Piper model. Single-speaker voices always use sid=0; the stored
     * [activeSpeakerId] preference must not be applied to them.
     */
    val speakerCount: Int = 1,
) {
    JennyDioco(
        displayName = "Jenny (Dioco)",
        description = "Balanced medium-quality British English voice. Slow phones default to it.",
        assetDirectoryName = "vits-piper-en_GB-jenny_dioco-medium",
        downloadKey = "en_GB-jenny_dioco-medium",
        approxDownloadBytes = 67_225_842L,
        // Owner decision 13 Dec 2026: release-visible under the non-commercial policy, with the Dioco attribution and
        // Lessac-lineage notices in NOTICE. See docs/legal/piper-voice-review.md.
        releaseVisible = true,
    ),
    SouthernEnglishFemale(
        displayName = "Southern English Female",
        description = "Lower-size southern British English female voice.",
        assetDirectoryName = "vits-piper-en_GB-southern_english_female-low",
        downloadKey = "en_GB-southern_english_female-low",
        approxDownloadBytes = 64_000_000L,
    ),
    AlanMedium(
        displayName = "Alan",
        description = "Balanced British English male voice with a more neutral delivery.",
        assetDirectoryName = "vits-piper-en_GB-alan-medium",
        downloadKey = "en_GB-alan-medium",
        approxDownloadBytes = 67_220_121L,
    ),
    CoriHigh(
        displayName = "Cori",
        description = "Natural British English voice that works offline.",
        assetDirectoryName = "vits-piper-en_GB-cori-high",
        downloadKey = "en_GB-cori-high",
        approxDownloadBytes = 115_574_061L,
        releaseVisible = true,
    ),
    NorthernEnglishMale(
        displayName = "Northern English Male",
        description = "Male medium-quality northern British English voice.",
        assetDirectoryName = "vits-piper-en_GB-northern_english_male-medium",
        downloadKey = "en_GB-northern_english_male-medium",
        approxDownloadBytes = 67_210_490L,
        // Owner decision, 12 Dec 2026: release-visible under the non-commercial policy, with the
        // OpenSLR 83 / Lessac-lineage notices in NOTICE. See docs/legal/piper-voice-review.md.
        releaseVisible = true,
    ),
    AlbaMedium(
        displayName = "Alba",
        description = "Scottish-accented British English female voice with a distinct regional character.",
        assetDirectoryName = "vits-piper-en_GB-alba-medium",
        downloadKey = "en_GB-alba-medium",
        approxDownloadBytes = 67_200_000L,
    ),
    AruMedium(
        displayName = "Aru",
        description = "British English female voice with a clear and natural delivery.",
        assetDirectoryName = "vits-piper-en_GB-aru-medium",
        downloadKey = "en_GB-aru-medium",
        approxDownloadBytes = 67_200_000L,
    ),
    SemaineMedium(
        displayName = "Semaine",
        description = "Expressive British English multi-speaker voice. Choose between Prudence (calm) and Poppy (upbeat) in Settings → Voice.",
        assetDirectoryName = "vits-piper-en_GB-semaine-medium",
        downloadKey = "en_GB-semaine-medium",
        approxDownloadBytes = 70_000_000L,
        // releaseVisible = false: Semaine's licence path appears to carry non-commercial /
        // share-alike risk.  Hidden from release builds; retained for debug/internal
        // research (http://github.com/NickMonrad/kernel-ai-assistant/issues/1268).
        releaseVisible = false,
        // The model has 4 speakers (sid 0–3). Only the two female speakers are exposed in the UI;
        // speakerCount = 4 so that effectiveSid correctly clamps to 0..3.
        speakerCount = 4,
    ),
    VctkMedium(
        displayName = "VCTK",
        description = "British English multi-speaker voice trained on the VCTK dataset. Uses speaker 0 (sid=0) by default.",
        assetDirectoryName = "vits-piper-en_GB-vctk-medium",
        downloadKey = "en_GB-vctk-medium",
        approxDownloadBytes = 70_000_000L,
        speakerCount = 109,
    ),
    AmyMedium(
        displayName = "Amy",
        description = "Balanced American English female voice for a less region-specific option.",
        assetDirectoryName = "vits-piper-en_US-amy-medium",
        downloadKey = "en_US-amy-medium",
        approxDownloadBytes = 67_223_746L,
    ),
    JoeMedium(
        displayName = "Joe",
        description = "Balanced American English male voice with a straightforward conversational tone.",
        assetDirectoryName = "vits-piper-en_US-joe-medium",
        downloadKey = "en_US-joe-medium",
        approxDownloadBytes = 67_169_394L,
    ),
    LessacHigh(
        displayName = "Lessac",
        description = "Higher-quality American English female voice and the most neutral-sounding Sherpa option here.",
        assetDirectoryName = "vits-piper-en_US-lessac-high",
        downloadKey = "en_US-lessac-high",
        approxDownloadBytes = 115_545_841L,
    ),
    RyanHigh(
        displayName = "Ryan",
        description = "Higher-quality American English male voice with fuller audio output.",
        assetDirectoryName = "vits-piper-en_US-ryan-high",
        downloadKey = "en_US-ryan-high",
        approxDownloadBytes = 115_630_708L,
    ),
    ;

    /** URL to the pre-converted Sherpa-ONNX voice pack tarball on GitHub releases. */
    val downloadUrl: String
        get() = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$assetDirectoryName.tar.bz2"

    /** Returns the directory where this voice pack is extracted on internal storage. */
    fun voiceDir(context: Context): File =
        File(context.filesDir, "sherpa-tts/$assetDirectoryName")

    /** Returns true when the voice pack is fully extracted to internal storage. */
    fun isDownloaded(context: Context): Boolean {
        val dir = voiceDir(context)
        return hasRequiredSherpaVoicePackFiles(dir)
    }

    /**
     * Identity of the installed pack: its model file's size and modification time. Empty when the pack is not on disk. A
     * re-download or re-extraction changes it, so a speed decision taken on the old pack is not reused (#2370).
     */
    fun installStamp(context: Context): String {
        val model = File(voiceDir(context), SHERPA_MODEL_ONNX_FILE)
        return if (model.isFile) "${model.length()}-${model.lastModified()}" else ""
    }

    companion object {
        fun fromStorage(value: String?): SherpaPiperVoice =
            entries.firstOrNull { it.name == value } ?: CoriHigh

        /** Returns entries visible for the given build type. */
        fun entriesForBuild(isRelease: Boolean): List<SherpaPiperVoice> =
            entries.filter { it.releaseVisible || !isRelease }
    }
}
