# #2392 memory levers: S23U A-vs-B measurements

Index for the #2392 evidence on the Samsung S23U (`<s23u-serial>`, SM-S918B, QTI FLAGSHIP, 10.8 GiB MemTotal).
Running log: `quality/PROGRESS-2392-AB.md`. Quality scores: `quality/SCORES.md`. Window sweep: `quality/s23u-window-table.md`.
Paired comparison: `quality/paired_table.py` writes `quality/paired_summary.json`.

## Decision

**Owner decision, 9 Dec 2026:** the S23U ships Gemma-4 E-4B with FP32 GPU activations at a 7000-token window.

Basis:
- Precision. PR #2395 (merged, `e6b698da9`), `docs/evidence/2395/SCORES.md`: S23U base digit copy 9/9 exact, but its
  activation column is `-` (`SCORES.md:11`), so the base precision is not captured in its log. S23U head on default
  precision 0/9 exact (8 corrupt). S23U rework at 7000 FP32 9/9 exact (d2-d3 6/6, d1 3/3). The default precision
  corrupted the digits; FP32 did not.
- Window. #2407 (merged) sets the FLAGSHIP defaults: E-4B 7000, E-2B 8000. `quality/s23u-window-table.md` shows
  `Status Code 8` (over window) at 8000 on E-4B (C run, recall-1). `Status Code 8` also occurs at 4000 on E-4B (A tool
  runs, 4 files) and at 8000 on E-2B (B tool run, 1 file), and B has one `Status Code 9`. So the 7000 choice rests on
  the C7000 run (6 typed turns, no engine error), a small sample and not a margin.
- Memory. MemAvailable low 1.51 GB at 7000 (1,510,068 kB, about 1.44 GiB). No stop line is defined in the committed
  files; earlier "1.5 GB stop line" wording is withdrawn.
- Quality. Config A (E-4B FP32 4000) scored above config B (E-2B FP32 8000) on the paired set: 23 of 33 pass versus
  15 of 33 (row 4). This ranks the two models at their measured windows only. It does not measure E-4B at 7000.

Outstanding measurements below are **not done** and do not block the decision.

## A-vs-B table

Config A = E-4B FP32, window 4000. Config B = E-2B FP32, window 8000. Decision column = E-4B FP32, window 7000 (the shipped
config). "Valid" means the committed run has a config check that applies to the same process: a READY event
(`stage=READY`), a budget line (`app_context_window=`), or a `/proc/<pid>/maps` `.litertlm` entry.

