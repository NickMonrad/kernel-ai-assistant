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
- Recall probe v1 (keyword on topic) is withdrawn; see the section below.
- cfgA baseline: a fresh-chat turn with the budget line would give it. Not run; needs a device run; owner decides.
- Stale: `quality/recover_replies.py` (reads `results.json`, joins all long nodes). Not used; mark for removal.
- Battery at this entry: 38%, 39.6 °C. Gate: chunk start needs ≥40%. Device not touched in this step beyond reads.

## Update: budget capture, recall v2, slow cfgA tool turns (host side; device paused at 37%)
- **cfgA recall v1 invalid.** `recall-1` reached a tool: `skill|search_memory|route=LLM_TOOL|success=true`, reply "No relevant memories found matching 'first note'". It tested memory search, not chat. `recall-4` replied "no notes in context". Both moved aside, not counted: `recall-invalid-v1-reworded-probe.json`, `recall-1-invalid-v1.json`, `recall-4-invalid-v1.json`. `recall-8` never ran.
- **Recall v2.** Each question names the topic and asks for the session number: note 1 Harbour Road bakery, note 4 shared household budget, note 8 vegetarian harvest menu. All eight prefill bodies are identical, so the session number is the only note-specific fact. Remembered = that number standalone in the reply (regex, tested on 8 sample replies). `plain_chat` = no skill/route event in that turn; a routed probe is not valid chat recall. Replies still need owner review.
- **Budget capture (harness only).** All 29 saved cfgA deep turns have `budget=None`. The line is on the device (`generation_context_budget` at 12:53:57.299, the same ms as `recall-4` generation START), but the saved per-turn capture does not contain it. Cause not found. Fix: `run_turns.logcat_all` merges the broad capture with `logcat -d -s KernelAI:D KernelOOM:D` taken after END. Not yet verified on device. Verify on one turn: `budget` non-None, equal to the device line.
- **Slow cfgA tool turns (>120 s), battery and temperature at turn start** (from `tool_results.json`):
  - `t04` turn 1: 208.4 s, 42 %, 37.5 °C, stopped.
  - `r03` turn 1: 227.2 s, 40 %, 41.2 °C, stopped.
  - `s01` turn 2: 425.6 s, 38 %, 41.6 °C, `generation_stopped=False`. Reply is complete (a clarification question, route `NONE`, no tool). Its per-turn `events` list is empty, so the stop state cannot be checked from the saved data. Tool-run records (`tool_run` path) carry an empty `events` field on every turn, so the `plain_chat` check only works on recall probes (`run_turn` path).
  - `s03` turn 2: 121.0 s, 38 %, 39.3 °C, stopped.
  - Speed comparisons with these turns are not valid until the timing gap in `s01` turn 2 is explained (wait deadline vs real generation).
- Last chunk record (`chunks.json`): started 12:34:34, 42 %, 34.4 °C. The `l05`–`s03` and recall-1/4 run ran in that chunk.
- Battery at this entry: 37 %, 41.5 °C. Under the 40 % start gate; device not touched in this step.

## Prefill parity (A vs B)
- Both configs build prefill turns with `deep_run.prefill_text(i)` (same function, same 8 topics). A saved prompts (`s23u-A-e4b-fp32-4000/deep/prefill-*.json`) match the generator exactly; sha256(json of the 8 prompts)[:16] = `61b67ca278960bae`. B's prefill must report the same hash before its tool prompts.

## Update: capture verified, cfgA recall v3 (plain chat), baselines A and B
- **Capture (tagged logcat).** Verified on probe-test-1 and recall-4/-8: budget captured (window 4000, prior_fixed 2530 to 2544). recall-1 (run 3) had `budget=None`: the capture still misses lines sometimes. Not closed.
- **cfgA recall v3, all plain chat (`plain_chat=True`):**
  - recall-1 (bakery): not remembered. Reply: "That information isn't in the context I have." Budget missing (see above).
  - recall-4 (budget): not remembered. Reply: "I cannot find a session number ... in the context you provided."
  - recall-8 (menu): not remembered. Reply: "I'm not sure what you mean ... hasn't been shared." Earlier wording routed to `search_memory` (`recall-8-invalid-v2.json`, not counted); the second wording is in `recall.json`.
