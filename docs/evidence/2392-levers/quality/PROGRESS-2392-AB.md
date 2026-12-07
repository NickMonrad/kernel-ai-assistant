# #2392 A vs B progress log (S23U)

Status at pause (owner paused the device for the #2397 S23U drag check):

- Battery: 43% (charging on USB), temperature 36.8 °C at pause.
- Lock `/tmp/jandal-s23u.lock` released after this note.
- cfgA, tool prompts early: 15 of 27 entries done (`s23u-A-e4b-fp32-4000/early/tool_results.json`). Config verified on every Gemma turn: `app_context_window=4000`. No calendar denials recorded so far.
- Runner fix: `tool_run.py` `config_lines()` now returns its dict (before it returned None).
- Deep harness written, not yet run: `deep_run.py` (one long conversation past 2,048 tokens and the 75% reset, then all 27 prompts). Usage: `JANDAL_CONFIG=cfgA deep_run.py <serial> s23u-A-e4b-fp32-4000 <prefill_turns>`.

Next step on resume: `JANDAL_CONFIG=cfgA python3 tool_run.py 192.168.31.248:5555 s23u-A-e4b-fp32-4000 --mode early --chunk-min 20` (the runner skips finished entries; `w01` is done, so it resumes at the next unfinished entry), then the cfgB early run, then deep A and deep B, memory, kill survival, numbers, quality, speed, blind pairs, cleanup.

Battery gate: generation only at ≥50%. The gate is the same in the runner.

## Update: reply extractor, backfill, deep history check

- Reply extractor fixed in `scripts/run_turns.py`: `reply_from_nodes` returns `(text, source)`; falls back to `reply_fallback` (text above the composer footer, after any earlier bubble with the prompt head) when the sent bubble is not on screen. Each record gets `reply_source` (`bubble` or `ui_fallback`).
- Backfill: `quality/backfill_replies.py` filled empty replies from per-turn `ui_nodes`. Source tag `ui_fallback_backfill_visible_text_only`. Filled 6 turns: cfgB early `u03-t1` (1); cfgA deep prefill `prefill-2,3,5,7,8` (5). cfgA early and cfgA deep tools had none empty.
- Caveat: the UI dump holds only on-screen nodes. `u03-t1` starts at "Step 3", so its reply is a visible fragment, not the full answer. Backfilled replies are not guaranteed complete. Re-running those turns needs the phone; not done.
- `quality/recover_replies.py` is stale (reads `results.json`, which these folders do not have; joins all long nodes, so it can pull in earlier bubbles). Not used. Owner to decide removal.
- **Correction: the "fixed part ≈ 2,400, no room for history" reading was wrong.** `estimated_prior_fixed_tokens` is set at `ChatViewModel.kt:3750` from `systemPromptWithHistory`, so it is system + tools + selected history + RAG. It includes kept history. The no-history baseline is not logged yet.
- Logged numbers, live logcat (one generation, 11:41, cfgA): `estimated_prior_fixed_tokens=2400 current_prompt_excluding_rag_tokens=1647 app_context_window=4000 resolved_token_cap=4000`. KernelOOM on that turn: `tokens_in_use=0 budget=4000 threshold=3000 proactive_reset=false`. KernelOOM is logged at `ChatViewModel.kt:3585`, before the estimate is set at 3750, so the two values are not directly comparable (from line order, not run-verified).
- What is not known for cfgA deep: kept-turn count, baseline, history size. The saved cfgA records keep only the window; the budget lines were not kept. So the deep A history cannot be stated as a number. The earlier "near-empty history" inference is withdrawn.
- Harness change (no app change): `run_turns.logcat_metrics` now keeps `generation_context_budget`, `KernelOOM`, `CONV_REBUILD_TRIGGER`, `Context truncated`. `deep_run.py` stores parsed `budget` per turn (attempt 1) and `fill_table()` computes history = prior_fixed − baseline, room = window − 1024 − baseline, fill = history / room. The baseline is prefill turn 1 (fresh chat, no history).
- Recall probe (`deep_run.py`, after the tool prompts for both configs, same position): questions for prefill notes 1, 4, 8 (bakery, budget, menu). Remembered = topic keyword in the reply. Keyword scoring is automatic; owner reviews the replies.
- cfgA baseline: a fresh-chat turn with the budget line would give it. Not run; needs a device run; owner decides.
- Stale: `quality/recover_replies.py` (reads `results.json`, joins all long nodes). Not used; mark for removal.
- Battery at this entry: 38%, 39.6 °C. Gate: chunk start needs ≥40%. Device not touched in this step beyond reads.
