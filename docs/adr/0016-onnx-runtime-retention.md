---
status: accepted
date: 2026-11-30
decided-by: owner comment on #2245, 30 Nov 2026 (https://github.com/NickMonrad/kernel-ai-assistant/issues/2245#issuecomment-7263058863)
---

# Keep ONNX Runtime alongside ExecuTorch; no convergence

The app keeps ONNX Runtime (ORT) 1.24.3 permanently, beside ExecuTorch. There is no planned port off ORT. ORT serves:
Cori (Piper voice) and the Inflect phonemiser through sherpa-onnx; the Whisper tiny.en, Paraformer and SenseVoice STT
engines through sherpa-onnx (Whisper tiny.en also verifies the Hey Jandal wake word; Paraformer and SenseVoice are
debug-only choices, [ADR-0020](0020-release-scope-for-models-and-voices.md)); the Hey Jandal wake word
([ADR-0011](0011-wake-word-openwakeword-whisper-verifier.md)); Silero VAD (asr4all capture); and Inflect Micro TTS
([ADR-0012](0012-tts-engines-and-cori-default.md)). Working ONNX consumers are not migrated. New models go on whichever
runtime suits them. Silero stays on ORT; a v6 upgrade is being evaluated on ORT, not ExecuTorch
([#2261](https://github.com/NickMonrad/kernel-ai-assistant/issues/2261)). The app is to be restricted to 64-bit ABIs
(`arm64-v8a`, `x86_64`); this is not yet implemented ([#2259](https://github.com/NickMonrad/kernel-ai-assistant/issues/2259)).

## Considered options

- **Keep both runtimes (chosen).** ORT stays for the consumers above, and ExecuTorch stays for asr4all and Kokoro
  ([ADR-0001](0001-executorch-shared-runtime.md)). The cost is two runtimes, two parity regimes and two packaging rule
  sets.
- **Converge on ExecuTorch (rejected).** Reasons:
  - No clear benefit. ORT cannot be removed while any sherpa-onnx ONNX model is used. sherpa 2.x still includes ORT
    unconditionally (`CMakeLists.txt:560` at v2.0.3), and Cori (the default voice) runs on sherpa-onnx. The options
    paper's first port step removes no library and no APK size.
  - Cost. No published Piper or Inflect ExecuTorch export was found [U]. Kokoro's measured real-time factor
    (0.70–0.94) is much slower than Inflect on ORT (~0.24) [C, #1557].
  - The wake word is always on. On ExecuTorch it would share the process-wide `ExecuTorchThreadPool`
    (options paper section 6.1), which asr4all and Kokoro also use. ORT has its own pool.
  - The #1669 retrain (`training/train_v5.py`, PR #2236) exports the Stage-3 classifier as ONNX; the mel and embedding
    graphs stay upstream openWakeWord v0.5.1. No candidate has been adopted.

## Consequences

- Two runtimes stay. The wake word keeps its parity tests (`WakeWordFeaturePipelineParityTest.kt`,
  `WakeWordClassifierModelTest.kt`).
- Once #2259 is implemented, `abiFilters` to `arm64-v8a` and `x86_64` will remove 32-bit native libraries. Devices with
  only 32-bit ABIs will then stop getting a compatible install ([#2259](https://github.com/NickMonrad/kernel-ai-assistant/issues/2259)).
- The eager ORT preload in `KernelAIApplication.kt` stays until a device run shows it is not needed
  ([#2260](https://github.com/NickMonrad/kernel-ai-assistant/issues/2260)).
- Silero v4 stays unless the v6 evaluation shows a gain on the #2167 sets and on device
  ([#2261](https://github.com/NickMonrad/kernel-ai-assistant/issues/2261)).

## When to revisit

The decision rests on the facts above. Reconsider it, by writing a new ADR that supersedes this one, if any of these
change:

- **Cori or sherpa-onnx changes.** Cori stops being the default voice ([ADR-0012](0012-tts-engines-and-cori-default.md)),
  or sherpa-onnx drops its ORT dependency, or every sherpa-onnx engine the app ships is replaced.
- **ORT gets expensive.** A measurement shows ORT costs a lot of APK size, memory or start-up time (for example the
  #2260 preload test, or a VmHWM comparison), or ORT blocks a platform requirement (16 KB pages, a new ABI, a Play policy).
- **ORT becomes a maintenance risk.** It stops being maintained, has unpatched security issues, or changes licence.
- **The wake word moves anyway.** A retrained or replacement wake-word model (#1669, #2242) is not ONNX, or the wake word
  moves to another runtime (for example LiteRT) for its own reasons.
- **ExecuTorch catches up.** Equivalent ExecuTorch exports exist for Piper and Inflect with equal or better speed, and the
  always-on wake word no longer has to share the process-wide `ExecuTorchThreadPool` with asr4all, Kokoro and the LLM
  (one thread count is pinned while any model is open; options paper section 6.1).
- **ORT has almost no users left.** If its consumers shrink to one small model, its footprint may no longer be worth a
  second runtime.

## References

#2007 (dependency map), #2245 (options paper), #2254 (PR, `docs/research/2245-onnx-runtime-options.md`), #1557, #1669 (PR #2236),
#2167, #2242, #2259, #2260, #2261; [`../architecture/executorch-runtime.md`](../architecture/executorch-runtime.md)
("Coexistence with ONNX Runtime").