| # | Measurement | A: E-4B FP32 4000 | B: E-2B FP32 8000 | Decision: E-4B FP32 7000 |
|---|---|---|---|---|
| 1 | Config check in committed files | Quality folder (`quality/s23u-A-e4b-fp32-4000-quality/`): READY in 32 files, budget in 39 files (all `app_context_window=4000`), `activation=FLOAT32` in 35 files. Valid. The warm-up run has no config fields (see `quality/s23u-A-e4b-fp32-4000/README.md`). | Quality folder (`quality/s23u-B-e2b-fp32-8000-quality/`): READY in 33 files, budget in 40 files (all 8000), `activation=FLOAT32` in 39 files. Valid, but 8000 is also the hardware default fallback; model identity rests on the snapshot md5 restore (`quality/s23u-B-e2b-fp32-8000/README.md`). | Partial. Budget line `app_context_window=7000` in `quality/s23u-C7000-e4b-fp32/window/`. No READY and no activation line; precision not captured (`quality/s23u-window-table.md`, Notes). |
| 2 | Tool-call routing, early set (27 entries, 30 turns) | Measured. Routes LLM 22 / FAST 4 / NONE 4; `t04` not stopped (`quality/s23u-A-e4b-fp32-4000/early/tool_results.json`). Intent scoring not committed. | Measured. Routes LLM 22 / FAST 4 / NONE 4; `c03` not stopped (`quality/s23u-B-e2b-fp32-8000/early/tool_results.json`). Intent scoring not committed. | Not measured. |
| 3 | Quality, scored (45 entries each) | Measured. Summary: 33 scored, 12 excluded; of the 33, pass 23 / fail 10. Five further rows have status `none` (no scoring rule, `quality_score.py:57`), so 33 + 12 + 5 = 50 rows (`quality/s23u-A-e4b-fp32-4000-quality/scores.json`). | Measured. Summary: 35 scored, 10 excluded; of the 35, pass 16 / fail 18 / args_unverified 1; five `none` rows as in A (`quality/s23u-B-e2b-fp32-8000-quality/scores.json`). | Not measured. |
| 4 | Quality, paired (33 pairs scored in both) | Measured. Pass 23 / 33 scored, fail 10 (`quality/s23u-A-e4b-fp32-4000-quality/scores.json`). | Measured. Pass 15 / 33, args_unverified 1. 13 differing pairs: 12 pass/fail discordant (A pass, B fail on 10; A fail, B pass on 2) and 1 fail versus args_unverified. Produced by `quality/paired_table.py` from both `scores.json` files by id and turn; output `quality/paired_summary.json`. | Not measured. |
| 5 | Digit copy (S23U) | Not measured. | Not measured. | Measured in #2395: base 9/9 exact (precision not captured); default precision 0/9; FP32 rework 9/9 (`docs/evidence/2395/SCORES.md`). |
| 6 | Recall probes | Invalid: slot collision (`quality/s23u-window-table.md`, `quality/PROGRESS-2392-AB.md`). | Invalid: same cause. | Not run. |
| 7 | Memory after Gemma load (`memory/cfgA/summary.json`, `memory/cfgB/summary.json`) | Measured. PSS 5,771,338 kB; GL mtrack 4,099,992 kB; MemAvailable 2,965,440 kB. Not valid by the config rule: the memory sample has no READY, budget or maps lines. | Measured. PSS 4,204,516 kB; GL mtrack 2,574,896 kB; MemAvailable 4,353,836 kB. Not valid by the config rule (same reason). | Measured in window sweep: PSS 7.34–7.49 GB; MemAvailable low 1.51 GB at 7000 (`quality/s23u-window-table.md`). Not valid by the config rule: the budget line is from a later process, after the force-stop wipe, not the process that was sampled. |
| 8 | Kill survival, screen-off (5 trials each) | Measured. 5/5 survived; `killed: false`, `reply_completed: true` (`kill/trials/cfgA-trial-1..5.json`). Not valid by the config rule: no READY, budget or maps in `kill/`. | Measured. 5/5 survived (`kill/trials/cfgB-trial-1..5.json`). Not valid by the config rule (same reason). | Not run (window table: kill not run at 7000). |
| 9 | Speed, quality set | Measured. Scored rows only: TTFT median 7.29 s; wall median 50.6 s; prefill median 2645 tokens. Summary field, all 50 rows (incl. excluded and `none`): 7.32 s; 47.8 s; 2645. | Measured. Scored rows only: TTFT median 3.67 s; wall median 47.4 s; prefill median 2558 tokens. Summary field, all rows: 3.67 s; 43.95 s; 2585.5. No thermal check recorded for A or B. | Not measured. |
| 10 | Blind pairs | 33 pairs prepared (`quality/blind_pairs.json`). No judgement recorded. | Same as A. | Not measured. |
| 11 | Window sweep: engine errors | Status Code 8 in 4 tool-run files at window 4000 (`quality/s23u-A-e4b-fp32-4000/deep-typed/deep-s02-t2.json:25`, `deep-typed/deep-u02-t1.json:25`, `multi-typed/s01-t2.json:26`, `multi-typed/s02-t2.json:25`). | Status Code 8 in 1 tool-run file at window 8000 (`quality/s23u-B-e2b-fp32-8000/deep-typed/deep-s02-t2.json:25`); Status Code 9 in 1 (`deep-typed/deep-t04-t1.json:25`, prefill work-group size). | 7000: no engine error in 6 typed turns (C7000). Small sample; see Decision. |

The E-4B 8000 runs (`quality/s23u-C-e4b-fp32-8000/`) show `Status Code 8` at recall-1 (`deep-typed/recall-1.json:27`) and
`Status Code 13 / Task failed with state 7` at recall-4 and recall-8. They are the basis for the 8000 cap in #2407. Their
precision is not captured (`activation=FLOAT32` in 4 files only). They are not part of the A-vs-B table.

## Not measured

- E-4B FP32 at 7000 quality (the shipped config): not run.
- E-4B 7000 tool routing, recall probes, kill survival, speed: not run. Battery gate blocked kill and recall at 7000.
- Intent scoring of the early tool set for A and B (`early/tool_results.json` holds raw routes and replies).
- Recall probes for A and B: invalid (slot collision). Rerun not done.
- Blind-pair judgement: pairs exist, no preference recorded.
- Memory and kill survival with a config check. The committed `memory/` and `kill/` files do not carry READY, budget or
  maps lines. The snapshot restore is recorded in each config README, not in the run files.
- TTFT for the E-4B 8000 and 6000/7000 window runs: thermal pauses skew the per-turn benchmark lines.
- Screen-off memory kills on the S23U: still open under #2392 (not closed by this evidence).

## Mislabelling (kept)

Runs first filed as "config B / E-2B 8000" were **E-4B 8000**. Cause: `run_turns.py` deleted `kernel_db` per entry,
removing the `model_settings` row. The app fell back to the hardware default (8000), and the Auto preferred model
resolves to E-4B on FLAGSHIP. A live process check reported `gemma-4-E4B-it.litertlm` mapped; that maps output is not
committed.

