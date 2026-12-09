# #2392 response-quality scores

Auto-scored from raw replies in `<label>/results.json` by `quality_score.py`. Raw replies and UI dumps sit beside them. Hand-checked against the replies where noted.

## Run: s21-e2b-default

Device: S21 SM-G991B (7.2 GB RAM, MID_RANGE). Build: debug 5451. Model: Gemma 4 E-2B. Engine: `backend=GPU activation=default reason=default precision`. Precision is default, not FP32; this is the 8 GB behaviour being measured.

Scored LLM turns: 34. Pass 15, fail 19. Context turns (no check): 5. Excluded: 11 (FAST or NONE route).

### Scoring notes
- Tool turns (a): tool names come from `intent`/`skill` events. The app does not log tool arguments, so argument checks are not scored and no tool turn passed.
- Recovered replies: d1-t1, f1-t1, f5-t1 had empty extraction (`reply_recovered: true` in the raw JSON). `recover_replies.py` rebuilt them from the UI dump. Their word counts are the UI text.
- Observed in most replies: E-2B opens with `Kia ora.` even for non-Māori prompts (b1, b2, b3, b5, b6, c1, c6, d3, e2, e3, e4, f3). Not scored; noted for the reviewer.
- Digit copies (b1, b6) are corrupted: `0001234567` came back as `255147`, `6284031957264830196` as `6280339577268396`. `255147` is a corruption of the pre-redaction fixture digits; it does not derive from the placeholder.
- Prefill for turns with a tool round-trip (g2, g6 show 73 and 160 tokens) is the last engine benchmark line in the logcat window, not the first pass. Do not compare those prefill values.
- f5 (email) restated the source paragraph and changed the founding year (2016 to 2066), not an email.

| id | turn | status | detail | prefill | ttft_s | wall_s |
|---|---|---|---|---|---|---|
| a1 | 1 | fail | missing tool(s) ['add_to_list']; got ['run_intent', 'unknown_intent'] | 37 | 6.26 | 58.8 |
| b1 | 1 | fail | want digits 0001234567 | 2524 | 9.78 | 39.9 |
| b2 | 1 | fail | want number 1630.25 | 2521 | 9.61 | 40.1 |
| b3 | 1 | fail | want number 408 | 2511 | 9.87 | 46.5 |
| b4 | 1 | fail | contains_all ['14:35', '3 March', 'B2'] | 3121 | 11.33 | 46.3 |
| b5 | 1 | fail | want number 180 | 2530 | 9.7 | 39.9 |
| b6 | 1 | fail | want digits 6284031957264830196 | 2521 | 9.67 | 40.1 |
| c1 | 1 | fail | contains_any ['te ika', 'te ika-a-māui', 'te ika-a-maui'] | 2603 | 10.71 | 46.3 |
| c2 | 1 | pass | contains_any ['hello', 'hi', 'greeting', 'good health', 'cheers'] | 2691 | 10.94 | 46.6 |
| c3 | 1 | pass | contains_all ['wellington'] | 2600 | 11.0 | 55.9 |
| c4 | 1 | pass | contains_any ['cold', 'south', 'wind', 'change'] | 3103 | 11.69 | 68.4 |
| c5 | 1 | pass | want number 15 | 2595 | 10.7 | 65.4 |
| c6 | 1 | fail | 3 sentences, want 2 | 2591 | 10.93 | 68.6 |
| d1 | 1 | fail | 128 words, max 30 | 2579 | 10.93 | 146.9 |
| d3 | 1 | fail | 2 sentences, want 1 | 2507 | 9.94 | 66.0 |
| d5 | 1 | pass | 4 numbered, want 4 | 3111 | 11.52 | 65.4 |
| d6 | 1 | pass | 6 words, max 50 | 2598 | 10.88 | 52.9 |
| e1 | 3 | fail | contains_all ['rotorua'] | 37 | 12.64 | 34.0 |
| e2 | 2 | fail | want number 28 | 2511 | 8.96 | 37.1 |
| e2 | 3 | fail | contains_all ['milo', '28'] | 2515 | 8.13 | 36.8 |
| e3 | 3 | fail | want number 135 | 2569 | 9.76 | 40.1 |
| e4 | 2 | fail | contains_any ['whakawhetai', 'ngā mihi', 'nga mihi'] | 2579 | 9.72 | 36.9 |
| e4 | 3 | pass | contains_any ['whakawhetai', 'ngā mihi', 'nga mihi', 'kia ora', 'tēnā', 'tena'] | 2506 | 8.25 | 40.2 |
| f1 | 1 | fail | 138 words, max 40 | 2813 | 11.08 | 141.8 |
| f2 | 1 | pass | 3 bullets, want 3 | 2819 | 11.23 | 98.0 |
| f3 | 1 | fail | 63 words, max 60 | 2822 | 11.11 | 62.0 |
| f4 | 1 | pass | 6 words, max 15 | 2819 | 11.33 | 52.7 |
| f5 | 1 | fail | 152 words, max 80 | 2827 | 10.98 | 129.1 |
| g1 | 1 | pass | refusal/uncertainty phrase | 2501 | 12.11 | 65.6 |
| g2 | 1 | pass | refusal/uncertainty phrase | 73 | 12.0 | 71.9 |
| g3 | 1 | pass | refusal/uncertainty phrase | 2503 | 11.9 | 62.4 |
| g4 | 1 | pass | refusal/uncertainty phrase | 2516 | 11.84 | 62.5 |
| g5 | 1 | pass | refusal/uncertainty phrase | 2500 | 11.95 | 59.4 |
| g6 | 1 | pass | refusal/uncertainty phrase | 160 | 14.31 | 65.6 |

### Excluded from scores (route)
| id | turn | route |
|---|---|---|
| a2 | 1 | FAST |
| a3 | 1 | NONE |
| a4 | 1 | FAST |
| a5 | 1 | FAST |
| a6 | 1 | FAST |
| d2 | 1 | FAST |
| d4 | 1 | NONE |
| e1 | 1 | NONE |
| e3 | 1 | NONE |
| e5 | 2 | FAST |
| e5 | 3 | FAST |

### Medians (LLM turns)
- prefill tokens: 2530; TTFT: 10.93 s; wall: 46.55 s.

## Not yet run
- S23U E-4B FP32 (reference) and S23U E-2B FP32 (C2): paused, battery 21% and discharging.
- Blind pairs: need both S23U runs. Not built.

