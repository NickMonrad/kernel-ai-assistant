# E-4B FP32, context 8000 (mislabelled as "config B")

These runs were labelled `s23u-B-e2b-fp32-8000`. They were not E-2B. They are a valid E-4B FP32 8000 tool-call sample.

## Why the label was wrong
- The driver wiped `kernel_db` at the start of each entry (`run_turns.py`). That deleted the `model_settings` row.
- With no row, the app uses the hardware default context window (8000 on this flagship).
- Preferred model is Auto, which resolves to E-4B on FLAGSHIP.
- Live process check at stop: `/proc/<pid>/maps` maps `gemma-4-E4B-it.litertlm` (pid 29013). No E-2B file was mapped.

## The three verification facts, per run
| Run | READY event | `app_context_window` | `.litertlm` mapped |
|---|---|---|---|
| firstpass-noreply | not captured | 8000 (budget line, logcat) | not captured (replies were empty, see its NOTE.md) |
| rerun-partial | not captured | 8000 (budget line, logcat) | E-4B (live maps, pid 29013, at stop) |

Model name is not written to logs or UI. The E-4B identity is from the maps check only.

## Contents
- `firstpass-noreply/`: 27 prompts' tool-call logs. Replies were empty because of the UI-dump path bug (fixed in `754b5c41d5`). Tool calls are valid. Not scored for replies. Includes `invalid_app_dead.json` (entries lost to the focus failure) and `router_taken_tier2.json`.
- `rerun-partial/`: the rerun stopped after c01 and c02. `tool_results.json` in this folder is malformed (it was committed in a partial state); the per-turn JSON is valid.

## Status
Kept, not deleted. Scored as a third config (E-4B 8000) only for tool calls. Not used for A-vs-B quality or numbers.
