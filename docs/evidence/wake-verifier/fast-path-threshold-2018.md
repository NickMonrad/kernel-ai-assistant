# Wake fast-path threshold sweep (#2018)

Counts only. Corpus: #2012 labelled set, Whisper tiny.en verifier (simulated from precomputed verdicts). No audio or transcripts.

Full sweep 0.65–0.95 in 0.01 steps: `fast-path-sweep-2018.csv` (all counts), `fast-path-sweep-2018.md` (summary table).
Regenerate with `scripts/wake_threshold_sweep.py`.

## Knee rule

Baseline is 0.65 (the previous production threshold). Candidates must lose no owner-voice acceptance (natural or clone) and must remove at least one near-miss. Score = near-miss items removed ÷ genuine recall lost, in percentage points of the genuine set. The highest score wins; ties go to the lower threshold. This is `select_knee()` in the script.

Result: 0.69 (score 12.5). The rule favours small early cuts, and this one is small: 6 of 90 near-miss accepts removed for 3 of 625 genuine items. Three items is within sampling noise on a set this size. The 0.88 setting from the previous revision removes 34 near-miss accepts for 40 genuine items (score 5.3), so the rule does not prefer it.

## Selected rows

| Threshold | Genuine kept (of 625) | Owner natural (of 5) | Owner clone (of 20) | Near-miss accepted (of 700) | Background / non-speech accepted | Genuine verifier ms, mean S21 / S23U |
|---|---|---|---|---|---|---|
| 0.65 (baseline) | 444 (71.04%) | 4 | 19 | 90 (12.86%) | 0 / 0 | 52.7 / 22.7 |
| **0.69 (selected)** | 441 (70.56%) | 4 | 19 | 84 (12.00%) | 0 / 0 | 69.8 / 30.0 |
| 0.88 (previous) | 404 (64.64%) | 4 | 19 | 56 (8.00%) | 0 / 0 | 295.3 / 127.0 |
| 0.92 | 367 (58.72%) | 4 | 14 | 31 (4.43%) | 0 / 0 | 528.9 / 227.4 |
| 0.94 | 232 (37.12%) | 3 | 8 | 0 (0.00%) | 0 / 0 | 833.9 / 358.6 |

Latency column: mean verifier time per genuine utterance (calls × warm p50 per call, S21 507 ms, S23U 218 ms, from the #2012 README). Estimates, not device measurements. Relative to baseline, the selected threshold adds about 17 ms (S21) and 7 ms (S23U) per genuine utterance.

Background and non-speech items are accepted at 0 for every threshold from 0.65 to 0.92.

## Caveats

- Verifier outcomes are the precomputed Whisper verdicts, not live verifier calls. The owner items are 5 natural and 20 clone clips, so one owner item is 5% or 20% of its group.
- The near-miss floor of 84 at 0.69 is not a fixed property of the verifier. Above 0.92 the owner and genuine costs rise sharply, so no threshold removes all near-miss accepts without cost.
- Device verification on S21 and S23U was not run for this threshold (see PR #2232).
- Re-sweep after the wake model retrain (#1669).
