---
status: accepted
date: 2026-11-29
decided-by: owner, 29 Nov 2026; gates drawn from #1268, #1665, #1793, #2024 and #2044 (Kokoro's release in #2117 is an exception)
---

# A model, voice or speech engine ships in release only after four gates

Every new downloadable model, voice and speech engine should be **hidden from release builds by default**. Debug
builds can show everything. Today the code enforces this unevenly. `SherpaPiperVoice.releaseVisible` defaults to
`false`, so Piper voices are hidden unless set. `debugOnly` defaults to `false` on `VoiceInputEngine` and
`VoiceOutputEngine`, so an engine must set `debugOnly = true` explicitly. Catalogue models have no release flag.
Release builds resolve a stored debug-only choice to a release one (`resolveForBuild`: input from #1793, output from
#1510). An item becomes visible in release only when all four gates are met:

1. **Licence:** the licence is reviewed, and the item is attributed in `NOTICE` and
   [`../VOICE_MODEL_ATTRIBUTION.md`](../VOICE_MODEL_ATTRIBUTION.md) (or
   [`../LEGAL_AND_ATTRIBUTION.md`](../LEGAL_AND_ATTRIBUTION.md)). See [ADR-0017](0017-licence-position.md).
2. **Evidence:** on-device results on the S21 and S23U are recorded for latency, memory and quality (a listening
   test for voices, word error rate for speech recognition).
3. **Play:** the Play permission declarations and Data Safety form cover what the item does
   ([`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md)).
4. **Owner approval:** the owner approves the item for release in its issue.

The gates apply to items added or changed from 29 Nov 2026 onward. Earlier decisions were made one at a time. The
Semaine voice was hidden for its licence (#1258, #1268). #1665 (28 Oct) restricted Piper releases to the reviewed voice
(Cori), and #1793 (20 Nov) then excluded the voice stack from v0.1. Cori, Inflect, the Sherpa engines and Hey Jandal were
restored (#2024). asr4all became the release default (#1980, PR #2044).

Kokoro is an exception. It was released as "Kokoro (experimental)", an optional download (#2117, owner decision 26
Nov). The Honor is the test device. The ExecuTorch lane was too slow on the S23U with Gemma loaded (#1557, 23 Nov),
so Kokoro had to be in release builds to be tested on the Honor. The owner confirmed it on the Honor on 28 Nov (#1557).

## Current release scope (29 Nov 2026)

| Item | Release | Decision |
|---|---|---|
| Gemma-4 E4B / E2B, Arctic Embed | Yes | Core models ([ADR-0004](0004-resident-gemma-on-litert-lm.md), [ADR-0005](0005-memory-room-sqlite-vec-arctic.md)) |
| Speech input: Automatic, Android native, asr4all | Yes | #1980, PR #2044 |
| Speech input: SenseVoice, Whisper tiny.en, Paraformer (as choices) | Debug only | PR #2044. Owner, 29 Nov 2026: asr4all supersedes them for NZ speech, their accuracy and latency on real speech weren't good enough to offer, and SenseVoice and Whisper don't stream. Whisper tiny.en still runs in release as the Hey Jandal verifier ([ADR-0011](0011-wake-word-openwakeword-whisper-verifier.md)). |
| Speech output: Android TTS, Piper, Inflect Micro (arm64 phones; selected only after the speed and memory check, #2494), Kokoro (experimental, optional download, exception above) | Yes | #2024, #2117, #1510 ([ADR-0012](0012-tts-engines-and-cori-default.md)) |
| Piper voices | Cori only | #1665, #2024 ([`../legal/piper-voice-review.md`](../legal/piper-voice-review.md)) |
| Semaine and VCTK speaker banks, other Piper voices | Debug only | #1258, #1268, #1793 |
| Hey Jandal wake word | Yes (non-commercial basis) | #2024, #2025 |

Keep this table up to date when an item's release status changes.

## Consequences

- A new model or voice should land debug-only, with the flag set explicitly (`debugOnly = true` on an engine,
  `releaseVisible = false` on a Piper voice). Catalogue models have no flag yet. Releasing an item needs a PR that
  flips its flag, where it has one, and cites the four gates.
- Debug-only items can still ship inside the APK as code. The flags control what users can choose, not what is
  packaged. A licence that forbids distribution needs packaging changes too.

## References

#1258, #1268, #1510, #1557, #1665, #1793, #1980, PR #2044, #2024, #2025, #2117; `SherpaPiperVoice.kt`,
`VoiceInputEngine.kt`, `VoiceOutputEngine.kt`, `InflectMicroModelSpec.kt`.
