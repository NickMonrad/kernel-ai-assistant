---
status: accepted
date: 2026-08-20
decided-by: owner (the "Owner decision" in #1474, closed 30 Oct 2026); release basis confirmed 21 Nov (#2024, #2025)
---

# Release builds ship GPLv3 speech components with a source bundle, and the wake word on a non-commercial basis

The owner accepted the GPLv3 distribution posture for the current Sherpa/eSpeak generation. The condition is that
Jandal explicitly meets the release obligations, including publishing corresponding source (#1474). Jandal-authored
source stays Apache-2.0. On 21 Nov the owner restored Cori, Inflect and the Sherpa engines to release builds
(#2024). Hey Jandal returned on the same day. Its openWakeWord models are CC BY-NC-SA 4.0, and the owner accepted
them because Jandal is a non-commercial app (#2025). The Whisper tiny.en export ships with MIT or Apache-2.0
attribution. FUTO's asr4all weights carry the restricted-use licence (ADR-0014).

## Considered options

- **Keep the voice stack out of release until eSpeak is removed.** Not chosen for the current generation. #1474
  blocks a release with the payload only until its compliance criteria are met. The fail-closed exclusion of the
  voice stack (#1793) was the interim state for v0.1.
- **Relicense Jandal source under GPL.** Rejected. #1474 keeps Jandal-authored source Apache-2.0 unless a concrete
  legal requirement is shown.
- **Remove eSpeak by moving to Sherpa 2.x (#1473).** Recorded as the strategic exit, once a GPL-free frontend path
  is technically viable. It has not happened.
- **Commercial-safe wake word.** Surveyed in #2021 and #2023 (a microWakeWord-style model). Not decided.

## Consequences

- The corresponding-source bundle (PR #1686, merged 30 Oct) is linked from the in-app legal screen and `NOTICE`. Issue
  #1717 found eSpeak code in the Sherpa binaries that the bundle did not cover; PR #1719 fixed it (closed 2 Nov).
- Only Cori is release-visible among the Piper voices. Every other Piper voice stays hidden
  ([`../legal/piper-voice-review.md`](../legal/piper-voice-review.md)).
- A commercial release would need a different wake-word model, because the openWakeWord models are non-commercial
  (see ADR-0011). It would also need a replacement for eSpeak, unless Sherpa 2.x removes it first (#1473).

## References

#1474 (owner decision, acceptance criteria), PR #1686, #1717, #1793, #1473, #2024, #2025, #2020, #2021, #2023;
[`../LEGAL_AND_ATTRIBUTION.md`](../LEGAL_AND_ATTRIBUTION.md), [`../legal/wakeword-licence-review.md`](../legal/wakeword-licence-review.md), `NOTICE`.
