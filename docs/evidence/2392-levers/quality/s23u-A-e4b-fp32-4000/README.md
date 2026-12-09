# Config A: E-4B FP32, context 4000 (S23U)

Config setup: `cfgA` snapshot (model_settings `gemma_4_e4b` = 4000; `preferred_conversation_model` = `GEMMA_4_E4B`), restored by `scripts/run_turns.py` `restore_config` with md5 checks. The snapshot files are not committed (`/tmp/cfg/cfgA-*`).

## Warm-up run `warm-A` (2026-12-07 06:26): config facts not committed

The committed warm-up record is `config-verify/warm-A.json` (Gemma reply about the Moon, 51 s wall). It has no READY, budget or maps field. The earlier README stated three facts for this run; none of them is in the committed files:

| Fact | Status |
|---|---|
| READY event | Not committed (`jandal_events.log` is not in the repository). |
| Budget line `app_context_window=4000` | Not committed. The file previously filed here as `logcat-cfgA.txt` is the config-B warm run (pid 19788, `app_context_window=8000`). Moved to `../s23u-B-e2b-fp32-8000/config-verify/logcat-cfgB-pid19788.txt`. |
| Live model E-4B | Not committed. `maps-cfgA-pid19788.txt` maps `gemma-4-E2B-it.litertlm` (pid 19788, config-B run). Moved to `../s23u-B-e2b-fp32-8000/config-verify/maps-cfgB-pid19788.txt`. The E-4B maps for pid 19002 cited by the earlier README are not in the repository. |

Config evidence for the A runs is in the quality folder, not the warm-up: `quality/s23u-A-e4b-fp32-4000-quality/` holds 39 budget lines, all `app_context_window=4000`, plus READY and `activation=FLOAT32` lines.

## Runs in this folder

Tool runs (`early/`, `deep/`, `deep-typed/`, `multi-typed/`, `list-probe/`), quality set in `../s23u-A-e4b-fp32-4000-quality/`. Engine errors (Status Code 8 in 4 files) are listed in `../s23u-window-table.md`, Notes. Memory: `../../memory/cfgA/summary.json`. Kill survival: `../../kill/trials/cfgA-trial-1..5.json`.

Do not merge — wait for review.