- **Routing:** the "Earlier in this chat ... notes ... which session number" wording routed to `search_memory` (`recall-1/4-invalid-v2.json`, not counted). Memory words trigger the tool. Only the wording above stayed in plain chat.
- **cfgA baseline (fresh chat, `baseline_run.py`):** window 4000, prior_fixed 2595, current prompt 245. Recall-turn prior_fixed (2530 to 2544) is below this baseline, so the estimated kept history at recall time is about zero. An app estimate, not a token count.
- **cfgB baseline (fresh chat):** window 8000, prior_fixed 2595, current prompt 245. Same as A, so the fixed part is identical across configs.
- **cfgB baseline reply capture:** "The user is asking for a one-line summary of my capabilities. I need to synthesize ..." This is reasoning text, not the answer. Reply capture issue on B's side; check later B replies before scoring them.
- **B prefill attempt 1:** not started. The chunk gate read 39% at start and stopped before any turn or wipe. Lock released. Prefill parity hash to check: `61b67ca278960bae`.
- **Probe-test turns** (`probe-test-*.json`, `recall-8-v2-plain.json`) are in the deep folder; they are extra turns in the cfgA chat, after the tool prompts.
- Battery at pause: 39 %, 39 °C.

## Update: B prefill attempt 1 (paused; not valid as prefill yet)
- Battery at start 41 %, 35.5 °C. Paused at 10 turns: chunk limit, then 42.3 °C (10-min pause rule). Lock released at 38 %.
- **Routing on B prefill (E-2B):** turns 3, 5 and 8 went to `intent|unknown_intent|route=LLM_TOOL|success=false` (reply "run_intent I couldn't do that one"). Turn 9 went to `intent|list_notes|route=LLM_TOOL|success=true` (reply "run_intent No notes found."). These are tool outputs, not summaries. A's 8 prefill turns had none. Turns 1, 2, 4, 6, 7 are real summaries. Turn 10 reply is truncated to "Kia ora,".
- **Fill metric invalid on this build.** `ChatViewModel.kt` (3679–3690) replays history into the system prompt only when `needsHistoryReplay`, `proactiveReset` or `turnCountReset` is set. The debug build's GPU per-turn reset is off by default, so normal turns keep history in the engine's KV cache and the budget line's `prior_fixed` does not include it. The B fill of 0.015 (history_est 64) therefore does NOT measure history. The same applies to the cfgA recall reading (kept history ≈ 0): that reading is also not a history measurement.
- **KernelOOM / rebuild lines missing** from all 10 saved B prefill turns (only budget captured). Earlier probe turns had KernelOOM. Not resolved; the tagged capture may miss these lines.
- **Baseline comparison:** `fill_table` baseline (prefill turn 1) is 2579, the fresh baseline run is 2595. The 16-token gap is noise in the app estimate.
- **Reply check:** B baseline reply is reasoning text ("The user is asking … I need to synthesize …"). Not scored.
- **Prefill parity:** the 10 B prompts match `prefill_text(i)` (see hash line above).
- Decision needed before more device work: (a) measure history from engine `tokens_in_use` (needs a verified per-turn capture), or (b) run the debug switch that forces history replay (changes the test condition for B; must be the same for A), and (c) accept or reword prefill prompts that route on E-2B.

