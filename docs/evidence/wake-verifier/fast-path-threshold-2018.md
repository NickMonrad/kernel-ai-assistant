# Wake fast-path threshold sweep (#2018)

Counts only. Corpus: #2012 labelled set, Whisper tiny.en verifier (simulated from precomputed verdicts). No audio or transcripts.

Full sweep 0.65–0.95 in 0.01 steps: `fast-path-sweep-2018.csv` (all counts), `fast-path-sweep-2018.md` (summary table, plus the knee-rule output).
Regenerate with `scripts/wake_threshold_sweep.py`.

## Decision

Production `WAKE_WORD_DEFAULT_THRESHOLD` = **0.75**, the owner's pick from the sweep table. This is an interim value until the #1669 retrain; re-sweep then.

The knee rule in `select_knee()` selects 0.69 instead. Rule: from the 0.65 baseline, among thresholds that lose no owner-voice acceptance, maximise near-miss items removed per percentage point of genuine recall lost. 0.69 scores 12.5, removing 6 of 90 near-miss accepts for 3 of 625 genuine items, which is within sampling noise. The owner chose 0.75 over the rule's pick.

## Selected rows

| Threshold | Genuine kept (of 625) | Owner natural (of 5) | Owner clone (of 20) | Near-miss accepted (of 700) | Background / non-speech accepted | Genuine verifier ms, mean S21 / S23U |
|---|---|---|---|---|---|---|
| 0.65 (old baseline) | 444 (71.0%) | 4 | 19 | 90 (12.9%) | 0 / 0 | 52.7 / 22.7 |
| 0.69 (knee rule) | 441 (70.6%) | 4 | 19 | 84 (12.0%) | 0 / 0 | 69.8 / 30.0 |
| **0.75 (selected)** | 435 (69.6%) | 4 | 19 | 76 (10.9%) | 0 / 0 | 97.3 / 41.9 |
| 0.88 (earlier revision) | 404 (64.6%) | 4 | 19 | 56 (8.0%) | 0 / 0 | 295.3 / 127.0 |
| 0.92 | 367 (58.7%) | 4 | 14 | 31 (4.4%) | 0 / 0 | 528.9 / 227.4 |
| 0.94 | 232 (37.1%) | 3 | 8 | 0 (0.0%) | 0 / 0 | 833.9 / 358.6 |

Latency column: mean verifier time per genuine utterance (calls × warm p50 per call, S21 507 ms, S23U 218 ms, from the #2012 README). Estimates, not device measurements. At 0.75 the S21 mean is 97 ms, which is +45 ms over the 0.65 baseline (not +100 ms). The S23U mean is 42 ms.

Background and non-speech items are accepted at 0 for every threshold from 0.65 to 0.92.

## Caveats

- Verifier outcomes are precomputed Whisper verdicts, not live verifier calls. The owner items are 5 natural and 20 clone clips, so one owner item is 20% of the clone group.
- No threshold in this range removes all near-miss accepts without genuine or owner cost; the score distributions overlap.
- Device verification for 0.75 is recorded in PR #2232, not here.
- Re-sweep after the wake model retrain (#1669).
