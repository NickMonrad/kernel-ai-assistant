# ONNX Runtime options (#2245)

## Decision (30 Nov 2026)

Keep ONNX Runtime permanently, beside ExecuTorch. There is no convergence goal. Silero stays on ORT; a v6 upgrade is evaluated on ORT ([#2261](https://github.com/NickMonrad/kernel-ai-assistant/issues/2261)). The app is restricted to `arm64-v8a` and `x86_64` ([#2259](https://github.com/NickMonrad/kernel-ai-assistant/issues/2259)). One device test decides whether the eager ORT preload is still needed ([#2260](https://github.com/NickMonrad/kernel-ai-assistant/issues/2260)). The Silero ExecuTorch spike is dropped. Recorded in [ADR-0016](../adr/0016-onnx-runtime-retention.md). The sections below are the evidence.

Status: decided 30 Nov 2026 (owner). The decision is recorded in [ADR-0016](../adr/0016-onnx-runtime-retention.md) (accepted). This paper is the evidence behind it.

Baseline: `origin/main` at `f58c35c1a` (includes ADR-0016 and ADR-0017). Versions from `gradle/libs.versions.toml`: ONNX Runtime (ORT) 1.24.3; ExecuTorch 1.5.1; LiteRT 2.1.0; litertlm 0.19.1. sherpa-onnx 1.13.0 `noort-inflect` (`third_party/sherpa-onnx/`).

Sizes are in bytes unless marked MB (1 MB = 1,000,000 B). Labels: **[M]** measured here, **[C]** cited from a repo document or upstream source, **[E]** estimate, **[U]** unknown or not measured, **[INFERENCE]** a conclusion not yet checked.

## 1. Question

Should Jandal keep ORT beside ExecuTorch, or converge on ExecuTorch? Each option is judged on APK size per ABI, memory, start-up, maintenance, licences, and Play and 16 KB implications.

## 2. Summary

- **ORT cannot be removed while sherpa-onnx runs any ONNX model.** `libsherpa-onnx-jni.so` lists `libonnxruntime.so` as a needed library on all four ABIs [M, `readelf -d`]. The sherpa build verifier allows only system libraries and `libonnxruntime.so` [C, `scripts/sherpa-onnx-v1.13.0-inflect-build.md`]. The app loads sherpa STT models as `.onnx` files (`SherpaOnnxVoiceInputController.kt:1137–1138, 1204–1205, 1214`) and the Cori voice as `.onnx` (`SherpaOnnxVoiceOutputController.kt:621`) [M]. Removing ORT therefore means removing every sherpa ONNX use, including the default voice Cori (ADR-0012), not only the three direct ORT consumers.
- **Direct ORT consumers:** openWakeWord detector (Hey Jandal), Silero VAD (asr4all capture only), Inflect Micro TTS.
- **sherpa-onnx consumers:** Piper/VITS voices (Cori is the default on mid-range and flagship devices, ADR-0012), the Inflect phonemiser (eSpeak-ng inside the sherpa JNI), Whisper tiny.en (wake verifier and selectable STT), Paraformer and SenseVoice (STT catalogue).
- **Already on ExecuTorch without ORT:** asr4all (ADR-0001) and Kokoro (`KokoroEngine.kt`).
- **32-bit ABIs are a separate no-regret change.** LiteRT-LM and the memory module's native code ship only for arm64-v8a and x86_64 [M]. Chat and memory therefore cannot run on 32-bit devices today. ORT and sherpa do ship 32-bit libraries. An app-wide `abiFilters` change removes them from the universal, tester and PR APKs whatever is decided on ORT.
- **Licence posture is decided, not open here.** ADR-0017 (accepted) covers the GPLv3 speech components with a source bundle, Cori and Inflect in release builds, and the openWakeWord models on a non-commercial basis.
- **Recommendation (weakened from the first draft):** Option A, keep both runtimes, plus the `abiFilters` change now. Staged convergence on ExecuTorch is a hypothesis. Its only concrete first test is a Silero VAD model upgrade, which does not remove ORT from the APK.
- **No-regret candidate C3:** the eager ORT preload at `KernelAIApplication.kt:126` may be deletable. It needs one device test first. Start-up effect not measured.
- **Owner decisions:** section 10.

## 3. Sources

Repo (`origin/main` `f58c35c1a` unless noted):
- Issue #2245 body; #2007 ORT dependency map (`00025895`, closed 23 Nov).
- ADR-0001 (`0001-executorch-shared-runtime.md`), ADR-0011 (`0011-wake-word-openwakeword-whisper-verifier.md`), ADR-0012 (`0012-tts-engines-and-cori-default.md`), ADR-0014 (`0014-clean-room-asr4all-engine.md`), ADR-0016 (`0016-onnx-runtime-retention.md`, accepted 30 Nov 2026), ADR-0017 (`0017-licence-position.md`, accepted).
- `docs/architecture/executorch-runtime.md` (APK measurements of 21 Nov at `00025895`; thread pool; native error paths).
- `docs/VOICE_MODEL_ATTRIBUTION.md`; `docs/legal/wakeword-licence-review.md`.
- `docs/evidence/1557-executorch/README.md` (Inflect vs Kokoro timings and VmHWM; S23U; debug lanes).
- `docs/evidence/wake-verifier/README.md` (verifier verdicts; #1982; #1439).
- `app/src/main/assets/legal/` (ORT, ExecuTorch and sherpa third-party notices).
- Source inputs: `third_party/sherpa-onnx/sherpa-onnx-v1.13.0-inflect-source-inputs.tar.gz` (eSpeak-ng f6fed6c COPYING; piper-phonemize 78a788e LICENSE.md).

Upstream (checked online):
- ExecuTorch `torch_pin.py` at tag v1.5.1: `TORCH_VERSION = "2.14.0"` [C].
- ExecuTorch `examples/models/silero_vad/` at tag v1.5.1: `export_silero_vad.py` (eager re-implementation loaded from an official `silero_vad.jit`; XNNPACK or portable backend), C++ runners, README (MIT; ~1.2 MB `.pte` with XNNPACK; 576-sample input = 512 samples plus 64 context; LSTM state `(2, 1, 128)`) [C]. The v1.5.1 script and README state no version. Main pins v6.2.2: `export_silero_vad.py` checks the JIT SHA-256 against v6.2.2 (lines 40, 102) and the README clones `v6.2.2` (line 56); merged via pytorch/executorch#25756 on 27 Nov. Main's architecture is unchanged from v1.5.1 (576-sample input, state `(2, 1, 128)`) [C].
- ExecuTorch `examples/models/whisper/README.md` at tag v1.5.1: `make whisper-cpu`, `make whisper-cuda` and `make whisper-metal` targets; export recipes documented for CUDA and Metal via optimum-executorch; the Android demo app is an external link [C].
- optimum-executorch `README.md` (main): Whisper listed as a supported ASR model; XNNPACK is the CPU backend and CoreML the Apple GPU backend; no Whisper-specific Android recipe [C].
- openWakeWord release `v0.5.1` assets: `melspectrogram.tflite`, `embedding_model.tflite`, `silero_vad.onnx`, and wake-word `.onnx` and `.tflite` files [C, GitHub API]. The app's `melspectrogram.onnx` and `embedding_model.onnx` are byte-identical to the release `.onnx` files (sha256 `ba2b0e0f…` and `70d16429…`; attribution line 9) [M]. The release `.tflite` files come from the same release; they are not yet tested against the `.onnx` graphs (section 8, B2).
- sherpa-onnx issue #3731 ("Remove espeak-ng and piper-phonemize") and release `v2.0.0`; k2-fsa FAQ on v1.x to v2.x migration (`--vits-data-dir`) [C].
- Android NNAPI: deprecated in Android 15 (NDK API); the Neural Networks HAL remains supported [C, developer.android.com NNAPI migration guide; source.android.com].
- ORT custom build docs (`onnxruntime.ai/docs/build/custom.html`): reduced operator config and ORT-format models [C].

Artefacts:
- Release AAB `app-release.aab`, 155,907,188 B [M]. Provenance **unverified**: its mtime is 2026-11-13 20:12 +1000, earlier than commit `6febef532` (2026-11-14 13:05 +1000), which is the HEAD of the `happy-swirles` worktree that holds it. The AAB was not built from that commit, and its source commit is unknown [U]. It contains ORT and the inflect sherpa JNI and no ExecuTorch. Its `.so` sizes match the Gradle-cached AARs [M].
- Gradle-cached AARs: ORT 1.24.3 (40,948,335 B), ExecuTorch 1.5.1 (7,584,141 B), fbjni 0.7.0, sherpa `noort-inflect` (35,904,895 B), litertlm-android 0.19.1 [M].
- bundletool 1.18.3 `build-apks` and `get-size total` (no keystore; size only) [M].

## 4. Consumers

| Consumer | ORT use (file:line) | ExecuTorch path | Effort | Parity and risk | Blockers |
|---|---|---|---|---|---|
| openWakeWord detector, Hey Jandal (ADR-0011). Graphs in `app/src/main/assets/models/wakeword/`: `melspectrogram.onnx` 1,087,958 B, `embedding_model.onnx` 1,326,578 B, `hey_jandal.onnx` 205,430 B | `core/voice/.../OnnxWakeWordDetector.kt`: sessions created in `start()` (from line 559; `setIntraOpNumThreads(1)` at 698–703); NNAPI EP `addNnapi(CPU_DISABLED)` at 705 | No published `.pte` [U]. | Medium to large. | High. `WakeWordFeaturePipelineParityTest.kt` and `WakeWordClassifierModelTest.kt` run ORT on the JVM against `parity_reference.json` (generated by the openwakeword 0.4.0 Python package; the app's ONNX graphs are the v0.5.1 release files). Fast-path threshold 0.75 (ADR-0011). #1669 (OpenWakeWord V5 retrain, open) will replace `hey_jandal.onnx` and the parity reference. | Licence: CC BY-NC-SA 4.0 on a non-commercial basis (ADR-0017). Retrain #1669 first. |
| Silero VAD v4 (`silero_vad.onnx`, 643,854 B; MIT, k2-fsa export) | `core/voice/.../SileroVad.kt`: `OnnxTensor` run ~59–63; factory and load 79–88; `h` and `c` state `[2,1,64]`; 512-sample frames; thresholds 0.5 / 0.35 (74–77) | ExecuTorch's Silero export (v1.5.1) is a **different architecture**: 576-sample input (64 samples of context), LSTM state `(2,1,128)`, ~1.2 MB `.pte` [C]. | Small graph, but a model upgrade: input shape, state size, threshold retune, endpointing. | Per-frame probability parity with v4 cannot pass with the upstream export. Validation must be endpointing and utterance behaviour on the asr4all fixtures. | Used only by `Asr4allVoiceInputController.kt:206, 257–263`, which already runs ExecuTorch. Loaded once and kept for the controller lifetime. |
| Inflect Micro TTS (`duration.onnx` ~7.7 MB, `decode.onnx` ~32 MB, approximate, downloaded; Apache-2.0 export) | `core/voice/.../InflectMicroOnnxRunner.kt`: sessions 211–214; per-call `RunOptions` cancel at 218–228 (`runCancellable`) | Kokoro is the ExecuTorch TTS precedent (`KokoroEngine.kt`). No published Inflect `.pte` [U]. | Large. | High. Audio parity. Speed: Inflect RTF ~0.24 (ORT) vs Kokoro RTF 0.70–0.94 (ExecuTorch) [C, #1557]. The mid-graph cancel has no verified ExecuTorch equivalent; `KokoroEngine.kt:18–19` says a native run cannot be interrupted [C]. | Phonemiser needs sherpa (ORT). |
| Inflect phonemiser (eSpeak-ng inside the sherpa JNI) | `core/voice/.../InflectPhonemizer.kt:61–62` (`loadLibrary("onnxruntime")`, then `sherpa-onnx-jni`); `nativePhonemize` from the patched sherpa JNI (`scripts/sherpa-onnx-v1.13.0-inflect.patch`) | None in tree. Kokoro's phonemiser is not an eSpeak replacement [C]. | Large. | High. | sherpa JNI requires ORT. eSpeak-ng GPL-3.0-or-later, statically linked (`sherpa-onnx-1.13.0-inflect-third-party-notices.txt`, lines 12, 16). Licence posture: ADR-0017. |
| Piper/VITS TTS, default voice Cori (sherpa `OfflineTts`, ADR-0012) | ORT preloaded for sherpa at `SherpaOnnxVoiceOutputController.kt:344–358` (reflection) | None. Piper ExecuTorch export not checked [U]. | Large. | High. | Needs sherpa, so needs ORT. Cori is the default on mid-range and flagship devices (ADR-0012). CoriHigh is release-visible since #2024 (`VOICE_MODEL_ATTRIBUTION.md`). |
| Whisper tiny.en wake verifier and selectable STT (sherpa) | Wake verifier: `SherpaOnnxVoiceInputController.kt:799` (`ensureWakeWhisperRecognizerBlocking`). Encoder and decoder names at 1201–1205. | ExecuTorch's Whisper example has a CPU build target (`make whisper-cpu`) and documented CUDA and Metal exports. No Android XNNPACK export is documented [C]. Needs a mel preprocessor `.pte`, decode loop and tokeniser. | Large. | High. The verifier is the only catalogue model that recognises the fixed wake phrase (#1439, `SherpaOnnxVoiceInputController.kt:122`). | sherpa (ORT). The ExecuTorch-side verifier already tried, asr4all, failed: 7–8% genuine acceptance on host and 9–10% on the S21 (`docs/evidence/wake-verifier/README.md`, line 31). That evidence also lists a sherpa-onnx KWS Zipformer candidate (ORT-linked), not adopted. |
| Paraformer and SenseVoice (sherpa STT catalogue) | `SherpaOnnxVoiceInputController.kt:1137–1141` (Paraformer config only); `SherpaSttModelSpec.kt` | None. | Large each. | High. | sherpa (ORT). FunASR model licence (`VOICE_MODEL_ATTRIBUTION.md`). Not the default STT: asr4all is. |

Not ORT consumers: asr4all (ExecuTorch 1.5.1, XNNPACK INT8; `Asr4AllBackend.kt` 27–29; ADR-0001) and Kokoro (ExecuTorch; `KokoroEngine.kt`; `.pte` from `software-mansion/Kokoro-82M-ExecuTorch`, Apache-2.0 per the Hugging Face card, `VOICE_MODEL_ATTRIBUTION.md` line 62; the ported code is MIT).

Test-only ORT: `testImplementation(libs.onnxruntime)` (`core/voice/build.gradle.kts:70`) for the parity tests above.

LiteRT is already in the app: `libs.litert` 2.1.0 (`gradle/libs.versions.toml:45`), used by `LiteRtEmbeddingEngine.kt` (`org.tensorflow.lite.Interpreter`) and `core/skills`. A LiteRT path needs no new runtime.

## 5. Size

### 5.1 Baseline and 32-bit ABIs

Universal APK file size (sideload) [C, `executorch-runtime.md`, 21 Nov, `00025895`]: 234,147,970 B before the ExecuTorch module, 255,726,222 B after. The bundletool figure below is a different quantity.

Per-ABI Play download, bundletool 1.18.3 on the `happy-swirles` AAB, default mode, one device spec per ABI (sdk 35, density 420) [M]:

| ABI | Download (B) | Download (MB) |
|---|---|---|
| arm64-v8a | 48,013,676 | 48.0 |
| x86_64 | 51,928,054 | 51.9 |
| armeabi-v7a | 32,814,992 | 32.8 |
| x86 | 35,775,370 | 35.8 |

Universal APK estimate from bundletool: 101,196,155 B [M, but a compressed bundletool estimate, not a file size]. It does not reconcile with the 234 MB universal file figure [U]; use the file figure for sideload size.

32-bit native libraries in the AAB [M]: armeabi-v7a and x86 each contain ORT, ORT4j, the sherpa JNI, and two androidx libraries (`libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`). Neither contains LiteRT-LM, LiteRT or the memory and voice modules' native code. Raw totals:
- ORT + sherpa JNI + ORT4j, 32-bit: 57,588,232 B (armeabi-v7a 21,520,764; x86 36,067,468).
- All 32-bit native entries, including androidx: 57,614,332 B.

The deflate estimate for ORT + sherpa JNI, 32-bit, is about 23.4 MB [E: 10.26 MB armeabi-v7a, 13.17 MB x86].

ABI coverage [M]: `litertlm-android-0.19.1.aar` has `jni/` for arm64-v8a and x86_64 only. `core/memory/build.gradle.kts:17–18` and `core/voice/build.gradle.kts:24–26` already set `abiFilters` to those two ABIs. The app module (`app/build.gradle.kts`) sets no `abiFilters`, so its universal, tester and PR APKs carry the 32-bit ORT and sherpa libraries. Chat and memory cannot run on 32-bit devices today. The wake and TTS libraries exist for 32-bit, but running them there was not tested [U].

### 5.2 Native library sizes per ABI

Raw values are installed sizes of the `.so` files [M]. Deflate values are estimates [E]: zlib level 9 over the raw `.so`. The estimate was checked against the 21 Nov ExecuTorch Play delta (section 5.2, below). Treat as ±5%.

| ABI | ORT `libonnxruntime.so` raw | ORT deflate est. | `libonnxruntime4j_jni.so` raw | sherpa `libsherpa-onnx-jni.so` raw | sherpa deflate est. | ORT + ORT4j + sherpa raw | ORT + sherpa deflate est. |
|---|---|---|---|---|---|---|---|
| arm64-v8a | 25,831,632 | 9.38 MB | 83,432 (AAB) | 4,423,528 | 1.79 MB | 30,338,592 | 11.2 MB |
| x86_64 | 31,316,520 | 11.15 MB | 80,592 (AAB) | 4,853,664 | 2.02 MB | 36,250,776 | 13.2 MB |
| armeabi-v7a | 18,356,244 (AAB) | 8.58 MB | 55,056 (AAB) | 3,109,464 (AAB) | 1.68 MB | 21,520,764 | 10.3 MB |
| x86 | 31,046,856 (AAB) | 11.20 MB | 76,436 (AAB) | 4,944,176 (AAB) | 1.97 MB | 36,067,468 | 13.2 MB |

All ORT, ORT4j and sherpa cells in the tables above come from the AAB (`unzip -l`, uncompressed sizes; arm64-v8a and x86_64 checked against the AAB). The x86 ORT AAR copy is 8 bytes larger (31,046,864 B). ExecuTorch figures come from the AAR, as labelled.

ExecuTorch 1.5.1 (AAR, for comparison; arm64-v8a and x86_64 only) [M]:

| ABI | `libexecutorch.so` raw | Deflate est. | Measured Play delta (21 Nov, `executorch-runtime.md`) |
|---|---|---|---|
| arm64-v8a | 9,057,072 | 3.25 MB | +3.38 MB download; installed +9,234,072 B = `libexecutorch.so` 9,057,072 + `libfbjni.so` 177,000 |
| x86_64 | 12,054,472 | 4.17 MB | +4.30 MB download; installed +12,227,424 B = `libexecutorch.so` 12,054,472 + `libfbjni.so` 172,952 |

Like-for-like check: the Play download delta also includes release dex, +104,624 B compressed [C]. The arm64 estimate plus that dex is 3.36 MB against the measured +3.38 MB, under 1%. `libfbjni.so` was not deflated here, so the check excludes that term.

### 5.3 16 KB page alignment

Measured with `readelf -lW` (PT_LOAD Align column) [M]:
- ORT 1.24.3 `libonnxruntime.so`: 0x4000 on all four ABIs.
- sherpa `libsherpa-onnx-jni.so`: 0x4000 on all four ABIs.
- ExecuTorch `libexecutorch.so`: 0x4000 on arm64-v8a and x86_64 (and `libfbjni.so`, per `executorch-runtime.md`).

Nothing in this set is a 16 KB blocker. The repo check script was not run on these artefacts.

### 5.4 Estimates for each option

APK deltas for arm64-v8a unless stated [E]:
- App-wide `abiFilters` to arm64-v8a and x86_64: −57.6 MB raw from the universal, tester and PR APKs (AAB totals); about −23.4 MB deflate for ORT and sherpa [E]. No change to arm64-v8a or x86_64 downloads. Effect on Play delivery to 32-bit-only devices: [U], not checked against Play policy.
- Silero VAD to the upstream ExecuTorch export: about +0.6 MB (`.pte` ~1.2 MB vs the 643,854 B `.onnx`) [C, export README]. ORT stays, so no library is removed.
- Remove ORT and its JNI glue: about −11.2 MB download. Only possible if sherpa's ONNX use is removed too (section 8).
- Remove ORT with sherpa rebuilt without ONNX: not possible while Cori (sherpa VITS) remains. Not sized.
- ExecuTorch: already in the app; no change in this paper.

Model download size (not APK size):
- Silero VAD: bundled in the APK, so a model change ships in the APK with no separate download [M, `SileroVad.kt` loads from assets].
- Inflect, Kokoro, Cori: downloaded on demand. Kokoro ~348 MB; Cori ~116 MB [C, `VOICE_MODEL_ATTRIBUTION.md`]; Inflect ~40 MB (approximate, section 4).
- Any `.pte` replacing a downloaded `.onnx` is a new download for existing users. Its size is [U], except Kokoro's and the Silero export's.

## 6. Memory and start-up

Cited, not re-measured:
- asr4all (#1988, ADR-0001): ExecuTorch vs ORT with WER equal. Memory 34–57% lower on ExecuTorch. Compute 1.2–3× faster. Load 1.4–5× faster. ORT tuned recovered only 1.04–1.27× throughput. This covers the asr4all engine only, not the wake or VAD path.
- Inflect (ORT) vs Kokoro (ExecuTorch), #1557 README: Inflect peak VmHWM ~1.02–1.04 GB, RTF ~0.24, first chunk ~2.5 s. Kokoro VmHWM ~1.29–1.32 GB, RTF 0.70–0.94, first chunk ~2.5–3.1 s. Process-level numbers from debug lanes, not ORT-isolated, not like-for-like. The README declines a memory comparison because E4B residency was not controlled.

Not measured [U]:
- ORT memory for openWakeWord, Silero VAD, or the sherpa Whisper verifier.
- Start-up cost of the eager `loadLibrary("onnxruntime")` at `KernelAIApplication.kt:126`, and whether it is redundant (section 8, C3).
- Cold start with and without ORT loaded.

### 6.1 Shared thread-pool hazard

ExecuTorch has one XNNPACK thread pool per process. Each `Module` load resets it to the requested count, and each `LlmModule` construction resets it to (performant cores − 1). Changing the count while another model is open is a use-after-free, because each loaded XNNPACK delegate keeps the raw pointer it captured at init [C, `executorch-runtime.md` lines 90–105; `backends/xnnpack/runtime/XNNCompiler.cpp`]. `ExecuTorchThreadPool` enforces one count while any model is open and throws `IllegalStateException` on a conflicting load [C].

Consequences for this decision:
- ORT has its own pool. The wake detector (`OnnxWakeWordDetector.kt:698–703`) and Silero (`SileroVad.kt`) both use one intra-op thread, and both stay loaded for a long time.
- Moving either to ExecuTorch puts its load through `ExecuTorchThreadPool`. The always-on wake detector would then pin the thread count for asr4all, Kokoro and the LLM (#1755) for as long as it runs.
- Native error paths abort or hang rather than throw (`executorch-runtime.md` 67–88). In an always-on service this matters more than in a foreground task.

## 7. Maintenance, licences, platform

- **ORT 1.24.3:** MIT (`app/src/main/assets/legal/onnxruntime-1.24.3-licence.txt`, first line "MIT License"). Notices in `onnxruntime-1.24.3-third-party-notices.txt`.
- **ExecuTorch 1.5.1:** BSD-3 (`executorch-1.5.1-licence.txt`). Torch pin 2.14.0 (`torch_pin.py` at v1.5.1). ADR-0001: "Nothing may add a second ExecuTorch artifact or version." A Silero move on ExecuTorch uses the same `libexecutorch.so`, so it adds no artifact.
- **ExecuTorch and Armv8.2:** the 1.5.1 arm64 library is built with `-march=armv8.2-a+dotprod` from its LLM custom ops and raises SIGILL on Armv8.0 CPUs without LSE atomics [C, `executorch-runtime.md` 110–113; pytorch/executorch#25162]. Each step must be judged separately (section 8). asr4all already loads `libexecutorch.so`, so it already needs Armv8.2+ on arm64 [INFERENCE from the shared library; not checked on an Armv8.0 device].
- **NNAPI:** deprecated in Android 15 (NDK API) [C]. minSdk is 35, so the deprecation applies to every supported device, although the HAL still works. The wake detector's NNAPI path (`OnnxWakeWordDetector.kt:705`) runs on a deprecated API. Its benefit is not measured [U].
- **sherpa-onnx:** Apache-2.0 (`sherpa-onnx-1.13.0-inflect-third-party-notices.txt`, line 11).
- **eSpeak-ng f6fed6c:** GPL-3.0-or-later (`COPYING` in the source inputs; statically linked into the sherpa JNI per the notices, line 16). Licence posture: ADR-0017 (accepted). The obligation exists in the current app whatever the runtime decision.
- **piper-phonemize 78a788e:** MIT (`LICENSE.md`).
- **Licence posture (decided):** ADR-0017 (accepted) records the GPLv3 speech components in release builds with a source bundle; Cori and Inflect restored to release builds (#2024); and Hey Jandal's openWakeWord models (CC BY-NC-SA 4.0) accepted on a non-commercial basis (#2025). A commercial release would need a different wake-word model and a replacement for eSpeak (ADR-0017; #1473 tracks sherpa 2.x, which removes the bundled eSpeak but not the text-to-phoneme need, section 7). These are not runtime decisions and are not re-opened here.
- **sherpa 2.0:** sherpa-onnx issue #3731 and release `v2.0.0` remove the bundled espeak-ng and piper-phonemize [C]. In v2.0.3, `--vits-data-dir` reads "Deprecated. Ignored since v2.0.0: espeak-ng is no longer used. Use --vits-lexicon ..." (`sherpa-onnx/csrc/offline-tts-vits-model-config.cc:19–21`) [C]. Cori (VITS) therefore loses eSpeak text-to-phoneme on 2.x. It needs a lexicon, which cannot cover arbitrary words, or an outside phonemiser (C2: standalone eSpeak-ng, GPL-3.0-or-later, back in the app). Jandal is on v1.13.0; #1473 (migration) is open. sherpa 2.x still builds against ORT: `CMakeLists.txt:560` (v2.0.3) includes `onnxruntime` unconditionally [C]. The "sherpa without ORT" scenario is ruled out at v2.0.3.
- **Maintenance:** Option A keeps two runtimes, two pickFirst and keep-rule sets (`app/build.gradle.kts` pickFirsts around 298–302 and excludes around 309; keep list 364–395), two model pipelines, and two parity regimes. Each direct migration removes one ORT session but adds an export pipeline and a parity test.

## 8. Options

### A. Keep both; add `abiFilters`; measure C3 before changing the load

- **Size (arm64):** unchanged. ORT + sherpa JNI ~30.3 MB raw, ~11.2 MB download (estimate). ExecuTorch +9.06 MB raw.
- **32-bit:** add app-wide `abiFilters` to arm64-v8a and x86_64 (C4). Removes 57.6 MB raw of 32-bit native code from the universal, tester and PR APKs [M].
- **Memory:** unchanged. Two runtimes and two thread pools remain.
- **Start-up:** ORT is loaded eagerly at process start (`KernelAIApplication.kt:126`). Cost not measured.
- **Maintenance:** lowest effort, and no new export pipelines. Two runtimes indefinitely.
- **Licences:** unchanged (ORT MIT, ExecuTorch BSD-3, sherpa Apache-2.0, eSpeak GPL-3.0-or-later per ADR-0017).
- **16 KB:** all libraries aligned at 0x4000.
- **Verdict:** the evidence supports this as the operating state.

### B. Converge on ExecuTorch, staged (hypothesis)

Each step has its own gate. A step that fails keeps ORT for that consumer. Only step 1 has a concrete first test. The rest depends on the owner's answer on Cori (ADR-0012) and on the wake-word model after #1669.

1. **Silero VAD v4 → upstream ExecuTorch export (model upgrade).** The export exists [C], but is a different architecture. Required app changes: 576-sample input (512 frames plus 64 samples of context), state `(2,1,128)` instead of `h`/`c` `[2,1,64]`, a new threshold pair (0.5 / 0.35 is tuned to v4), and an endpointing gate. Gate: endpointing (speech start and end, false cuts, latency) on the asr4all fixtures and the asr4all voice tests. Per-frame parity with v4 is not a valid gate; it cannot pass. Gain: one ORT consumer removed from the asr4all path. No APK size gain, because ORT stays for sherpa. Memory and start-up effect not measured. Licence: MIT, unchanged [C, ExecuTorch README].
2. **openWakeWord → LiteRT or ExecuTorch, after the #1669 retrain.** LiteRT is already in the app (section 4). The app's `melspectrogram.onnx` and `embedding_model.onnx` are byte-identical to the v0.5.1 release files [M], and the same release publishes `melspectrogram.tflite` and `embedding_model.tflite` [C]. Numerical `.tflite`-vs-`.onnx` parity is untested. Converting `hey_jandal` to TFLite or `.pte` is [U]. Gate: `.tflite` against `.onnx` outputs on the same inputs, the parity tests against `parity_reference.json`, the 0.75 fast-path threshold, and wake accuracy on the existing fixtures. Dropping NNAPI (deprecated, section 7) is part of the change. The licence is unchanged (CC BY-NC-SA 4.0, ADR-0017). ORT runs on Armv8.0 devices today; an ExecuTorch wake path would not (section 7), so this step needs the support-matrix decision before it ships.
3. **Inflect Micro → ExecuTorch.** Gate: quantised export with RTF at or below ~0.24 and audio parity, and a cancel path equal to the current mid-graph cancel (`InflectMicroOnnxRunner.kt:218–228`), which no ExecuTorch path verified here has. Clearing only Kokoro's 0.70–0.94 band is not enough. The phonemiser still needs sherpa, so ORT stays.
4. **sherpa STT (Whisper verifier and engine, Paraformer, SenseVoice).** The verifier question is partly answered already: asr4all was tried as the verifier and failed (section 4). Whisper on ExecuTorch needs a mel preprocessor, decoder loop and tokeniser. The Android app linked from the ExecuTorch README is external and was not checked. Large effort. Paraformer and SenseVoice can be dropped rather than ported (C5).
5. **Piper TTS (Cori) → ExecuTorch or a replacement voice.** Blocked by ADR-0012. Cori is the default on mid-range and flagship devices. Kokoro, the only ExecuTorch voice, has RTF 0.70–0.94 against Inflect's ~0.24 on ORT, and more memory (VmHWM ~1.29–1.32 GB vs ~1.02–1.04 GB; cited, not like-for-like, #1557). Piper's RTF was not measured [U]. A Piper ExecuTorch export is [U]. Without a voice the owner accepts as Cori's replacement, sherpa's ONNX TTS cannot be removed, so ORT cannot be removed either.
6. **Phonemiser and eSpeak.** Needs a standalone phonemiser (C2) or a sherpa 2.x path that gets text-to-phoneme for Cori without eSpeak (section 7). sherpa 2.x still builds against ORT. Only after steps 4 and 5 can ORT be removed.

- **Size at end state (arm64):** about −11.2 MB download, if sherpa and all its ONNX use are gone (estimate).
- **Memory:** ExecuTorch lower for asr4all (cited). Other consumers not measured.
- **Start-up:** asr4all load 1.4–5× faster on ExecuTorch (cited). Overall start-up not measured.
- **Maintenance:** one runtime and one export pipeline at the end state. Until then, two runtimes plus a growing set of parity tests.
- **Licences:** removes the ORT MIT notice. eSpeak GPL remains while the phonemiser is in the app (ADR-0017).
- **Blockers:** Cori (ADR-0012); Armv8.0 support (section 7); ExecuTorch export feasibility for six of seven consumers [U]. 32-bit ABIs are not a blocker (section 5.1).

### C. Other options

- **C1. Reduced-operator ORT build.** ORT documents a reduced operator config and ORT-format models [C]. Size gain not measured. sherpa's operator set is unknown, so this helps only the direct consumers. Not recommended unless Option A persists.
- **C2. Standalone phonemiser (no sherpa).** The phonemiser needs only eSpeak-ng and piper-phonemize, both in the source inputs (GPL-3.0-or-later and MIT). A standalone JNI library, built the way Kokoro's phonemiser already is, would take sherpa out of the Inflect phonemiser path [C, Kokoro build pattern in `core/voice/src/main/cpp/CMakeLists.txt`]. It does not remove ORT while Cori needs sherpa. Feasibility not verified. Spike, not a plan.
- **C3. Defer or delete the eager ORT load.** `KernelAIApplication.kt:126` loads `libonnxruntime.so` at every process start. The lines (124–126) were added in `e969d15e8` (#984, 29 May) [M, git blame]. Their comment says sherpa's `OfflineTts.<clinit>` fails if ORT is not loaded first.
  - Where ORT is already loaded before its first use: the wake detector creates ORT sessions in `OnnxWakeWordDetector.start()` when capture starts from `WakeWordService` (`WakeWordService.kt:1486`). With Hey Jandal on, ORT therefore loads when the service starts capture, not at process start. C3 helps only with the wake word off.
  - The sherpa output controller preloads ORT at `SherpaOnnxVoiceOutputController.kt:349`, and the phonemiser at `InflectPhonemizer.kt:61`. The sherpa input controller (`SherpaOnnxVoiceInputController.kt`) has no ORT preload of its own.
  - [INFERENCE] The sherpa JNI declares `libonnxruntime.so` as a needed library on all four ABIs, and minSdk is 35. The linker should then load ORT when the JNI loads. If so, all three preloads, including `KernelAIApplication.kt:126`, are redundant and C3 becomes a deletion. The #984-era failure may predate the current DT_NEEDED entry [U]. One device test decides it (section 12).
- **C4. App-wide `abiFilters` to arm64-v8a and x86_64.** Set in the app module, not per library. No device that runs chat or memory today loses anything (section 5.1). Independent of the ORT decision. Recommended now.
- **C5. Remove consumers instead of porting them.**
  - Drop Paraformer and SenseVoice from the STT catalogue. asr4all is the default STT. This removes two sherpa STT consumers, but sherpa stays while Cori needs it.
  - Retire the opt-in Inflect Micro voice instead of porting it. This removes one direct ORT consumer. It does not remove sherpa: the Inflect phonemiser goes, but Piper (Cori) still uses sherpa.
  - Neither option removes ORT while Cori remains. Removing Cori is a product decision that ADR-0012 would need to revisit.

## 9. Recommendation

- **Now:** Option A. Add app-wide `abiFilters` (C4). Both are no-regret and independent of the ORT question.
- **Measure before changing:** C3, with one device run (section 12). If the linker loads ORT on its own, delete the preloads instead of deferring them.
- **Dropped 30 Nov 2026:** staged convergence on ExecuTorch (Option B), including its first step, the Silero ExecuTorch spike (B1). The owner keeps ORT (ADR-0016). The Silero v6 upgrade is evaluated on ORT instead ([#2261](https://github.com/NickMonrad/kernel-ai-assistant/issues/2261)).
- **ADR-0016 (accepted 30 Nov 2026):** ORT is kept permanently, with no convergence goal. The owner decision and its reasons are in that ADR. This paper does not change ADR-0016 or any code.

## 10. Owner decisions

1. **App-wide `abiFilters` to arm64-v8a and x86_64.** Outcome: approved 30 Nov 2026; not yet implemented (#2259). Once applied, it removes 57.6 MB raw of 32-bit native code from the universal, tester and PR APKs. No 32-bit device can run chat or memory today.
2. **Silero VAD upgrade spike** (B1). Outcome: dropped 30 Nov 2026. No ExecuTorch spike. The Silero v6 upgrade is evaluated on ORT instead (#2261).
3. **C3 device test.** Outcome: approved 30 Nov 2026 (#2260); not yet run.
4. **Cori (ADR-0012).** Outcome: open. The 30 Nov decision keeps ORT regardless, so Cori no longer gates ORT retention. A move away from sherpa TTS would still need a voice the owner accepts as Cori's replacement.
5. **Not decisions in this paper.** Outcome: unchanged. Licence posture (ADR-0017, accepted); the openWakeWord commercial path (ADR-0017, not decided); the #1669 retrain (PR #2236 branch; no candidate adopted).

## 11. Evidence that would change the recommendation

- Silero endpointing on the asr4all fixtures is worse than v4 → keep v4 on ORT (Option A for that consumer).
- Device test shows the linker does not load ORT via DT_NEEDED → keep the preload; C3 is a deferral only.
- The "sherpa without ORT" scenario is ruled out at v2.0.3 (`CMakeLists.txt:560` includes `onnxruntime` unconditionally). A future sherpa release could change this; not an option now. ORT removal therefore depends on Cori's replacement (ADR-0012), not on ExecuTorch.
- A non-eSpeak phonemiser with parity, or a standalone phonemiser (C2) → sherpa leaves the phonemiser path, but ORT stays while Cori needs sherpa.
- A replacement voice for Cori on ExecuTorch with RTF and memory the owner accepts → Option B step 5 becomes possible.
- Inflect quantised export does not reach RTF ~0.24 with audio parity → keep Inflect on ORT.
- Measured ORT memory or start-up cost is large (not measured today) → raise the priority of C3 (B1 dropped 30 Nov 2026).
- Play delivery to 32-bit-only devices is material → revisit C4 (not checked).

## 12. Device checks (follow-ups, not run)

No device runs were made for this paper. Suggested follow-ups, on S23U (primary) and S21 (second device), using explicit `adb -s` serials:
- C3: cold start (`am start -W`, 10 runs) with the current preload and with it removed; then first STT and first TTS use with it removed. Whether sherpa loads without the preload settles the linker question.
- ~~Process VmHWM with Silero on ORT vs the ExecuTorch export during an asr4all session.~~ Dropped 30 Nov 2026 with B1.
- Silero endpointing on device against the v4 baseline, on the asr4all fixtures.
- Wake-word fast-path and verifier results on device after any change to openWakeWord.

## 13. Not measured or no source found

- ORT memory and start-up per consumer.
- ExecuTorch exports for openWakeWord, Inflect, Piper (Cori), Whisper (Android, XNNPACK), Paraformer, SenseVoice. Only the Silero export (a different architecture from v4; v1.5.1 states no version, main pins v6.2.2) and the Whisper README (CUDA and Metal exports, CPU build target) were found.
- Whether `hey_jandal` converts to TFLite or `.pte`.
- sherpa 2.x text-to-phoneme for Cori without eSpeak (a lexicon or outside phonemiser on 2.x): not tested. sherpa JNI size without ONNX: not measured.
- Play per-ABI effect of dropping 32-bit ABIs.
- The AAB's source commit (its mtime predates `6febef532`).
- Armv8.0 device share.
- Whether `KernelAIApplication.kt:126` affects cold start, and whether it is redundant.
- Reconciliation of the universal APK file size (234–256 MB, 21 Nov) with the bundletool estimate (101 MB).
- Piper RTF and memory on device.
