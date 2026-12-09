# Config B: E-2B FP32, context 8000 (S23U)

Config setup: `cfgB` snapshot (model_settings `gemma_4_e2b` = 8000 and `gemma_4_e4b` = 8000; `preferred_conversation_model` = `GEMMA_4_E2B`), restored by `scripts/run_turns.py` `restore_config` with md5 checks. The snapshot files are not committed (`/tmp/cfg/cfgB-*`).

Earlier runs filed here were E-4B 8000 (mislabelled). They live in `../s23u-E4B-8000-mislabelled/`.

## Warm-up run `warm-B` (pid 19788)

| Fact | Value | Source |
|---|---|---|
| READY event | Present in the quality folder (`../s23u-B-e2b-fp32-8000-quality/`). Not in `config-verify/`. | quality folder |
| Budget line | `app_context_window=8000` | `config-verify/logcat-cfgB-pid19788.txt` (moved here from `s23u-A-e4b-fp32-4000/config-verify/`) |
| Live model | `gemma-4-E2B-it.litertlm` (`/proc/19788/maps`) | `config-verify/maps-cfgB-pid19788.txt` (moved from the A folder) |
| Engine | `backend=GPU activation=FLOAT32 reason=float32 soc_manufacturer=QTI tier=FLAGSHIP` | `config-verify/logcat-cfgB-pid19788.txt` |

Caveat on the budget line: 8000 is also the hardware-default fallback on this flagship, so the line alone does not separate config B from the fallback. Model identity rests on the snapshot md5 restore, which is not recorded in the run files. The maps file is the only per-process model evidence.

Warm-up reply (Gemma, 50 s wall): `config-verify-warm-B.json`.

## Runs in this folder

Tool runs (`early/`, `deep/`, `deep-typed/`, `multi-typed/`, `list-probe/`, `history-verify/`), quality set in `../s23u-B-e2b-fp32-8000-quality/` (parts `-p1` and `-p2`, merged; provenance in `../s23u-B-e2b-fp32-8000-quality/PROVENANCE.tsv`). Engine errors (Status Code 8 and 9) are listed in `../s23u-window-table.md`, Notes. Memory: `../../memory/cfgB/summary.json`. Kill survival: `../../kill/trials/cfgB-trial-1..5.json`.

Do not merge — wait for review.
