---
status: proposed
date: 2026-11-21
decided-by: pending owner decision (dependency map in #2007, closed 23 Nov); options paper #2245 first
---

# Keep ONNX Runtime alongside ExecuTorch, or converge on ExecuTorch? (open)

[ADR-0001](0001-executorch-shared-runtime.md) moved asr4all to ExecuTorch, so the app now ships two neural
runtimes. ONNX Runtime 1.24.3 still serves these consumers (#2007 dependency map, as of `00025895`):

| Consumer | How it uses ONNX Runtime |
|---|---|
| openWakeWord detector, Hey Jandal ([ADR-0011](0011-wake-word-openwakeword-whisper-verifier.md)) | Direct ORT Java API |
| Inflect Micro TTS ([ADR-0012](0012-tts-engines-and-cori-default.md)) | Direct ORT Java API |
| sherpa-onnx 1.13.0 (custom no-ORT build) | Links the app's shared `libonnxruntime.so`. TTS: Piper, the Inflect phonemiser. STT: Whisper tiny.en (Hey Jandal verifier and a selectable engine), Paraformer, SenseVoice. |
| Silero VAD, used by asr4all's capture ([ADR-0014](0014-clean-room-asr4all-engine.md)) | Direct ORT Java API (`SileroVad.kt`) |
| Unit tests | Wake-word feature and classifier parity |

No answer is proposed yet. The owner wants an options paper first (29 Nov 2026, #2245). It should cover at least:

- **Keep both:** move a consumer only when there is a measured win, as asr4all had.
- **Converge gradually on ExecuTorch:** cost per consumer. Replacing sherpa-onnx is the largest piece.
- What each option costs in APK size, memory, maintenance and licences.

When the owner decides, rewrite this ADR with the decision and set its status to `accepted`, or supersede it.

## References

#2007 (dependency map, closed 23 Nov), #2245 (options paper), #1977, [`../architecture/executorch-runtime.md`](../architecture/executorch-runtime.md)
("Coexistence with ONNX Runtime").
