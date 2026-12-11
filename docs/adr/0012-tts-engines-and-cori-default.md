---
status: accepted
date: 2026-11-26
decided-by: owner. Piper adopted under #729 (May 2026); default set in PR #1810 (13 Nov); Inflect shipped #1510 (2 Sep); Kokoro release status #2117 (26 Nov).
---

# Speech output: Piper "Cori" by default, Android TTS on low-power devices, Inflect and Kokoro optional

Speech output uses several engines, chosen per device tier (`VoiceOutputEngine.defaultForTier`):

| Engine | Role | Why |
|---|---|---|
| Piper (sherpa-onnx VITS), voice **Cori** | Default on mid-range and flagship devices (PR #1810) | Runs across those tiers. Cori is a British English voice, which suits Kiwi speech better than an American one (owner, 29 Nov 2026). |
| Android `TextToSpeech` | Default on low-power devices; fallback everywhere | No download, and runs on any device. |
| Inflect Micro | Opt-in on arm64 phones that pass the speed and memory check (#1510, #2494). Offered on any arm64 phone, not only flagship tier | Passed validation as "materially better" than the Piper/Prudence baseline on the fixed corpus (#1485). Not the default because it needs more memory than many devices have, and its voice is American (owner, 29 Nov 2026). |
| Kokoro | Optional "experimental" download (#2117), on ExecuTorch ([ADR-0001](0001-executorch-shared-runtime.md)) | The most natural-sounding voice (#854), but slow: real-time factor 0.70–0.94 against Inflect's ~0.24, and about 1 GB more memory (#2105). |

Piper replaced Android TTS as the main engine in May (#729; engine #759; voice catalogue #764). The voice review
#770 found the Sherpa voices "not clearly good enough" and left replacement open. Its closing comment ranks Alan the
best Sherpa voice. No listening-test numbers were recorded for the choice of Piper.

## Consequences

- Voice packs are downloaded, never bundled. Each engine has its own text front end. Kokoro and Inflect share
  the number normaliser, and Piper and Kokoro share the pronunciation lexicon
  ([ADR-0013](0013-nz-english-place-name-pronunciations.md)).
- Piper (through sherpa-onnx) and Inflect (direct ORT) tie speech output to ONNX Runtime. Kokoro runs on
  ExecuTorch ([ADR-0001](0001-executorch-shared-runtime.md)). See [ADR-0016](0016-onnx-runtime-retention.md).
- Licences differ per engine and voice; see [`../VOICE_MODEL_ATTRIBUTION.md`](../VOICE_MODEL_ATTRIBUTION.md).
  Cori and Inflect were restored to release builds in #2024 (21 Nov).

## References

#729, #759, #764, #770, #854, #1422, #1485, #1510, PR #1810, #2024, #2105, #2117; spec §6.2.1 in
[`../SPECIFICATION.md`](../SPECIFICATION.md).
