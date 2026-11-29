---
status: accepted
date: 2026-11-21
decided-by: owner. Detector from #984 (29 May 2026); verifier from #1439 (3 Aug), confirmed by #1045 (21 Nov); Zipformer removed in #1982 / PR #2047 (22 Nov); release licence basis #2025 (21 Nov).
---

# "Hey Jandal" uses an openWakeWord detector and a Whisper tiny.en verifier

**Detector: openWakeWord** (an ONNX model with a custom-trained Stage-3 classifier, #984). The owner chose it
because (29 Nov 2026):

- the "Hey Jandal" phrase can be trained in-house, with no vendor account, console or per-device access key
  (Porcupine requires a Picovoice AccessKey);
- it runs on the ONNX Runtime the app already ships, so it adds no new native stack;
- microWakeWord was not proven on mobile at the time.

**Verifier: Whisper tiny.en.** After a detection, a short speech-recognition pass confirms the phrase. Zipformer,
the first verifier, could not transcribe the real phrase ("HY GEN", "I GEN"; 0 of 11 placements, #1439), while
Whisper tiny.en transcribes it consistently. The owner reopened the choice in November. #1045 compared Whisper
tiny.en, asr4all, Zipformer and a dedicated keyword verifier, and kept Whisper tiny.en (PR #2012). Zipformer was
then removed altogether (#1982, PR #2047). A keyword-spotting verifier remains a candidate (#1401).

## Consequences

- **Licence:** openWakeWord's pretrained models are CC BY-NC-SA 4.0. Hey Jandal ships in release on a
  non-commercial basis with notices (#2025, #2024). The Stage-3 classifier was trained on Piper-generated
  positives, which is a licence-lineage risk. A commercial release would need a wake model trained on clean data;
  the #2021/#2023 survey suggests a microWakeWord-architecture model. That is not decided.
  See [`../legal/wakeword-licence-review.md`](../legal/wakeword-licence-review.md).
- The wake word ties the app to ONNX Runtime (see [ADR-0016](0016-onnx-runtime-retention.md)).
- Fast-path and verification thresholds are tuned on device (for example, #2018 raised the fast path to 0.75).

## References

#984, #1439, #1045, PR #2012, #1982, PR #2047, #1401, #2021, #2023, #2024, #2025;
[`../legal/wakeword-alternatives.md`](../legal/wakeword-alternatives.md).
