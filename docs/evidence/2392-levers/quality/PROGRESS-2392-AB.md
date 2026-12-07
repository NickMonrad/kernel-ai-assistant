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
- **Deep history is not deep at 4000.** Evidence:
  - Logged budget line (one generation, 11:41): `estimated_prior_fixed_tokens=2400`, `current_prompt_excluding_rag_tokens=1647`, `resolved_token_cap=4000`. Fixed part plus current prompt already ≈ 4,047, the whole budget. Room left for history ≈ 0 on that turn.
  - `KernelOOM` line on the same turn: `tokens_in_use=0 budget=4000 threshold=3000 proactive_reset=false`.
  - Selector: `ContextWindowManager.selectHistory` keeps the newest turns that fit the budget and does not log. Kept-turn count is not recorded anywhere, so it cannot be reported per turn from saved records.
  - Saved records lack these lines: `run_turn` keeps only a fixed key list in `logcat_metrics` (no `generation_context_budget`, no `KernelOOM`). The budget lines I cite come from live logcat, not from the saved files.
  - Conclusion [INFERENCE from one logged turn, not verified per turn]: the deep A prompts most likely ran with near-empty history. The 8 prefill turns (~350 tokens each) were probably trimmed by the selector, so the 75% reset was probably not exercised at 4000.
- Proposal (not run; owner decides):
  1. Log per turn: add `generation_context_budget`, `KernelOOM` and a selector line (kept turns, kept tokens) to `logcat_metrics`. Add a `Log.d` in `selectHistory` (debug build only) reporting kept turn count and estimated tokens.
  2. At 4000, history room is about 1,600 tokens after the 2,400 fixed part. Reaching the 3,000 threshold needs the current prompt small and history near 600 tokens above fixed; that is a near-empty test. Report A's deep result as "history ceiling ≈ 1,600 tokens", not as 75% fill.
  3. At 8000, history room is about 5,600 tokens (assuming the same fixed part; verify from the B budget line). Prefill ~14 turns (~350 tokens each) to pass 6,000 total should exercise the 75% reset. Verify with the logged kept-turn count before trusting it.
  4. Alternative for A: longer prefill turns (~800 tokens) so the selector is forced to trim and the kept history sits at its ceiling; log kept turns to prove it.
- Battery at this entry: 38%, 41.6 °C. Gate: chunk start needs ≥40%. Phone not touched in this step.
