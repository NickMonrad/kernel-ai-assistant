# #2392 memory levers: S23U A-vs-B measurements

Index for the #2392 evidence on the Samsung S23U (`RFCW11265XH`, SM-S918B, QTI FLAGSHIP, 10.8 GiB).
Running log: `PROGRESS-2392-AB.md`. Quality scores: `quality/SCORES.md`. Window sweep: `quality/s23u-window-table.md`.

## Decision

**Owner decision, 9 Dec 2026:** the S23U ships Gemma-4 E-4B with FP32 GPU activations at a 7000-token window.

Basis:
- Precision. PR #2395 (merged, `e6b698da9`), `2395/SCORES.md`: S23U base (FP32) digit copy 9/9 exact. S23U head on
  default precision 0/9 exact (8 corrupt). S23U rework at 7000 FP32 9/9 exact (d2-d3 6/6, d1 3/3). The default
  precision corrupted the digits; FP32 did not.
- Window. #2407 (merged) sets the FLAGSHIP defaults: E-4B 7000, E-2B 8000. The sweep in `quality/s23u-window-table.md`
  shows 8000 on E-4B hit `Status Code 8` (over window) at recall-1, and the 1.5 GB memory stop line was already crossed
  on the first reading. 7000 and 6000 stayed above the stop line and ran without an engine error.
- Quality. Config A (E-4B FP32 4000) scored above config B (E-2B FP32 8000) on the paired quality set (table row 3).
  This ranks the two models only at their measured windows. It does not measure E-4B at 7000 (not run).

Outstanding measurements below are **not done** and do not block the decision.

## A-vs-B table

Config A = E-4B FP32, window 4000. Config B = E-2B FP32, window 8000. Decision column = E-4B FP32, window 7000 (the shipped
config). "Valid" means the committed run has a config check: a READY event (`stage=READY`), a budget line
(`app_context_window=`), or a `/proc/<pid>/maps` `.litertlm` entry.

| # | Measurement | A: E-4B FP32 4000 | B: E-2B FP32 8000 | Decision: E-4B FP32 7000 |
|---|---|---|---|---|
| 1 | Config check in committed files | Measured. Quality folder: READY in 32 files, budget in 39, `activation=FLOAT32` in 35 (`quality/s23u-A-e4b-fp32-4000-quality/`). Valid. | Measured. Quality folder: READY in 33, budget in 40, `activation=FLOAT32` in 39 (`quality/s23u-B-e2b-fp32-8000-quality/`). Valid. | Partial. Budget line `app_context_window=7000` in `quality/s23u-C7000-e4b-fp32/window/`. No READY and no activation line; precision not captured (`quality/s23u-window-table.md`). |
| 2 | Tool-call routing, early set (27 entries, 30 turns) | Measured. Routes LLM 22 / FAST 4 / NONE 4; `t04` not stopped (`quality/s23u-A-e4b-fp32-4000/early/tool_results.json`). Intent scoring not committed. | Measured. Routes LLM 22 / FAST 4 / NONE 4; `c03` not stopped (`quality/s23u-B-e2b-fp32-8000/early/tool_results.json`). Intent scoring not committed. | Not measured. |
| 3 | Quality, scored (45 entries each) | Measured. Scored 33, excluded 12; pass 23 / fail 10 (`quality/s23u-A-e4b-fp32-4000-quality/scores.json`). | Measured. Scored 35, excluded 10; pass 16 / fail 18 / args_unverified 1 (`quality/s23u-B-e2b-fp32-8000-quality/scores.json`). | Not measured. |
| 4 | Quality, paired (33 entries scored in both) | Measured. Pass 23 / 33. | Measured. Pass 15 / 33, args_unverified 1, 13 discordant pairs. Derived from both `scores.json` files by id+turn; the paired script is not committed. | Not measured. |
| 5 | Digit copy (S23U) | Not in this set. | Not in this set. | Measured in #2395: base FP32 9/9; default precision 0/9; FP32 rework 9/9 (`docs/evidence/2395/SCORES.md`). |
| 6 | Recall probes | Invalid: slot collision (`quality/s23u-window-table.md`, `PROGRESS-2392-AB.md`). | Invalid: same cause. | Not run. |
| 7 | Memory, after Gemma load (`memory/cfgA/summary.json`, `memory/cfgB/summary.json`) | Measured. PSS 5,771,338 kB; GL mtrack 4,099,992 kB; MemAvailable 2,965,440 kB. Not valid by the config rule: no READY, budget or maps fields in `memory/`. | Measured. PSS 4,204,516 kB; GL mtrack 2,574,896 kB; MemAvailable 4,353,836 kB. Not valid by the config rule (same reason). | Measured in window sweep: PSS 7.34–7.49 GB; MemAvailable 1.51–1.65 GB (`quality/s23u-window-table.md`). Valid: budget line in `quality/s23u-C7000-e4b-fp32/window/`. |
| 8 | Kill survival, screen-off (5 trials each) | Measured. 5/5 survived; `killed: false`, `reply_completed: true` (`kill/trials/cfgA-trial-1..5.json`). Not valid by the config rule: no READY, budget or maps in `kill/`. | Measured. 5/5 survived (`kill/trials/cfgB-trial-1..5.json`). Not valid by the config rule (same reason). | Not run (window table: kill not run at 7000). |
| 9 | Speed, quality set (`scores.json` summaries) | Measured. TTFT median 7.32 s; wall median 47.8 s; prefill median 2645 tokens. | Measured. TTFT median 3.67 s; wall median 43.95 s; prefill median 2585.5 tokens. Thermal pauses noted in `s23u-window-table.md` affect TTFT. | Not measured. |
| 10 | Blind pairs (33 pairs) | Prepared: `quality/blind_pairs.json`. Key kept local. Judgement not recorded. Not measured. | Same as A. | Not measured. |
| 11 | Window sweep (memory and engine error) | 4000: no engine error (`s23u-window-table.md`). | 8000: no engine error on the B runs (`s23u-window-table.md`). | 7000: no engine error; stop line held (1.51 GB low). |

