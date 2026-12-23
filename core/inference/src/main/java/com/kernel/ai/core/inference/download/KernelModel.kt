package com.kernel.ai.core.inference.download

import android.content.Context
import com.kernel.ai.core.inference.hardware.HardwareTier
import java.io.File

private const val KOKORO_HF_BASE =
    "https://huggingface.co/software-mansion/react-native-executorch-kokoro/resolve/v0.11.0/"
private const val KOKORO_LICENCE_URL = "https://huggingface.co/hexgrad/Kokoro-82M"

/**
 * Catalogue of all on-device models that Kernel AI can download and use.
 *
 * Download URLs may use upstream model hosting or versioned project release assets.
 * Entries with a pinned SHA-256 are verified before the downloaded file is installed.
 */
enum class KernelModel(
    val displayName: String,
    val fileName: String,
    val downloadUrl: String,
    /** Approximate file size in bytes — used for storage space checks before download. */
    val approxSizeBytes: Long,
    /** If true, the app requires this model to function at all. */
    val isRequired: Boolean,
    /**
     * If non-null, this model is the preferred conversation model for that tier.
     * Null means the model is suitable for any tier (or is not a conversation model).
     */
    val preferredForTier: HardwareTier?,
    /**
     * If `true`, this model is gated on HuggingFace. Gated models are excluded from
     * auto-queue and downloads carry no credentials. No model in the current catalog
     * is gated.
     */
    val isGated: Boolean = false,
    /**
     * URL to the HuggingFace model licence page. Non-null for gated models — shown in the
     * Model Management UI so users can accept the licence before downloading.
     */
    val licenceUrl: String? = null,
    /**
     * If `true`, this model is bundled as an app asset and is always available without
     * downloading. Model Management shows it as "Built-in" — no download or delete controls.
     */
    val isBundled: Boolean = false,
    /**
     * If `false`, this model is managed by a feature-specific UI (e.g. Voice settings) and
     * should be hidden from the generic Model Management screen to prevent partial installs.
     * Defaults to `true` so existing entries are unaffected.
     */
    val showInModelManagement: Boolean = true,
    /**
     * If `true`, this model has been superseded and is hidden from the Model Management
     * screen and the preferred-model picker. The existing download is not deleted — the
     * user must manually delete it through the storage settings.
     * Defaults to `false` so existing entries are unaffected.
     */
    val isDeprecated: Boolean = false,
    /** Pinned SHA-256 of the downloaded file, lowercase hex. The download is rejected on mismatch. */
    val sha256: String? = null,
) {
    GEMMA_4_E2B(
        displayName = "Gemma 4 E-2B",
        fileName = "gemma-4-E2B-it.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
        approxSizeBytes = 2_481_831_936L,
        isRequired = true,
        preferredForTier = null,
        isGated = false,
        licenceUrl = null,
        sha256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
    ),

    GEMMA_4_E4B(
        displayName = "Gemma 4 E-4B",
        fileName = "gemma-4-E4B-it.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm",
        approxSizeBytes = 3_486_040_064L,
        isRequired = false,
        preferredForTier = HardwareTier.FLAGSHIP,
        isGated = false,
        licenceUrl = null,
        sha256 = "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
    ),

    // Installed apps check this hash. The asset at model-arctic-embed-m-v1.5-current must never be replaced: a new
    // model file gets a new tag and an app change (see models/README.md). This replaces the approach in #1559, where a later asset could come from the same URL.
    ARCTIC_EMBED_M_V1_5(
        displayName = "Arctic Embed M v1.5",
        fileName = "arctic-embed-m-v1.5-int8.tflite",
        downloadUrl = "https://github.com/NickMonrad/kernel-ai-assistant/releases/download/model-arctic-embed-m-v1.5-current/arctic-embed-m-v1.5-int8.tflite",
        approxSizeBytes = 113_850_784L,
        isRequired = true,
        preferredForTier = null,
        isGated = false,
        sha256 = "17c2211fbd759e769b3030837d8259a86a2f7603a0f64222fde14474e4c3054d",
    ),

    ARCTIC_EMBED_V1_5_VOCAB(
        displayName = "Arctic Embed v1.5 vocabulary",
        fileName = "arctic-embed-m-v1.5-vocab.txt",
        downloadUrl = "https://github.com/NickMonrad/kernel-ai-assistant/releases/download/model-arctic-embed-m-v1.5-current/arctic-embed-m-v1.5-vocab.txt",
        approxSizeBytes = 231_508L,
        isRequired = true,
        preferredForTier = null,
        isGated = false,
        sha256 = "07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3",
    ),

    MINI_LM(
        displayName = "MiniLM-L6 Intent Classifier",
        fileName = "minilm-l6-v2-int8.tflite",
        downloadUrl = "",
        approxSizeBytes = 23_000_000L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        isBundled = true,
    ),

    // ── Sherpa-ONNX SenseVoice int8 (Offline) ────────────────────────────────
    //
    // From csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17
    // (HuggingFace, ONNX conversion of SenseVoice). Public repo with model.int8.onnx + tokens.txt.
    // Downloaded on demand when the user selects "Sherpa-ONNX SenseVoice"
    // in Settings → Voice. Licence details are shown via the repo page.

    SHERPA_SENSEVOICE_MODEL(
        displayName = "Sherpa SenseVoice Model",
        fileName = "sherpa-sensevoice-model.int8.onnx",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx",
        sha256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
        approxSizeBytes = 239_233_841L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
        showInModelManagement = false,
    ),

    SHERPA_SENSEVOICE_TOKENS(
        displayName = "Sherpa SenseVoice Tokens",
        fileName = "sherpa-sensevoice-tokens.txt",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
        approxSizeBytes = 315_894L,
        sha256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
        showInModelManagement = false,
    ),

    // ── Sherpa-ONNX Whisper tiny.en int8 (Offline) ───────────────────────────
    //
    // From csukuangfj/sherpa-onnx-whisper-tiny.en
    // (HuggingFace, Apache 2.0, public / ungated).  Encoder + decoder + tokens.
    // Downloaded on demand when the user selects "Sherpa-ONNX Whisper tiny.en"
    // in Settings → Voice.

    SHERPA_WHISPER_TINY_EN_ENCODER(
        displayName = "Sherpa Whisper tiny.en Encoder",
        fileName = "sherpa-whisper-tiny.en-encoder.int8.onnx",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/d026532c022fa99fd789d6b32446a1df7b6bfc43/tiny.en-encoder.int8.onnx",
        sha256 = "0ce578b827c94a961aacb8fa14b02f096504b337e5c94be37c36238cbe3e8bc6",
        approxSizeBytes = 12_937_772L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        showInModelManagement = false,
    ),

    SHERPA_WHISPER_TINY_EN_DECODER(
        displayName = "Sherpa Whisper tiny.en Decoder",
        fileName = "sherpa-whisper-tiny.en-decoder.int8.onnx",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/d026532c022fa99fd789d6b32446a1df7b6bfc43/tiny.en-decoder.int8.onnx",
        sha256 = "06c0e6ff6348d427e51839219d1c886c18cfdf411e629e33f5e1679bff9c1527",
        approxSizeBytes = 89_853_865L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        showInModelManagement = false,
    ),

    SHERPA_WHISPER_TINY_EN_TOKENS(
        displayName = "Sherpa Whisper tiny.en Tokens",
        fileName = "sherpa-whisper-tiny.en-tokens.txt",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/d026532c022fa99fd789d6b32446a1df7b6bfc43/tiny.en-tokens.txt",
        approxSizeBytes = 835_554L,
        sha256 = "306cd27f03c1a714eca7108e03d66b7dc042abe8c258b44c199a7ed9838dd930",
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        showInModelManagement = false,
    ),

    // ── Sherpa-ONNX Paraformer int8 (Streaming) ──────────────────────────────
    //
    // From csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en
    // (HuggingFace, Apache 2.0, public / ungated).  Encoder + decoder + tokens.
    // Downloaded on demand when the user selects "Sherpa-ONNX Paraformer"
    // in Settings → Voice.

    SHERPA_PARAFORMER_ENCODER(
        displayName = "Sherpa Paraformer Encoder",
        fileName = "sherpa-paraformer-encoder.int8.onnx",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b/encoder.int8.onnx",
        sha256 = "81a70226a8934e6ed92aa1d4fc486b428b5398e2f2619ed4897b7294cab90e9a",
        approxSizeBytes = 165_462_184L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        showInModelManagement = false,
    ),

    SHERPA_PARAFORMER_DECODER(
        displayName = "Sherpa Paraformer Decoder",
        fileName = "sherpa-paraformer-decoder.int8.onnx",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b/decoder.int8.onnx",
        sha256 = "f3cca9f77bb9d93c8fcbfb63ae617b6b1ee96818df3aa3b151c40658fe38594f",
        approxSizeBytes = 71_664_561L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        showInModelManagement = false,
    ),

    SHERPA_PARAFORMER_TOKENS(
        displayName = "Sherpa Paraformer Tokens",
        fileName = "sherpa-paraformer-tokens.txt",
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b/tokens.txt",
        approxSizeBytes = 75_756L,
        sha256 = "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6",
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        showInModelManagement = false,
    ),

    // ── asr4all streaming STT, ExecuTorch INT8 (Offline) ──────────────────────
    //
    // FUTO asr4all exports, pinned to the revisions in docs/evidence/2004/CLEANROOM.md. Files
    // are stored under models/asr4all/<size>/ and mirror the export layout the engine reads.
    // Weights are under the FUTO Model Weights Licence 1.0 (see the Voice settings licence row).

    ASR4ALL_M_CONFIG(
        displayName = "asr4all M config",
        fileName = "asr4all/m/config.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-m/resolve/7d6e9145109a5bece4f05831d046e93d27e38a99/config.json",
        approxSizeBytes = 83_750L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "f20e34e046dc817b436ce4d2a5231307f51e7f048b5c04fda263cba53ca60e63",
    ),

    ASR4ALL_M_RELEASE_GEOM(
        displayName = "asr4all M release geometry",
        fileName = "asr4all/m/release_geom.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-m/resolve/7d6e9145109a5bece4f05831d046e93d27e38a99/release_geom.json",
        approxSizeBytes = 64_120L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "c1eeb3a2eee048f2061e0d4e63a8f65bcf3c00668582b2821847e42096ba3c5c",
    ),

    ASR4ALL_M_PREPROCESSOR(
        displayName = "asr4all M preprocessor",
        fileName = "asr4all/m/preprocessor_config.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-m/resolve/7d6e9145109a5bece4f05831d046e93d27e38a99/preprocessor_config.json",
        approxSizeBytes = 248L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "be01923661cc9c8149623163524d3ecde4552d879f79041f77b8db8be72d1caa",
    ),

    ASR4ALL_M_METADATA(
        displayName = "asr4all M ExecuTorch metadata",
        fileName = "asr4all/m/executorch/xnnpack_int8/metadata.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-m/resolve/7d6e9145109a5bece4f05831d046e93d27e38a99/executorch/xnnpack_int8/metadata.json",
        approxSizeBytes = 90_365L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "298e1c287b31892c9a04c340e2b1e266ba2ced83bdc08f76d0d68b62129ea606",
    ),

    ASR4ALL_M_ENCODER(
        displayName = "asr4all M encoder",
        fileName = "asr4all/m/executorch/xnnpack_int8/asr_encoder.pte",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-m/resolve/7d6e9145109a5bece4f05831d046e93d27e38a99/executorch/xnnpack_int8/asr_encoder.pte",
        approxSizeBytes = 60_035_136L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "d08648b914a90669986f943011099fb518783ca0bebb3fd9a4ded53ad5067763",
    ),

    ASR4ALL_L_CONFIG(
        displayName = "asr4all L config",
        fileName = "asr4all/l/config.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-l/resolve/79d1c23bc8f1174cee576b40bbaa0118bd95abed/config.json",
        approxSizeBytes = 83_751L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "6ec76f6203e2880d396203d2ece606d851a0c6ce334cf1e4546e49cb062ad13e",
    ),

    ASR4ALL_L_RELEASE_GEOM(
        displayName = "asr4all L release geometry",
        fileName = "asr4all/l/release_geom.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-l/resolve/79d1c23bc8f1174cee576b40bbaa0118bd95abed/release_geom.json",
        approxSizeBytes = 64_123L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "698091d2a3741195fcc9205518610da93a3c222169448687a395979b74cb0554",
    ),

    ASR4ALL_L_PREPROCESSOR(
        displayName = "asr4all L preprocessor",
        fileName = "asr4all/l/preprocessor_config.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-l/resolve/79d1c23bc8f1174cee576b40bbaa0118bd95abed/preprocessor_config.json",
        approxSizeBytes = 248L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "be01923661cc9c8149623163524d3ecde4552d879f79041f77b8db8be72d1caa",
    ),

    ASR4ALL_L_METADATA(
        displayName = "asr4all L ExecuTorch metadata",
        fileName = "asr4all/l/executorch/xnnpack_int8/metadata.json",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-l/resolve/79d1c23bc8f1174cee576b40bbaa0118bd95abed/executorch/xnnpack_int8/metadata.json",
        approxSizeBytes = 90_364L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "f528bafa98cdb47847699e2dfd15a693c9ac45f5b3311fc315dc5e2c2341a0e0",
    ),

    ASR4ALL_L_ENCODER(
        displayName = "asr4all L encoder",
        fileName = "asr4all/l/executorch/xnnpack_int8/asr_encoder.pte",
        downloadUrl = "https://huggingface.co/futo-org/asr4all-l/resolve/79d1c23bc8f1174cee576b40bbaa0118bd95abed/executorch/xnnpack_int8/asr_encoder.pte",
        approxSizeBytes = 100_973_248L,
        isRequired = false,
        preferredForTier = null,
        showInModelManagement = false,
        sha256 = "2670068ab08a2a40d76e6cb79d492ce6879d7165c5f6a8defbf2f4994a49f760",
    ),

    // ── Inflect Micro v2 ONNX voice output ────────────────────────────────────
    //
    // Official Apache-2.0 export from owensong/Inflect-Micro-v2-ONNX. The
    // frontend and runner require both graphs; Voice settings owns this pair.
    INFLECT_MICRO_DURATION(
        displayName = "Inflect Micro duration graph",
        fileName = "duration.onnx",
        downloadUrl = "https://huggingface.co/owensong/Inflect-Micro-v2-ONNX/resolve/91b1ab6432323064ec0e8e9704d92fcecd24855f/onnx/duration.onnx",
        sha256 = "b728ca2564b9e5b7d6cf5e446f65e02a6fe2f1880ba281466fec93a667dd2388",
        approxSizeBytes = 7_322_687L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = "https://huggingface.co/owensong/Inflect-Micro-v2-ONNX",
        showInModelManagement = false,
    ),

    INFLECT_MICRO_DECODE(
        displayName = "Inflect Micro decode graph",
        fileName = "decode.onnx",
        downloadUrl = "https://huggingface.co/owensong/Inflect-Micro-v2-ONNX/resolve/91b1ab6432323064ec0e8e9704d92fcecd24855f/onnx/decode.onnx",
        sha256 = "7940923add86f76e7fa78d910b0632ca1779f8cc9a2ca2b49236381a9ca77183",
        approxSizeBytes = 30_427_790L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = "https://huggingface.co/owensong/Inflect-Micro-v2-ONNX",
        showInModelManagement = false,
    ),

    // ── Kokoro-82M (ExecuTorch, #2117) ──────────────────────────────────────
    //
    // Apache-2.0 Kokoro-82M, exported for ExecuTorch by Software Mansion (react-native-executorch-kokoro v0.11.0,
    // MIT). Settings › Voice owns these eight files; Kokoro is an optional on-demand download, not bundled.
    // Voice files are 510 x 256 float32 embeddings (522,240 bytes each).
    KOKORO_DURATION(
        displayName = "Kokoro duration predictor",
        fileName = "kokoro_duration_predictor.pte",
        downloadUrl = KOKORO_HF_BASE + "xnnpack/standard/duration_predictor_std_xnnpack_fp32.pte",
        approxSizeBytes = 59_307_208L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "781a6e6de5c13cf2c97c4a486c766c92c107ff8ac99d7ae8e991bfb81d701334",
    ),

    KOKORO_SYNTHESIZER(
        displayName = "Kokoro synthesizer",
        fileName = "kokoro_synthesizer.pte",
        downloadUrl = KOKORO_HF_BASE + "xnnpack/standard/synthesizer_std_xnnpack_fp32.pte",
        approxSizeBytes = 272_463_344L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "1f4ce2b8dcf396b1bc0125d7dbccadd79a4c3dc104bb8776dbcc85c482bcd000",
    ),

    KOKORO_LEXICON_EN_US(
        displayName = "Kokoro en-US lexicon",
        fileName = "kokoro_lexicon_en_us.json",
        downloadUrl = KOKORO_HF_BASE + "phonemizer/en-us/lexicon.json",
        approxSizeBytes = 6_254_348L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "b29e9c13190cf211979e8d9c38258cc1cb8e701e5ca1102a0c1f00acd4f55f8e",
    ),

    KOKORO_LEXICON_EN_GB(
        displayName = "Kokoro en-GB lexicon",
        fileName = "kokoro_lexicon_en_gb.json",
        downloadUrl = KOKORO_HF_BASE + "phonemizer/en-gb/lexicon.json",
        approxSizeBytes = 6_664_571L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "f4ad98b7725c681be79df533288e20df71db40a89d0cfdead2192f0d61449399",
    ),

    KOKORO_TAGS(
        displayName = "Kokoro phonemizer tags",
        fileName = "kokoro_tags.json",
        downloadUrl = KOKORO_HF_BASE + "phonemizer/en-us/tags.json",
        approxSizeBytes = 2_161_196L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "028f7d6a0ee7638d91fab27ef8809c0b36de312e6409b6b8e844bffd0871e3e7",
    ),

    KOKORO_VOICE_BF_EMMA(
        displayName = "Kokoro voice Emma",
        fileName = "kokoro_voice_bf_emma.bin",
        downloadUrl = KOKORO_HF_BASE + "voices/bf_emma.bin",
        approxSizeBytes = 522_240L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "669fe0647f9dd04fcab92f1439a40eeb4c8b4ab1f82e4996fe3d918ce4a63b73",
    ),

    KOKORO_VOICE_BM_DANIEL(
        displayName = "Kokoro voice Daniel",
        fileName = "kokoro_voice_bm_daniel.bin",
        downloadUrl = KOKORO_HF_BASE + "voices/bm_daniel.bin",
        approxSizeBytes = 522_240L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "6b3194bbceffb746733cbc22c8f593dd44e401a71d53895a2dca891bc595a1e8",
    ),

    KOKORO_VOICE_AF_HEART(
        displayName = "Kokoro voice Heart",
        fileName = "kokoro_voice_af_heart.bin",
        downloadUrl = KOKORO_HF_BASE + "voices/af_heart.bin",
        approxSizeBytes = 522_240L,
        isRequired = false,
        preferredForTier = null,
        isGated = false,
        licenceUrl = KOKORO_LICENCE_URL,
        showInModelManagement = false,
        sha256 = "d583ccff3cdca2f7fae535cb998ac07e9fcb90f09737b9a41fa2734ec44a8f0b",
    );
    /**
     * Stable, single-sourced identifier for this model, used as the Room primary key in
     * `com.kernel.ai.core.memory.entity.ModelSettingsEntity`.
     *
     * Derived from the enum entry name in lowercase, e.g.:
     * - [GEMMA_4_E2B] → `"gemma_4_e2b"`
     * - [GEMMA_4_E4B] → `"gemma_4_e4b"`
     *
     * Never derive keys from [name] at call sites — always use this property.
     */
    val modelId: String get() = name.lowercase()

    /**
     * True for the asr4all speech model files. Their download needs the Terms of Use accepted first (#1998).
     */
    val requiresTermsAcceptance: Boolean get() = name.startsWith("ASR4ALL_")

    /**
     * True for downloads whose licence terms the app links to (#2049): the Gemma models (Gemma Terms of Use, listed in
     * TERMS.md) and the asr4all speech files. The Models screen shows the Terms link on their download rows.
     */
    val showsTermsOfUseLink: Boolean get() = requiresTermsAcceptance || name.startsWith("GEMMA_")
}

/** Absolute path to this model's file on app-specific external storage. Android deletes it on uninstall. */
fun KernelModel.localFile(context: Context): File {
    val modelsDir = context.getExternalFilesDir("models")
        ?: File(context.filesDir, "models") // fallback if external storage unavailable
    modelsDir.mkdirs()
    return File(modelsDir, fileName)
}

/** True if the model file exists and is non-empty. Bundled models are always considered downloaded. */
fun KernelModel.isDownloaded(context: Context): Boolean {
    if (isBundled) return true
    val file = localFile(context)
    return file.exists() && file.length() > 0
}
