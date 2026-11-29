# ONNX Runtime options (#2245)

Status: options paper for the owner. It is not an ADR. ADR-0016 (`docs/adr-backfill` branch, status proposed) is for the owner to rewrite as accepted or superseded.

Baseline: `main` at `68058fcec`. ONNX Runtime (ORT) 1.24.3 (`gradle/libs.versions.toml:46`). ExecuTorch 1.5.1 (`gradle/libs.versions.toml:50`). sherpa-onnx 1.13.0 `noort-inflect` AAR (`third_party/sherpa-onnx/`).

Sizes are in bytes unless marked MB (1 MB = 1,000,000 B). Each number is labelled as measured, cited, or estimate.

## 1. Question

Should Jandal keep ORT beside ExecuTorch, or converge on ExecuTorch? Each option is judged on APK size per ABI, memory, start-up, maintenance, licences, and Play and 16 KB implications.

## 2. Summary

- **ORT cannot be removed while any sherpa-onnx consumer remains.** The sherpa JNI library lists `libonnxruntime.so` as a required library (`readelf -d`, arm64 `libsherpa-onnx-jni.so`: `NEEDED libonnxruntime.so`). The sherpa build verifier also requires that only system libraries and `libonnxruntime.so` appear (`scripts/sherpa-onnx-v1.13.0-inflect-build.md`). So ORT removal is gated on sherpa, not on the three direct ORT consumers alone.
- **Direct ORT consumers:** openWakeWord detector, Silero VAD, Inflect Micro TTS.
- **sherpa-onnx consumers (ORT-linked):** Piper/VITS voice, Inflect phonemiser (eSpeak-ng via sherpa JNI), Whisper tiny.en wake verifier and engine, Paraformer, SenseVoice.
- **Already on ExecuTorch, no ORT:** asr4all (ADR-0001) and Kokoro (`KokoroEngine.kt`).
- **Recommendation:** Option B (staged convergence) as the direction, with Option A as the operating state until each gate passes. Start with Silero VAD, the smallest direct consumer, which already sits beside an ExecuTorch runtime. Do not remove ORT until zero consumers remain.
- **No-regret change (C3):** `KernelAIApplication.kt:126` loads `libonnxruntime.so` at every process start. Defer it to the first sherpa or ORT use. Start-up effect not measured.
- **Owner decisions needed:** (1) 32-bit ABIs, because ExecuTorch 1.5.1 ships only arm64-v8a and x86_64; (2) whether to fund a spike on a sherpa build without ONNX; (3) the licence status of Piper voices (#1263) and openWakeWord (CC BY-NC-SA 4.0), which block releasable use independent of runtime.

## 3. Sources

Repo (main `68058fcec` unless noted):
- Issue #2245 body; #2007 ORT dependency map (main `00025895`).
- ADR-0001, ADR-0011, ADR-0012 (accepted); ADR-0016 (`origin/docs/adr-backfill`, proposed).
- `docs/architecture/executorch-runtime.md` (APK table measured 21 Nov, `00025895`).
- `docs/VOICE_MODEL_ATTRIBUTION.md`; `docs/legal/wakeword-licence-review.md`.
- `docs/evidence/1557-executorch/README.md` (Inflect vs Kokoro timings and VmHWM, S23U, debug lanes).
- `app/src/main/assets/legal/` (ORT, ExecuTorch, sherpa third-party notices).
- Source inputs: `third_party/sherpa-onnx/sherpa-onnx-v1.13.0-inflect-source-inputs.tar.gz` (eSpeak-ng f6fed6c COPYING; piper-phonemize 78a788e LICENSE.md).

Upstream (web):
- ExecuTorch `torch_pin.py` at tag v1.5.1: `TORCH_VERSION = "2.14.0"`.
- ExecuTorch `examples/models/whisper/README.md` (main): exports documented for CUDA and Metal via optimum-executorch.
- ORT custom build docs (`onnxruntime.ai/docs/build/custom.html`): reduced operator config and ORT-format models.
- Arm learning path, Silero VAD on Ethos-U (stateful export to `.pte`).

Artefacts:
- Release AAB `app-release.aab` (155,907,188 B, source commit `6febef532`, from the `happy-swirles` worktree). It contains ORT and the inflect sherpa JNI and no ExecuTorch, because it predates ExecuTorch. It is the newest AAB with the current sherpa libraries. Its ORT and sherpa `.so` sizes match the Gradle-cached copies (the arm64 sherpa JNI size matches exactly).
- Gradle-cached AARs: ORT 1.24.3 (40,948,335 B), ExecuTorch 1.5.1 (7,584,141 B), fbjni 0.7.0, sherpa `noort-inflect` (35,904,895 B).
- bundletool 1.18.3 `build-apks` and `get-size total` (no keystore; size only).

## 4. Consumers

| Consumer | ORT use (file:line) | ExecuTorch path | Effort | Parity risk | Blockers |
|---|---|---|---|---|---|
| openWakeWord detector (3 graphs: `melspectrogram.onnx` 1,087,958 B, `embedding_model.onnx` 1,326,578 B, `hey_jandal.onnx` 205,430 B; bundled in `app/src/main/assets/models/wakeword/`) | `core/voice/.../OnnxWakeWordDetector.kt`: sessions created 697–719; NNAPI EP `addNnapi(CPU_DISABLED)` at 705; `session.run` at 215, 358, 383; close 1028–1030 | No published `.pte`. Export not checked. | Medium. Three graphs, plus the NNAPI path has no verified ExecuTorch equivalent. | High. Parity tests `WakeWordFeaturePipelineParityTest.kt` and `WakeWordClassifierModelTest.kt` run ORT on JVM against `parity_reference.json` (onnxruntime 1.24.3, openwakeword 0.4.0). Fast-path threshold 0.75 (ADR-0011). | Model licence CC BY-NC-SA 4.0 (ADR-0011; `docs/legal/wakeword-licence-review.md`). This applies whatever the runtime. |
| Silero VAD v4 (`silero_vad.onnx`, 643,854 B; MIT, k2-fsa export) | `core/voice/.../SileroVad.kt`: `OnnxTensor` run 59–63; load 79–87 (`MODEL_ASSET`, `createSession`) | Arm learning path exports a stateful Silero VAD to `.pte` for Ethos-U. No Android XNNPACK export found. Feasibility not verified. | Small. One graph; recurrent `h` and `c` state, 512-sample frames. | Low to medium. Hysteresis thresholds in `SileroVad.kt`; compare per-frame probability. | None known. Used by `Asr4allVoiceInputController.kt:206, 260–266`, which already runs ExecuTorch. |
| Inflect Micro TTS (`duration.onnx` ~7.7 MB, `decode.onnx` ~32 MB, approximate, downloaded; Apache-2.0 export) | `core/voice/.../InflectMicroOnnxRunner.kt`: sessions 211–214; `RunOptions` cancel 221–228; `copyTensor` 258 | Kokoro is the ExecuTorch TTS precedent (`KokoroEngine.kt`). No published Inflect `.pte`. Export not checked. | Large. | High. Audio parity. Speed: Inflect RTF ~0.24 vs Kokoro RTF 0.70–0.94 (#1557 README). | Phonemiser still needs sherpa (ORT). ORT stays while Inflect uses it. |
| Inflect phonemiser (eSpeak-ng via sherpa JNI) | `core/voice/.../InflectPhonemizer.kt:61–62` (`loadLibrary("onnxruntime")`, then `sherpa-onnx-jni`); `nativePhonemize` from patched sherpa JNI (`scripts/sherpa-onnx-v1.13.0-inflect.patch`) | None in tree. Kokoro's Phonemis and Verbalis (MIT, CMake in `core/voice/src/main/cpp/CMakeLists.txt`) are not an eSpeak replacement; parity not checked. | Large. | High. | sherpa JNI requires ORT. eSpeak-ng is GPL-3.0-or-later and statically linked into the sherpa JNI (`sherpa-onnx-1.13.0-inflect-third-party-notices.txt`, lines 12, 16). |
| Piper/VITS TTS (sherpa `OfflineTts`; default voice Cori, ADR-0012) | ORT preloaded for sherpa at `SherpaOnnxVoiceOutputController.kt:344–358` (reflection) | None. Piper export not checked. | Large. | High. | Voice weights are debug or internal only for v0.1 (`docs/VOICE_MODEL_ATTRIBUTION.md`, #1263). Needs sherpa. |
| Whisper tiny.en wake verifier and engine (sherpa) | Wake verifier: `SherpaOnnxVoiceInputController.kt:799` (`ensureWakeWhisperRecognizerBlocking`). Config: encoder and decoder file names at 1201–1205. | `examples/models/whisper` exists in ExecuTorch main. Its README documents CUDA and Metal exports via optimum-executorch; a CPU or XNNPACK Android path is not in that README. Needs a mel preprocessor `.pte`, a decode loop, and a tokenizer. | Large. | High. The verifier is the only catalogue model that recognises the fixed wake phrase (#1439, `SherpaOnnxVoiceInputController.kt:122`). | sherpa (ORT). |
| Paraformer and SenseVoice (sherpa STT catalogue) | `SherpaOnnxVoiceInputController.kt:1137–1141`; `SherpaSttModelSpec.kt` | None. | Large each. | High. | sherpa (ORT). FunASR model licence (`docs/VOICE_MODEL_ATTRIBUTION.md`). |

Not ORT consumers: asr4all (ExecuTorch 1.5.1, XNNPACK INT8; `Asr4AllBackend.kt` 27–29; ADR-0001) and Kokoro (ExecuTorch; `KokoroEngine.kt` 3–8, 27–28; `.pte` files from react-native-executorch-kokoro v0.11.0, MIT).

Test-only ORT: `testImplementation(libs.onnxruntime)` (`core/voice/build.gradle.kts:70`) for the parity tests above.

## 5. Size

### 5.1 Measured: Play download per ABI (bundletool 1.18.3, `happy-swirles` AAB, no ExecuTorch)

This is the AAB that contains ORT and sherpa, with no ExecuTorch. Default mode with one device spec per ABI (sdk 35, density 420). Unsigned, size only.

| ABI | Download (B) | Download (MB) |
|---|---|---|
| arm64-v8a | 48,013,676 | 48.0 |
| x86_64 | 51,928,054 | 51.9 |
| armeabi-v7a | 32,814,992 | 32.8 |
| x86 | 35,775,370 | 35.8 |

Universal APK (all ABIs): 101,196,155 B.

### 5.2 Native library sizes per ABI

Raw values are installed sizes of the `.so` files. Deflate values are an estimate: zlib level 9 over the raw `.so`. The estimate was checked against the 21 Nov Play measurement for ExecuTorch in `executorch-runtime.md`. ExecuTorch arm64 estimate 3.25 MB vs measured Play delta +3.38 MB (4% difference). x86_64 estimate 4.17 MB vs measured +4.30 MB (3%). Treat the deflate column as estimate ±5%.

| ABI | ORT `libonnxruntime.so` raw | ORT deflate est. | `libonnxruntime4j_jni.so` raw | sherpa `libsherpa-onnx-jni.so` raw | sherpa deflate est. | ORT + sherpa raw | ORT + sherpa deflate est. |
|---|---|---|---|---|---|---|---|
| arm64-v8a | 25,831,632 | 9.38 MB | 83,432 (AAB) | 4,423,528 | 1.79 MB | 30,338,592 | 11.2 MB |
| x86_64 | 31,316,520 | 11.15 MB | 80,592 (AAB) | 4,853,664 | 2.02 MB | 36,250,776 | 13.2 MB |
| armeabi-v7a | 18,356,244 (AAB) | 8.58 MB | 81,848 (AAR) | 3,109,464 | 1.68 MB | 21,547,556 | 10.3 MB |
| x86 | 31,046,864 (AAR) | 11.20 MB | 94,016 (AAR) | 4,944,176 | 1.97 MB | 36,085,056 | 13.2 MB |

Note: the ORT4j figures come from different copies (AAB vs AAR). They are under 0.1 MB and do not change the conclusions.

ExecuTorch 1.5.1 (AAR, for comparison; arm64-v8a and x86_64 only):

| ABI | `libexecutorch.so` raw | Deflate est. | Measured Play delta (21 Nov, `executorch-runtime.md`) |
|---|---|---|---|
| arm64-v8a | 9,057,072 | 3.25 MB | +3.38 MB download; +9,234,072 B installed (includes fbjni and related libraries) |
| x86_64 | 12,054,472 | 4.17 MB | +4.30 MB download |

The arm64 ExecuTorch figure in the arch doc (+9,234,072 B installed) includes fbjni 0.7.0 `libfbjni.so` (177,000 B) and related libraries. The raw `libexecutorch.so` value in this table is from the AAR alone.

### 5.3 16 KB page alignment

Measured with `readelf -lW` (PT_LOAD Align column):
- ORT 1.24.3 `libonnxruntime.so`: 0x4000 on all four ABIs.
- sherpa `libsherpa-onnx-jni.so`: 0x4000 on all four ABIs.
- ExecuTorch `libexecutorch.so`: 0x4000 on arm64-v8a and x86_64.

Nothing in this set is a 16 KB blocker. The repo check script was not run on these artefacts.

### 5.4 Estimates for each option (arm64-v8a, download)

- Removing ORT and its JNI glue entirely: about −11.2 MB (ORT 9.38 MB + ORT4j 0.03 MB + sherpa JNI 1.79 MB), only if sherpa is also removed. Removing ORT alone, with sherpa kept, is not possible (DT_NEEDED).
- Removing ORT and rebuilding sherpa with no ONNX code: about −9.4 MB (ORT alone). The new sherpa JNI size is not measured.
- Adding ExecuTorch: already in the app; no change in this paper.

## 6. Memory and start-up

Cited, not re-measured:
- asr4all (#1988, ADR-0001): ExecuTorch vs ORT with WER equal. Memory 34–57% lower on ExecuTorch. Compute 1.2–3× faster. Load 1.4–5× faster. ORT tuned recovered only 1.04–1.27× throughput. This covers the asr4all engine only, not the wake or VAD path.
- Inflect (ORT) vs Kokoro (ExecuTorch), #1557 README: Inflect peak VmHWM ~1.02–1.04 GB, RTF ~0.24, first chunk ~2.5 s. Kokoro VmHWM ~1.29–1.32 GB, RTF 0.70–0.94, first chunk ~2.5–3.1 s. These are process-level numbers from debug lanes, not ORT-isolated and not like-for-like. The README declines a memory comparison because E4B residency was not controlled.

Not measured:
- ORT memory for openWakeWord, Silero VAD, or the sherpa Whisper verifier.
- Start-up cost of the eager `loadLibrary("onnxruntime")` at `KernelAIApplication.kt:126`.
- Cold start with and without ORT loaded.
- Combined ORT and ExecuTorch thread pools (ExecuTorch uses one process-wide XNNPACK pool per `executorch-runtime.md`; ORT sessions use their own threads).

## 7. Maintenance, licences, platform

- **ORT 1.24.3:** MIT (`app/src/main/assets/legal/onnxruntime-1.24.3-licence.txt`, first line "MIT License"). Notices in `onnxruntime-1.24.3-third-party-notices.txt`.
- **ExecuTorch 1.5.1:** BSD-3 (`executorch-1.5.1-licence.txt`). Torch pin 2.14.0 (`torch_pin.py` at v1.5.1). Constraints in `executorch-runtime.md`: arm64 build needs Armv8.2+ (`-march=armv8.2-a+dotprod`; pytorch/executorch#25162 SIGILL on Armv8.0); native error paths can abort or hang instead of throwing (`executorch-runtime.md` lines 66–87; upstream pytorch/executorch#22739 is the suspected dynamic-libc++ cause, not verified on device); HybridData destructor R8 issue (pytorch/executorch#22174).
- **ExecuTorch ABIs:** arm64-v8a and x86_64 only. The app's pickFirst comment (`app/build.gradle.kts`, around line 318) says fbjni's 32-bit copies are unreachable. Converging on ExecuTorch therefore needs either dropping armeabi-v7a and x86, or keeping ORT for those ABIs.
- **sherpa-onnx:** Apache-2.0 (`sherpa-onnx-1.13.0-inflect-third-party-notices.txt`, line 11).
- **eSpeak-ng f6fed6c:** GPL-3.0-or-later (`espeak-ng-…/COPYING` in the source inputs; statically linked into the sherpa JNI per the notices, line 16). This obligation exists in the current app whatever the ORT decision.
- **piper-phonemize 78a788e:** MIT (`LICENSE.md`).
- **Piper voice weights:** debug or internal only for v0.1 (`VOICE_MODEL_ATTRIBUTION.md`; #1263).
- **openWakeWord pretrained models:** CC BY-NC-SA 4.0 (ADR-0011). Hey Jandal ships non-commercial per `docs/legal/wakeword-licence-review.md`.
- **Maintenance:** Option A keeps two runtimes, two pickFirst and keep-rule sets (`app/build.gradle.kts:299–302`, `proguard-rules.pro:23`, `:369–395`), two model pipelines, and two parity regimes. Each direct migration removes one ORT session but adds an export pipeline and a parity test.

## 8. Options

### A. Keep both; move a consumer only on a measured win

- **Size (arm64):** unchanged. ORT + sherpa JNI ~30.3 MB raw, ~11.2 MB download (estimate). ExecuTorch +9.06 MB raw.
- **Memory:** unchanged. Two runtimes and two thread pools remain.
- **Start-up:** ORT loads eagerly at every process start (`KernelAIApplication.kt:126`). Cost not measured.
- **Maintenance:** lowest effort, and no new export pipelines. Two runtimes indefinitely.
- **Licences:** unchanged (MIT, BSD-3, Apache-2.0, plus eSpeak GPL-3.0-or-later).
- **16 KB:** all libraries aligned at 0x4000.
- **Verdict:** safe default. It is also the state the ADR-0016 proposal describes ("ONNX Runtime stays for now").

### B. Converge on ExecuTorch, staged

Order, each step behind a gate. A step that fails its gate keeps ORT for that consumer.

1. **Silero VAD → ExecuTorch.** Gate: per-frame probability parity on fixed audio fixtures, and the asr4all voice tests. Gain: removes one ORT session from the asr4all path. ORT stays for sherpa.
2. **openWakeWord (3 graphs) → ExecuTorch.** Gate: the two parity tests against `parity_reference.json`, and wake accuracy on the existing fixtures. Drops NNAPI; accept or measure that change. Any threshold drift changes the 0.75 fast path, so the gate must cover it.
3. **Inflect Micro → ExecuTorch.** Gate: quantised export with RTF at or below the current ORT baseline of ~0.24 and audio parity. Clearing only Kokoro's 0.70–0.94 band is not enough. Phonemiser still needs sherpa, so ORT stays for this step.
4. **sherpa STT (Whisper verifier and engine, Paraformer, SenseVoice) → ExecuTorch or removed.** Gate: the fixed wake phrase is still recognised (#1439) and the STT parity fixtures pass. Large effort: encoder, decoder, mel preprocessor, tokeniser.
5. **Piper TTS → ExecuTorch or removed.** Blocked by voice-weight licensing (#1263) regardless of runtime.
6. **Phonemiser and eSpeak last.** Needs either a sherpa build with no ONNX (C2) or a non-eSpeak phonemiser with parity. Only then can ORT be removed.

- **Size at end state (arm64):** about −11.2 MB download if sherpa is gone, or about −9.4 MB if sherpa stays without ONNX (estimate; sherpa's new size not measured).
- **Memory:** ExecuTorch lower for asr4all (cited). Other consumers not measured.
- **Start-up:** asr4all load 1.4–5× faster on ExecuTorch (cited). Overall start-up not measured.
- **Maintenance:** one runtime and one export pipeline at the end state. Until then, two runtimes plus a growing set of parity tests.
- **Licences:** removes the ORT MIT notice. No new licence class. eSpeak GPL remains while the phonemiser is in the app.
- **16 KB:** ExecuTorch aligned (0x4000).
- **Blockers:**
  - 32-bit ABIs (owner decision, §10).
  - ExecuTorch needs Armv8.2+ on arm64. Armv8.0 devices would fail (SIGILL). ORT runs on them today; this is a support-matrix question not measured here.
  - ExecuTorch export feasibility unverified for six of seven consumers; cited evidence is asr4all, Kokoro, the Arm Silero example and upstream Whisper docs.
  - ExecuTorch error paths abort or hang instead of throwing (`executorch-runtime.md` 66–87). A program whose input shapes differ from its signature aborts the process. Parity and fuzzing gates should catch bad `.pte` inputs before release.

### C. Other options the evidence suggests

- **C1. Reduced-operator ORT build.** ORT documents a reduced operator config and ORT-format models (`onnxruntime.ai/docs/build/custom.html`). Size gain not measured; sherpa's operator set is unknown, so this only helps the direct consumers. Not recommended unless A persists for a long time.
- **C2. Spike: sherpa JNI with no ONNX runtime (eSpeak phonemiser only).** Needed for the phonemiser to leave ORT. The current verifier allows only `libonnxruntime.so` in DT_NEEDED, so the verifier and build script change too. Feasibility not verified. Treat as a spike, not a plan.
- **C3. Defer the eager ORT load (no-regret).** Move `System.loadLibrary("onnxruntime")` at `KernelAIApplication.kt:126` to the first sherpa or ORT use. The comment says it must run before sherpa's first use (`OfflineTts.<clinit>` fails otherwise), so gate it on the same code path. Start-up effect not measured. Behaviour change is limited to load order.

## 9. Recommendation

- Use Option B as the direction, staged, with Option A as the operating state until each gate passes.
- Next steps, in order and only after the owner agrees: spike Silero VAD export and parity (B1); spike C3 with a cold-start measurement; scope C2 as a spike.
- Do not remove ORT, change ADR-0016 to "superseded", or change code in this paper. ADR-0016 should read: "ORT stays while sherpa-onnx has ONNX consumers; removal gated on B6 and C2."

## 10. Owner decisions

1. **32-bit ABIs (armeabi-v7a, x86).** Converging on ExecuTorch means dropping them (about 32.8 MB and 35.8 MB downloads, §5.1) or keeping ORT for those ABIs only. Decide before Option B step 1 ships.
2. **Spike approval** for Silero VAD export (B1) and sherpa no-ONNX build (C2). Both are reversible and off the release path.
3. **Licence path** for Piper voices (#1263) and for the openWakeWord models (CC BY-NC-SA 4.0). These block releasable use whatever the runtime.

## 11. Evidence that would change the recommendation

- Silero VAD export fails per-frame parity on fixtures → keep ORT for VAD (Option A for that consumer).
- No sherpa build without ORT, and no non-eSpeak phonemiser with parity → ORT stays as long as the phonemiser stays. Option B cannot remove ORT.
- Inflect quantised export does not reach RTF ~0.24 with audio parity → keep Inflect on ORT.
- Whisper wake verifier on ExecuTorch misses the fixed phrase at the current threshold → keep sherpa Whisper for the verifier.
- Armv8.0 device share is material → arm64 ExecuTorch cannot be the only path.
- Measured ORT memory or start-up cost is large (not measured today) → raise priority of B1 and C3.

## 12. Device checks (follow-ups, not run)

No device runs were made for this paper. Suggested follow-ups, on S23U (primary) and S21 (second device), using explicit `adb -s` serials:
- Cold start with the eager ORT load (current) and with C3 applied (`am start -W` over 10 runs each).
- Process VmHWM with Silero on ORT vs ExecuTorch during an asr4all session.
- Per-frame Silero probability parity on device, against the JVM fixture.
- Wake-word fast-path and verifier results on device after any change to openWakeWord.

## 13. Not measured or no source found

- ORT memory and start-up per consumer.
- ExecuTorch exports for openWakeWord, Silero (Android), Inflect, Piper, Whisper (Android XNNPACK), Paraformer, SenseVoice. Only the Arm Silero example and upstream Whisper docs were found, and neither is verified for this app.
- sherpa JNI size without ONNX.
- Play per-ABI delta for ORT removal (estimates only, §5.4).
- Armv8.0 device share.
- Whether `KernelAIApplication.kt:126` eager load affects cold start.
