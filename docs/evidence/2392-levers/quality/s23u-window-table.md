# S23U E-4B FP32 window sweep (#2392 / #2403)

Device S23U (`192.168.31.248:5555`), debug build versionCode 5455, GPU backend. Memory from `lever_run.py mem`
(after Gemma load, after Arctic RAG, after Kokoro reply). Battery and temperature recorded per turn.

| Config | Model | Window | GL mtrack (GB) | PSS (GB) | MemAvailable (GB) | Engine error at window | Long chat (24 typed prefill) | Tools (t02, t03, t04, s01, s02) | Recall probes | Kill (5x) |
|---|---|---|---|---|---|---|---|---|---|---|
| A | E-4B FP32 | 4000 | 4.10–4.11 | 5.77 → 6.09 | 2.66–2.97 | none | not run in this table | see A records | invalid (slot collision, see PROGRESS) | 5/5 survived |
| B | E-2B FP32 | 8000 | 2.57–2.59 | 4.20 → 4.35 | 4.18–4.35 | none | 24-turn prefill from earlier pass | see B records | invalid (same as A) | 5/5 survived |
| C | E-4B FP32 | 8000 | 6.25–6.27 | 7.58 → 7.91 | 1.18–1.28 | Status Code 8 on recall-1 (over window) | 24 turns, 19 with resets | calls observed, not scored | 3/3 `generation_cancelled`, not counted | not run (battery 38–44%) |
| C7000 | E-4B FP32 | 7000 | 5.83 | 7.34 → 7.49 | 1.51–1.65 | none | not run | 7 typed turns complete, no resets | not run | not run |
| C6000 | E-4B FP32 | 6000 | 5.41 | 7.24 → 7.36 | 1.70–1.90 | none | not run | 6 of 6 complete; s01-t2 `generation_stopped=False` at 425 s | not run | not run |

## Notes
- **C at 8000 hit the over-window error.** The app estimate was about 4.4k while the engine held 7.5k at recall-1
  (`Status Code 8: ... 7511 tokens in the context + 513 input tokens >= 8000`). recall-4 and recall-8 then failed with
  `Status Code 13 / Task failed with state 7`. See PROGRESS-2392-AB.md, C section. Matches #2409's under-count
  shape; #2410's over-window message. Not confirmed against the issue text.
- **Memory at 7000 and 6000 stayed above the 1.5 GB stop line** (1.51 GB low at 7000, 1.70 GB at 6000), so 7000 and 6000 ran.
  At 8000 the stop line was already crossed on the first reading.
- **Precision not captured** for C, C7000 and C6000: the `activation=` line is not in the current logcat window.
  Config A's FLOAT32 line is from its earlier verify run. Unverified for C-series.
- **TTFT** not measured: the per-turn benchmark lines are in the saved logcat, but the thermal pauses (42 °C) skew them.
- **Kill survival** skipped for C: battery 38–44% during the run, below the 40% gate.
- **Recall for B** not rerun: battery below 40%.
- A 8000 tool outcomes are recorded as raw calls; they have not been scored against the expected intents.