## Update: history measure fails; reply extraction fixed (host work)
- **Retraction.** The earlier "KernelOOM lines missing from B prefill turns" was my error: I read a key the saved records do not have. The raw `logcat` lists contain the lines (`budget_numbers` parses them). Capture is fine.
- **`tokens_in_use` is not the engine's count.** `ChatViewModel.kt:3585` logs `estimatedTokensUsed`, the app's running estimate (adds at lines 4274, 4346, 4403). It is not the KV-cache token count. `proactiveReset` fires when it exceeds 75% of the budget (line 3580), which rebuilds the chat and replays history.
- **Verification FAILED on saved data.** B prefill turns 1 and 2 (one chat, consecutive) both log `tokens_in_use=0 threshold=6000`. Turns 1 to 10 all read 0. A probe-test-1 (cfgA, harness path) reads 0 with threshold 3000.
- **Cause (source).** The harness sends prompts via `am start --es chat_input`. `MainActivity` → `KernelNavHost` → `ChatScreen.kt:335` → `submitInitialQueryIfNeeded` (`ChatViewModel.kt:2338`), which sets `needsConversationReset = true` (line 2366). That path zeroes `estimatedTokensUsed` (line 2560) and, via `wasConversationReset`, sends an empty history (line ~3685, `history_replay_skipped=true`). So every harness turn starts with no history. The B prefill built no history, so its fill is 0 by construction. The cfgA recall probes ran without any chat history: their negatives are expected from that and say nothing about the model's memory. This is a source-level finding; the device logs for `history_replay_skipped` are not captured in the saved records, so confirm on device before a rerun.
- **A recall `tokens_in_use`:** not in the captures (`recall.json` probes have no logcat). Unmeasured. Not rerun, per owner.
- **Reply extraction fixed.** `scripts/run_turns.py`: `reply_kind()` returns `answer`, `tool_output` (run_intent/search_memory/... text), or `reasoning_leak` (text starting "The user is/wants…", "I need to", "Let me", "I should", "The request"). The UI shows a "Thinking" header followed by the next node; that node is the answer, or the leaked reasoning when the model emits no answer.
- **Backfill (`quality/backfill_replies.py`).** Recomputed every record's reply from its nodes. Changed replies keep `reply_v1`. Results: A changed 5 (empty replies filled from nodes); B changed 3 (2 reasoning leaks set to reply=None, 1 empty filled). B kinds: 23 answer, 17 tool_output, 2 reasoning_leak (baseline, s02-t1). A kinds: 54 answer, 27 tool_output.
- **B baseline:** no answer exists in its nodes. The only text is the leaked reasoning. Reply=None; the baseline budget values are unaffected.
- **Routed B prefill:** turns 3, 5, 8 (`unknown_intent`, LLM_TOOL, failure), 9 (`list_notes`, LLM_TOOL, success). Kind tool_output. Recorded, not reworded.
- **Decision needed (not run):** to measure history, prompts must enter through the normal input path (typed in the chat box, `sendMessage`), not `chat_input`. That changes the input method for prefill and recall, so A and B would both have to be rerun in it. Tool turns can stay on the intent path if that is what the owner wants for them. Device work waits for 40%.

## Status: earlier history-dependent results are NO HISTORY (harness path), not counted
Harness path (`am start --es chat_input`) starts every turn with `needsConversationReset` (ChatViewModel.kt:2366 → 2560): the chat history is dropped each turn (source; device `history_replay_skipped` line is captured after the fix but not yet seen on device for a harness turn).
- **Kept, NOT counted (no history, harness path):**
  - `s23u-*/deep/` as a whole: prefill-1..10 (B) and prefill-1..8 (A), `prefill.json`, `tool_results.json` (27 entries), `recall.json` (v3, `recall-invalid-*`), `probe-test-*`, `recall-8-v2-plain.json`.
  - Multi-turn early entries s01, s02, s03 in `s23u-A-e4b-fp32-4000/early/`, `s23u-B-e2b-fp32-8000/early/`, and `s23u-E4B-8000-mislabelled/`: turn 2 had no history. Entries marked invalid. Rerun typed for both configs (see plan).
- **Single-turn early entries** (no t2): not history-dependent; kept and counted as before.
- **Baselines** (`baseline.json`, fresh chat, one turn): not history-dependent; kept. A's baseline reply is valid; B's baseline reply is `reasoning_leak` (reply=None).
- Old `deep/` folder names are untouched; new history results go to `<label>/deep-typed/` and `<label>/history-verify/`.

