# S23U E-4B FP32 window sweep (#2392 / #2403)

Device S23U (`<adb-tcp>`), debug build versionCode 5455, GPU backend. Memory from `lever_run.py mem`
(after Gemma load, after Arctic RAG, after Kokoro reply). Battery and temperature recorded per turn.

| Config | Model | Window | GL mtrack (GB) | PSS (GB) | MemAvailable (GB) | Engine error at window | Long chat (24 typed prefill) | Tools (t02, t03, t04, s01, s02) | Recall probes | Kill (5x) |
|---|---|---|---|---|---|---|---|---|---|---|
| A | E-4B FP32 | 4000 | 4.10–4.11 | 5.77 → 6.09 | 2.66–2.97 | Status Code 8 in 4 files (see Notes) | not run in this table | see A records | invalid (slot collision, see PROGRESS) | 5/5 survived |
| B | E-2B FP32 | 8000 | 2.57–2.59 | 4.20 → 4.35 | 4.18–4.35 | Status Code 8 in 1 file; Status Code 9 in 1 file (see Notes) | 24-turn prefill from earlier pass | see B records | invalid (same as A) | 5/5 survived |
| C | E-4B FP32 | 8000 | 6.25–6.27 | 7.58 → 7.91 | 1.18–1.28 | Status Code 8 on recall-1 (over window) | 24 turns, 19 with resets | calls observed, not scored | 3/3 `generation_cancelled`, not counted | not run (battery 38–44%) |
| C7000 | E-4B FP32 | 7000 | 5.83 | 7.34 → 7.49 | 1.51–1.65 | none in 7 turns (small sample) | not run | 7 typed turns complete, no resets | not run | not run |
| C6000 | E-4B FP32 | 6000 | 5.41 | 7.24 → 7.36 | 1.70–1.90 | none | not run | 6 of 6 complete; s01-t2 `generation_stopped=False` at 425 s | not run | not run |

## Notes
- **C at 8000 hit the over-window error.** The app estimate was about 4.4k while the engine held 7.5k at recall-1
  (`Status Code 8: ... 7511 tokens in the context + 513 input tokens >= 8000`). recall-4 and recall-8 then failed with
  `Status Code 13 / Task failed with state 7`. See PROGRESS-2392-AB.md, C section. Matches #2409's under-count
  shape; #2410's over-window message. Not confirmed against the issue text.
- **Memory.** MemAvailable low: 1.51 GB at 7000 (1,510,068 kB, about 1.44 GiB) and 1.70 GB at 6000. No stop line is defined in the committed files; the earlier "1.5 GB stop line" wording is withdrawn. The memory reading does not explain the Status Code 8 errors (window limit, see the Notes above).
- **Precision not captured** for C, C7000 and C6000: the `activation=` line is not in the current logcat window.
  Config A's FLOAT32 lines are in `quality/s23u-A-e4b-fp32-4000-quality/`. Unverified for the C-series.
- **TTFT** not measured: the per-turn benchmark lines are in the saved logcat, but the thermal pauses (42 °C) skew them.
- **Kill survival** skipped for C: battery 38–44% during the run, below the 40% gate.
- **Recall for B** not rerun: battery below 40%.
- A 8000 tool outcomes are recorded as raw calls; they have not been scored against the expected intents.
- **Engine errors below 8000.** Status Code 8 also appears in the A tool runs (window 4000, 4 files: `s23u-A-e4b-fp32-4000/deep-typed/deep-s02-t2.json:25`, `deep-typed/deep-u02-t1.json:25`, `multi-typed/s01-t2.json:26`, `multi-typed/s02-t2.json:25`) and in the B tool runs (window 8000, 1 file: `s23u-B-e2b-fp32-8000/deep-typed/deep-s02-t2.json:25`). B also has Status Code 9 (`s23u-B-e2b-fp32-8000/deep-typed/deep-t04-t1.json:25`, prefill work-group size). So a window error is not confined to windows above 7000. The C7000 run has 7 typed turns with no error; that is a small sample, not a margin.
