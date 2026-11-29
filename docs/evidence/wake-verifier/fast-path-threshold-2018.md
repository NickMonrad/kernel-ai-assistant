# Fast-path threshold decision (#2018)

Counts only. Audio, transcripts, and per-item rows are private and not committed.

## Method

- Corpus: the #2012 digital corpus (1476 items: 625 genuine, 700 near-miss, 118 background speech, 33 non-speech; owner-natural 5, owner-clone 20).
- Per-frame stage-3 scores from the production detector; Whisper tiny.en verifier verdicts from the production `containsWakePhrase` matcher.
- Policy simulated per item: frames with score ≥ H fast-accept; frames in [0.50, H) are verified; frames < 0.50 are ignored.
- Baseline (H = 0.65) reproduces the #2012 README figures exactly.

## Results

| Policy | Genuine accepted | Owner-natural (of 5) | Owner-clone (of 20) | Near-miss accepted | Background/non-speech accepted |
|---|---|---|---|---|---|
| H = 0.65 (before) | 444 / 625 (71.0%) | 4 | 19 | 90 / 700 (12.9%) | 0 |
| H = 0.80 | 428 (68.5%) | 4 | 19 | 74 (10.6%) | 0 |
| H = 0.85 | 414 (66.2%) | 4 | 19 | 59 (8.4%) | 0 |
| **H = 0.88 (after)** | **404 (64.6%)** | **4** | **19** | **56 (8.0%)** | **0** |
| H = 0.90 | 397 (63.5%) | 4 | 18 | 48 (6.9%) | 0 |
| H = 0.93 | 298 (47.7%) | 3 | 8 | 6 (0.9%) | 0 |
| verify all ≥ 0.50 | 232 (37.1%) | 3 | 8 | 0 | 0 |

At H = 0.88 versus H = 0.65:

- Owner-voice items accepted before are all still accepted (owner-natural 4/5, owner-clone 19/20; no loss).
- Genuine items accepted before and not after: 40. These are frames that now go to the verifier and are rejected by it, or never reach an accepting frame.
- Genuine items accepted under both: 404. Median accept-frame delta 0 frames (0 ms); mean +0.30 frames (≈ +24 ms at 80 ms per frame).
- Median extra verifier calls for those 404 items: 1 (mean +0.57 calls).
- Verifier cost per call (#2012 README, Whisper tiny.en warm p50): S21 ≈ 507 ms, S23U ≈ 218 ms. Expected added verifier time per genuine accept at H = 0.88: mean ≈ 0.57 × 507 ≈ 290 ms on S21, ≈ 125 ms on S23U. These are simulation estimates, not device measurements.

## Residual

- Near-miss acceptance remains 8.0% on this corpus at H = 0.88. The threshold change alone does not separate owner speech from near-miss speech: near-miss maxima (~0.93) overlap genuine and owner-clone maxima.
- The matcher forms `handel`/`handal` and bare `a` changed zero outcomes on this corpus under any policy above, so they are unchanged.