## Host-side changes (typed path)
- `scripts/run_turns.py`: `typed_turn()` types into the composer (EditText bounds from uiautomator), checks the typed text reads back exactly and Send is enabled, then taps Send and waits for END. Fails closed (no send) otherwise. Prompts must be printable ASCII without `%` (`input text` escaping). `history_replay_skipped` now captured in tagged logcat.
- `quality/deep_run.py --typed`: prefill and tool and recall turns through `typed_turn`; output `<label>/deep-typed/`. Prefill fill = logged app estimate `tokens_in_use` ÷ the send's budget (`typed_rows`); stop at ≥0.75 or the cap (pass 24).
- `quality/history_verify.py <serial> <label>`: two typed turns in a fresh chat (code word HARBOUR-7). Verified only if the estimate grows AND turn 2 has the code.
- Escaping tested host-side: round-trip OK, pieces ≤120 chars.

## Device plan (waits for 40%, lock required)
1. `history_verify.py` for cfgB, then cfgA. Both must pass before anything else.
2. B typed prefill: `deep_run.py --typed <serial> s23u-B-e2b-fp32-8000 24 --until-fill 0.75 --chunk-min 20` (fresh chat). Record the turn where the estimate reaches ≥0.75×8000 and whether any routed turns occur (tool_output kind).
3. A typed prefill with the same notes, `--until-fill 0.75` against 4000 (its own window). Record where its history caps or resets (`proactive_reset`, `CONV_REBUILD_TRIGGER`).
4. Typed deep tool prompts for both configs, then typed recall v2 for both (plain-chat check kept).
5. Early multi-turn entries s01–s03 typed for both configs.
6. Redo prefill turn 10 (truncated) through the typed run (the same generator; the B prefill re-run is the redo).