The runs are kept under `quality/s23u-E4B-8000-mislabelled/` with a per-run table (READY not captured, budget line
`app_context_window=8000`, maps E-4B on rerun, not committed). `run_turns.py` no longer deletes `kernel_db`; it restores
per-config snapshots (`JANDAL_CONFIG=cfgA|cfgB`) with md5 checks. The snapshots are not committed; the script checks that
they exist before touching the device.

## Build and run-set record

The per-run `"build"` key in the summaries is a run label (for example `s23u-A-e4b-fp32-4000`), not an APK build.

| Run set | Build recorded | Source |
|---|---|---|
| S21, Gemma-4 E-2B default precision (quality and tool) | `debug 5451` | `quality/SCORES.md:7` |
| S23U, partial run (#2392) | build 5452, from commit `6499a0c48` | `PARTIAL.md` |
| S23U, window sweep (C series) | debug versionCode 5455 | `quality/s23u-window-table.md:3` |
| S23U, A and B run sets (quality, tool, memory, kill) | not recorded | not in committed files |
| S23U Android version | Android 17 (device of #2395, `docs/evidence/2395/README.md:30`) | not recorded for this run set |

## Evidence hygiene

- **Redaction (text files under this folder, post-run substitution).** Adb TCP address to `<adb-tcp>`; serials to
  `<s23u-serial>` and `<s21-serial>`; a personal name to `<name>`. Two phone-number fixtures (spaced and unspaced national format) to fixed placeholder numbers of the same length (`000 123 4567`, `0001234567`). The number is a fixture in prompts, expected values and replies; the substitution is consistent across them, so pass/fail is unaffected. The placeholders are not verified as valid national numbers. The originals remain in this branch's commit history and earlier blobs; history was not rewritten.
- **Logcat filter.** Non-allowed logcat headers were dropped from JSON `logcat`, `rebuild`, `events` and `truncated` lists:
  14,563 lines in 414 lists. Allowed tags: `KernelAI`, `KernelOOM`, `LiteRtInferenceEngine`, `MiniLMIntentClassifier`.
  Raw `.txt` logcat files were not filtered; `config-verify/logcat-cfgB-pid19788.txt` has only KernelAI lines.
- **Byte-identical duplicates removed.** 72 from `s23u-B-e2b-fp32-8000-quality-p1` and 28 from `-p2` (100 total).
  `quality/s23u-B-e2b-fp32-8000-quality/PROVENANCE.tsv` lists the 102 files with their source part; 2 are merged-only.
- **Invalid JSON, renamed.** `quality/s23u-E4B-8000-mislabelled/rerun-partial/c01-t1.partial.txt`, `c02-t1.partial.txt`,
  `tool_results.partial.txt`. Parse of all other tracked JSON succeeds.
- **Misfiled config evidence moved.** A folder's `maps-cfgA-pid19788.txt` and `logcat-cfgA.txt` were the config-B warm run
  (pid 19788, E-2B, budget 8000). Moved to `quality/s23u-B-e2b-fp32-8000/config-verify/` as `maps-cfgB-pid19788.txt` and
  `logcat-cfgB-pid19788.txt`.
- **Kept, not used for the counts above.** `s23u/c1-e4b-4000-attempt2-no-device.json` (all nulls; device not connected;
  kept as the record of the failed attempt). `kill/trials/cfgA-trial-1.prepatch.json` (trial run before the `kill_trial.py`
  change; the A survival count uses `cfgA-trial-1..5.json`).
- **Scripts.** `kill/kill_trial.py <serial> <lock-dir> <cfgA|cfgB> <probe|trial> <trial-no> <out-dir>` takes the device lock as the directory `<lock-dir>` (`/tmp/jandal-s23u.lock` for the S23U, `/tmp/jandal-s21.lock` for the S21): `mkdir`, then writes `owner` (`AGENT_ID`, pid, time). It exits with `device lock held` if the directory exists. On exit it removes the directory only if `owner` still holds its token. `run_turns.py` checks the snapshot files exist before touching the device and fails on `adb push` errors. The `logcat -c` calls were not changed.
- **Debug logging.** The verbose tool-call line (`verbose_tool_call: name=… request=…`) is gated on the debug build and a
  harness token. When enabled, it prints raw request arguments, including calendar fields. Check any new capture before
  committing. `tool_run.py` parses this line.

## Commits on this branch

See `git log origin/main..HEAD` on `docs/2392-memory-levers`. Evidence commits: `40e98997a` (kill survival),
`79ed735c8` (memory), `8c80b5288` (quality and blind pairs), `57c3b8bca` (window sweep). App-code commits `46689022a` and
`f812195f5` (tool-call log in `KernelAIToolSet.kt`) are reverted by `1d992cae8`; the PR diff contains no app-code change under `core/`.
Commit messages of `7aea8f29a` (subject) and `754b5c41d` (body) contain device addresses. History was not rewritten; merge by squash with a replaced message.

Do not merge — wait for review.
