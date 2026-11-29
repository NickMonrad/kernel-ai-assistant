---
status: accepted
date: 2026-11-21
decided-by: owner. Detector chosen 29 May 2026 (#984); verifier from #1439 (3 Aug), confirmed by #1045 (21 Nov); Zipformer removed in #1982 / PR #2047 (22 Nov); release licence basis #2025 (21 Nov).
---

# "Hey Jandal" uses an openWakeWord detector and a Whisper tiny.en verifier

**Detector: openWakeWord** (an ONNX model with a custom-trained Stage-3 classifier, #984, chosen 29 May 2026). The
owner's reasons, as recorded on 29 Nov 2026, were:

- the "Hey Jandal" phrase can be trained in-house, with no vendor account, console or per-device access key
  (Porcupine requires a Picovoice AccessKey);
- it runs on the ONNX Runtime the app already ships, so it adds no new native stack;
- microWakeWord was not proven on mobile at the time.

**Verifier: Whisper tiny.en.** A detection at or above the fast-path threshold (0.75) is accepted without a check. A
detection in the band [0.50, 0.75) goes to a short speech-recognition pass, which confirms the phrase. Zipformer,
the first verifier, could not transcribe the real phrase ("HY GEN", "I GEN"; 0 of 11 placements, #1439), while
Whisper tiny.en transcribes it consistently. The owner reopened the choice in November. #1045 compared Whisper
tiny.en, asr4all, Zipformer and a dedicated keyword verifier, and kept Whisper tiny.en (PR #2012). Zipformer was
then removed altogether (#1982, PR #2047). A keyword-spotting verifier remains a candidate (#1401).

## Consequences

- **Licence:** openWakeWord's pretrained models are CC BY-NC-SA 4.0. Hey Jandal ships in release on a
  non-commercial basis with notices (#2025, #2024). The Stage-3 classifier's positives include Piper-generated
  clips as well as 174 real recordings (`training/wakeword/README.md`), which is a licence-lineage risk. A commercial release would need a wake model trained on clean data;
  the #2021/#2023 survey suggests a microWakeWord-architecture model. That is not decided.
  See [`../legal/wakeword-licence-review.md`](../legal/wakeword-licence-review.md).
- The wake word ties the app to ONNX Runtime (see [ADR-0016](0016-onnx-runtime-retention.md)).
- The fast-path threshold (`WAKE_WORD_DEFAULT_THRESHOLD`, 0.75) was the owner's pick from an off-device sweep on the
  #2012 evidence recordings, not a rule or an on-device tuning. #2018 / PR #2232 raised it from 0.65. At 0.75,
  76 of 700 near-miss phrases are accepted without verification (`docs/evidence/wake-verifier/fast-path-threshold-2018.md`). It is an interim value until
  the #1669 retrain.

## References

#984, #1439, #1045, PR #2012, #1982, PR #2047, #1401, #2018, PR #2232, #2021, #2023, #2024, #2025;
[`../legal/wakeword-alternatives.md`](../legal/wakeword-alternatives.md).
