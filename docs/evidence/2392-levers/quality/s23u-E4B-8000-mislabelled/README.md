# E-4B FP32, context 8000 (mislabelled as "config B")

These runs were labelled `s23u-B-e2b-fp32-8000`. They were not E-2B. They are a tool-call sample for E-4B FP32 at window 8000. They are not scored for quality.

## Why the label was wrong
- The driver deleted `kernel_db` at the start of each entry (earlier `run_turns.py`). That removed the `model_settings` row.
- With no row, the app uses the hardware default context window (8000 on this flagship).
- Preferred model is Auto, which resolves to E-4B on FLAGSHIP.
- A live process check at stop (pid 29013) reported `gemma-4-E4B-it.litertlm` mapped. That maps output is not committed; the claim rests on the run notes.

## The three verification facts, per run
| Run | READY event | `app_context_window` | `.litertlm` mapped |
|---|---|---|---|
| firstpass-noreply | not captured | 8000 (budget line, logcat) | not captured (replies were empty, see its `NOTE.md`) |
| rerun-partial | not captured | 8000 (budget line, logcat) | E-4B (live maps, pid 29013, at stop; not committed) |

Model name is not written to logs or UI. The E-4B identity is from the maps check only, and that check's output is not in the repository.

## Contents
- `firstpass-noreply/`: 27 prompts' tool-call logs. Replies were empty because of the UI-dump path bug (fixed in `754b5c41d5`). Tool calls are valid. Not scored for replies. Includes `invalid_app_dead.json` (entries lost to the focus failure), `router_taken_tier2.json`, `NOTE.md`.
- `rerun-partial/`: the rerun stopped after c01 and c02. The three files were committed as `.json` but are not valid JSON (fragments without the outer object, plus a stray `"Extra data"` in each). They are renamed `*.partial.txt`. Non-allowed logcat lines (`PermissionService`) were removed from `c01-t1.partial.txt` and `c02-t1.partial.txt`. `tool_results.partial.txt` has no logcat headers.

## Status
Kept, not deleted. Recorded as a third config (E-4B 8000) for tool calls only. Not used for A-vs-B quality or numbers. The window-table engine error rows for 8000 (`../s23u-window-table.md`) come from the C runs, not from these.

Do not merge — wait for review.