The E-4B 8000 runs (`quality/s23u-C-e4b-fp32-8000/`) show `Status Code 8` at recall-1 and are the basis for the 8000 cap
in #2407. Their precision is not captured (`activation=FLOAT32` in 4 files only). They are not part of the A-vs-B table.

## Not measured

- E-4B FP32 at 7000 quality (the shipped config): not run.
- E-4B 7000 tool routing, recall probes, kill survival, speed: not run. Battery gate blocked kill and recall at 7000.
- Intent scoring of the early tool set for A and B (`early/tool_results.json` holds raw routes and replies).
- Recall probes for A and B: invalid (slot collision). Rerun not done.
- Blind-pair judgement: pairs exist, no preference recorded.
- Memory and kill survival with a config check. The committed `memory/` and `kill/` files do not carry READY, budget or
  maps lines. The snapshot restore is recorded in each README, not in the run files.
- TTFT for the E-4B 8000 and 6000/7000 window runs: thermal pauses skew the per-turn benchmark lines.
- Screen-off memory kills on the S23U: still open under #2392 (not closed by this evidence).

## Mislabelling (kept)

Runs first filed as "config B / E-2B 8000" were **E-4B 8000**. Cause: `run_turns.py` deleted `kernel_db` per entry,
removing the `model_settings` row. The app fell back to the hardware default (8000), and the Auto preferred model
resolves to E-4B on FLAGSHIP. The live process mapped `gemma-4-E4B-it.litertlm`.

The runs are kept under `quality/s23u-E4B-8000-mislabelled/` with a three-fact table per run (READY not captured,
budget line `app_context_window=8000`, maps showing E-4B on rerun). Config-B folders hold only pointer READMEs.
`run_turns.py` no longer deletes `kernel_db`; it restores per-config snapshots (`JANDAL_CONFIG=cfgA|cfgB`) with md5 checks.

## Commits on this branch

See `git log origin/main..HEAD` on `docs/2392-memory-levers`. Evidence commits: `40e98997a` (kill survival),
`79ed735c8` (memory), `8c80b5288` (quality and blind pairs), `57c3b8bca` (window sweep). App-code commits, debug only:
`46689022a`, `f812195f5` (tool-call log in `KernelAIToolSet.kt`, gated on `BuildConfig.DEBUG`). `tool_run.py` parses
that log line.