## Update: history_verify (typed path) results
- **Harness fix before the run:** the typed path first typed into the conversation list's search box (`EditText`), because launching MainActivity without `chat_input` opens the list. Fixed: `open_composer()` polls up to 30 s for the chat screen (`Message Jandal…` placeholder), taps `New conversation` on the list, takes the lowest `EditText` as composer, and requires it empty. Focus is checked before the composer tap, before typing, and before Send.
- **cfgB run 1 (invalid, moved aside):** turn 1 said "remember this" → `save_memory`; turn 2 answered `HARBOUR-7` via `search_memory`. Memory tool, not chat history. Not counted.
- **cfgB run 2 (PASS, `s23u-B-e2b-fp32-8000/history-verify/verify.json`):** turn 1 "Note this word … Reply with just OK." (no routes; reply was not "OK": "I don't have an action to perform…" = B behaviour); turn 2 "What was the word I asked you to note a moment ago?" → `HARBOUR-7`, plain chat. Estimate `tokens_in_use` 0 → 3127 (budget 8000).
- **cfgA run (FAIL, `s23u-A-e4b-fp32-4000/history-verify/verify.json`):** turn 1 → `save_memory` (route LLM_TOOL, success); turn 2 → `search_memory` ("No relevant memories found"). Not plain chat; code absent. Estimate 0 → 3524 (budget 4000, threshold 3000) and `proactive_reset=true` at turn 2's send. Per owner rule: both must pass, so nothing else ran.
- **A cap finding:** after one exchange, the app estimate on cfgA is already 3524, past the 75% reset (3000 of 4000). The fixed system/tool overhead (~3000 on A, ~3100 on B from the estimates) leaves almost no history room on the 4000 window. This is a result for the memory-lever comparison (A's history caps almost immediately), pending the owner's review of A's prefill.
- **Routing:** cfgA routes "note this / remember" wording to memory tools on turn 1. B did not (same wording). Both configs get identical prompts, so this is a model behaviour finding.
- **Not run:** B typed prefill, A typed prefill, typed deep tools, typed recall, typed s01–s03 reruns. Battery stop-rule and lock released.

## Update: history_verify wording 3 ("We'll call this project HARBOUR-7. Reply with OK." / "What did I say this project is called?")
Fresh chats. Pass = estimate grows AND turn 2 has the code AND turn 2 plain chat. Both FAIL.
- **cfgB** (`s23u-B-e2b-fp32-8000/history-verify/`): turn 1 plain, reply "OK", estimate 0, no reset. Turn 2 `search_memory` (route=OTHER), reply = reasoning leak that quotes "memory evidence" and names HARBOUR-7; estimate 0, no reset. The word came from memory, not chat history. Also, estimate did NOT grow (0 → 0), unlike the wording-2 run (0 → 3127).
- **cfgA** (`s23u-A-e4b-fp32-4000/history-verify/`): turn 1 `save_memory` (LLM_TOOL, success), reply "Sorry, generation was cancelled."; estimate 0, no reset. Turn 2 `search_memory` (route=OTHER), reply "You called this project HARBOUR-7."; estimate 0, no reset. Expected finding (plain chat + proactive_reset at turn 2 + word lost) did NOT occur: the model routes this wording to memory on A too.
- **Finding:** the logged estimate `tokens_in_use` read 0 at both sends in both configs here, so the typed-prefill fill stop (≥0.75 of window) cannot be trusted to fire. The per-turn routes and replies remain the evidence.
- Wording-2 results kept in `history-verify-wording2/` (B pass, A fail), not counted as the final check.
- **Not run yet:** typed prefill B and A (battery 38% at last check, under the 40% start gate).

## Update: list probe (typed, fresh chat) and B typed prefill, partial
- **List probe B** (`s23u-B-e2b-fp32-8000/list-probe/probe.json`): FAIL. Turn 1 "OK" (answer), turn 2 "which list?" (no kiwifruit), turn 3 "which came last?" "I need more context" (no milk). All plain chat. Estimate 2826 → 3772. Turn 3 `CONV_REBUILD_TRIGGER reason=historyReplay`.
- **List probe A** (`s23u-A-e4b-fp32-4000/list-probe/probe.json`): FAIL on turn 2 (no kiwifruit, "not sure what you're referring to"). Turn 3 "The last item on the list was milk." (correct, plain). Estimate 2745 → 2885. `CONV_REBUILD_TRIGGER reason=historyReplay` on turn 3.
- **B typed prefill, 8 of 24 turns so far** (`s23u-B-e2b-fp32-8000/deep-typed/prefill.json`, 20-min chunk limit; resume with the same command at ≥40%). Estimate: 0, 4185, 5536, 5124, 6687, 6024, 6522, 6775 (budget 8000, threshold 6000). `proactive_reset=true` from turn 5 (turns 5, 6, 7, 8); `CONV_REBUILD_TRIGGER reason=historyReplay` on turns 3 and 5–8. Turn 7 routed once. All other turns plain chat. Temperature paused at 42.2 °C.
- **Not yet:** B prefill turns 9–24, A list probe is done, A prefill, typed deep tools, recall, s01–s03.

## Update: S23U Wi-Fi serial changed to 192.168.31.198:5555 (DHCP); old 192.168.31.248 dead
- Live references replaced: `scripts/run_turns.py` comment; `/tmp/cfg/deploy.sh`, `/tmp/fieldtext.sh` (outside repo). Committed evidence files keep the old serial: they record what ran on it. No lock or env var held the serial.
- Leftover watchers `bg_49`, `bg_53` looped on the old serial; killed by pid where found.

## Extra list probes (typed, fresh chat, 4 turns; turn 4 "Repeat my list back to me.")
Pass = third item and last item in plain chat (turns 2–3). Turn 4 scored separately: every item in the reply.
| Config / list | T2 third | T3 last | Routes (turns) | T4 repeat | Estimate T2/T3/T4 | Resets |
|---|---|---|---|---|---|---|
| B red,blue,green,yellow,purple | "I couldn't do that" (unknown_intent, LLM_TOOL) | "purple" (in a reasoning leak) | T2 unknown_intent | all 5 correct, plain | 2786 / 3890 / 3051 | T3 historyReplay rebuild; no proactive_reset |
| B Monday…Friday | "I need a list" | save_memory/run_intent/create_calendar_event (all LLM_TOOL; calendar and run_intent FAILURE, memory SUCCESS) | T3 (3 routes) | "no list" | 2724 / 2926 / 4479 | T3 historyReplay; none |
| A red,blue,green,yellow,purple | "not sure what you're referring to" | "purple" (plain) | none | "generation was cancelled" | 2820 / 3116 / 2801 | T3 proactive_reset=true + historyReplay |
| A Monday…Friday | "What are you referring to?" | "Friday" (plain) | none | search_memory (LLM_TOOL), "no list saved" | 2694 / 2849 / 3433 | T3 historyReplay; T4 proactive_reset=true |
- Pass: none of the 4 passes (turn 2 fails in all four, as in v1).
- Turn 4 repeat: 1 of 4 correct (B red list). Turn 4 fails in A (cancelled; memory route).
- B Monday turn 3: `create_calendar_event` FAILURE (no permission prompt in the record; screen on MainActivity afterwards). `save_memory` SUCCESS: a memory write happened. Cleanup: find and remove the memory entry from list-probe B v3 turn 3.
- Summary: turn 2 (third item) failed in 5 of 5 list probes, both configs. Turn 3 got the last item in 3 of 5. Turn 4 repeat correct in 1 of 4 new probes. Route/tool wandering on B v3 is new and not a list-history signal alone.

## Pause
- Battery 38%, temperature 44.1 °C (above the 42 °C pause). Lock released. B prefill not started.
- B prefill plan: the probes wiped chats, so the 8-turn B prefill cannot resume at turn 9 (no turns 1–8 in the engine). Restart B from turn 1 in a fresh chat; keep the 8-turn record as `deep-typed/prefill-attempt1-superseded.json`.

## Invalid: typed recall probes (A and B), not counted
- `s23u-A-e4b-fp32-4000/deep-typed/recall-1.json`, `recall-4.json`, `recall-8.json` and the matching `s23u-B-e2b-fp32-8000/deep-typed/recall-{1,4,8}.json`: sent directly after s03 turn 2 ("Tomorrow at nine." → "Morning or evening?"). Each recall prompt was taken as the slot answer, failed to parse, and the app re-asked "Sorry, I didn't catch that. Morning or evening?" in about 3 s. `generation_fg` STARTED→STOPPED in under 100 ms, so the model never saw the question.
- Files kept, not counted. A fair recall probe needs the pending slot question closed first (answer it, let that turn finish), then one plain turn with a real model answer, then recall.

## C (E-4B FP32, 8000): recall probes cancelled by engine overflow (finding, not a recall result)
- Recall recording fixed: `deep_run.run_recall` now sets `kind` (`generation_cancelled` | `answer` | `routed`), `counted`, and `remembered=false` on cancelled replies. Existing `s23u-C-e4b-fp32-8000/deep-typed/recall.json` patched the same way. All three C probes are `generation_cancelled`, `counted=false`. They do not measure recall.
- Turn before recall (`recall-plain`, "What is two plus two?"): reply "4", same chat, real model answer, `tokens_in_use=3707`, `estimated_prior_fixed_tokens=3837`.
- recall-1 (`generation_id=1fa4c549-57-g1`): `tokens_in_use=3855`, `estimated_prior_fixed_tokens=4215`, `current_prompt_excluding_rag_tokens=182`, `resolved_token_cap=8000`, `response_reserve_tokens=1024`. Engine: `LiteRtLmJniException Status Code 8: Not enough space left in the context window for the input: 7511 tokens in the context + 513 input tokens >= 8000`. The app estimate was about 4.4k while the engine held 7.5k: undercount of about 3.1k. `proactive_reset=false` (threshold 6000 not crossed by the estimate).
- recall-4 and recall-8: `Status Code 13: Task failed with state 7`, no prior fix in those turns. Both start after the recall-1 failure in the same chat, and both have estimates of 4575 and 4937 (`tokens_in_use`). No reset line, no `CONV_REBUILD_TRIGGER`.
- Classification: the failure shape matches #2409 (the app estimate under-counts the engine's context, so the native call overflows, and later turns fail). The Status Code 8 message is the over-window error reported in #2410. I did not read either issue's text (owner-tracked, not investigated), so this is a reproduction at 8000 of the under-count and overflow, not a confirmed link to either issue.
- The plain turn just before recall succeeded in the same chat, so the failure begins between the plain turn and recall-1, not at chat start.
- Harness path: typed turns in the same chat, no wipe. Battery 53–54%, temp 41 °C at recall time.
