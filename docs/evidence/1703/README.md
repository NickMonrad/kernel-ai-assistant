# #1703 evidence: remove the per-turn GPU conversation reset

Soak build: debug APK from commit `dae1b88cb4` (`fix(#1703): remove per-turn GPU conversation reset`), `versionCode 5581`, `applicationId ai.jandal.assistant.debug`. The debug build stands in for release. Devices and serials are redacted.

The PR head has later code changes that this soak did not run (see flag 7). The soak evidence covers `dae1b88cb4` only.

## Evidence Manifest

- **Issue:** #1703 (owner option 2: remove the #684 per-turn GPU conversation reset on every phone)
- **Branch:** `fix/1703-remove-per-turn-gpu-reset`, from `origin/main` 48b4f840f
- **Risk tier:** High for the PR head (conversation-rebuild behaviour on every GPU turn, plus history replay after eviction and tool turns). The soak build was assessed as Medium.

| Device | Model | Android | Connection | Soak |
|---|---|---|---|---|
| S21 | SM-G991B | 15 (SDK 35) | USB | 48 intents, 44 `llm_tools_assistant_reply` markers, 3 chats |
| S23U | SM-S918B | 17 (SDK 37) | Wi-Fi ADB | 48 intents, 43 `llm_tools_assistant_reply` markers, 3 chats |

Each soak: short plain chat, a tool/intent chat (time, weather, arithmetic), and an overflow-pressure chat with 300-word essays and "continue" follow-ups.

## Results

| Check | S21 | S23U |
|---|---|---|
| Intents sent | 48 | 48 |
| `llm_tools_assistant_reply` markers | 44 (42 turns plus 2 second-pass markers, in turns `5e6038fc-12` and `9a59f271-17`) | 43 (second-pass markers not split out) |
| Intent-routed turns (`result=classified`, no LLM reply marker) | 6 | 5 |
| `CONV_REBUILD_TRIGGER` events | 10 | 16 |
| Rebuilds on a turn with no reset (per-turn rebuild) | 0 | 0 |
| OpenCL errors / `Status Code 13` | 0 / 0 | 0 / 0 |
| `context_overflow` markers | 0 | 0 |
| App `FATAL EXCEPTION` | 0 | 0 |
| Harness `FATAL EXCEPTION` (uiautomator, not Jandal) | 2 | 0 |
| Peak native context tokens (window 7000) | 7001 (turn `9330df93-4`, see flag 2) | 5228 |
| Min battery during soak | 91% | 73% |
| Peak temperature | 42.4 °C | 42.6 °C |

The per-turn GPU reset is gone: no turn rebuilt the conversation just because it was a GPU turn. Rebuilds happen only where the table below attributes them, or where the logs cannot attribute them (flag 1).

Intent-routed turns (time, weather, arithmetic) answer on screen without a model turn. On-screen answers checked: "17 times 23" = 391 (S21). The S23U and S21 weather and time answers were read from logs only, not verified on screen.

## Rebuild attribution (`CONV_REBUILD_TRIGGER reason=historyReplay`)

Every logged rebuild has `reason=historyReplay`. At `dae1b88cb4` that reason was shared by every path that set `needsHistoryReplay`, so the reason string alone cannot say which path fired. Attribution below uses the `KernelOOM` `proactive_reset` value at the same second, the title-generation log that precedes it, and the turn ID.

| Trigger | S21 | S23U | Meaning |
|---|---|---|---|
| Context pressure (`proactive_reset=true`) | 6 | 12 | projected tokens above threshold 5250 (window 7000); the reset is context management, not the removed GPU rule |
| New chat, title generation | 2 | 3 | `generateTitle()` set `needsHistoryReplay = true` at `dae1b88cb4` (ChatViewModel ~4951) |
| Unattributed (no logged trigger) | 2 | 1 | see flag 1 |
| Overflow | 0 | 0 | not exercised |
| Tool | 0 | 0 | no tool turn logged in the soak. Caveat: the `llm_tools_assistant_reply` marker used for this count is also logged on native tool calls (`ChatViewModel.kt:4404-4414` on the PR head), so it is not proof of no tool turns, and the soak build was not re-checked for that. The tool path was not exercised in the soak |
| Turn-count reset | 0 | 0 | ruled out: limit is `(7000-1024-1400)/100 = 45` generations; the largest gap between rebuilds was 8 generations |

Rebuild lists: `rebuild-tally-s21.txt`, `rebuild-tally-s23u.txt`. Redacted excerpts: `kai-turn-excerpt-s21.txt`, `kai-turn-excerpt-s23u.txt`.

## Flags

1. **Unattributed rebuilds with no logged trigger (3 total).** Each is a single rebuild, with `proactive_reset=false` and no overflow marker.
   - S21 `47ceef4c-6` at 00:04:38. Most likely the title-generation flag set at 00:00:25 (`Generating title for a6d3c40a`). That flag stayed pending across classified turn `3c14487d-5` (get_weather, no model call) and was consumed by this first model turn. Not directly logged.
   - S21 `e134f364-10` at 00:09:38. Cause not established. No title generation or overflow marker precedes it.
   - S23U `cd4cb8fe-10` at 01:05:25. Cause not established. The turn text is redacted in the log (`input=redacted`), so no prompt is attributed to it.

   The candidate `needsHistoryReplay` sites with no log line at `dae1b88cb4` are the hallucination retry, the load-skill abort, `forceHistoryReplayAfterTurn`/`restoreFullPromptAfterTurn`, the slot-fill path, the recall replay and the safe-run intent test. The soak build did not say which one fired. The PR head adds `replay_reason=<site>` to `CONV_REBUILD_TRIGGER` (L3). The soak was not rerun on that build, so these three stay unattributed in this evidence.
2. **Native count above window on one turn, no overflow marker.** S21 turn `9330df93-4` reached 7001 native tokens on a 7000 window. Its reply was 7390 characters (log line 100 of `kai-turn-excerpt-s21.txt`). The logs show no `context_overflow` marker and no stop reason, so whether the reply was cut is not established. The proactive reset (threshold 5250) did not fire on that turn. On `dae1b88cb4` a completion at or above the window was not treated as overflow. The PR head treats it as overflow (M3). That path was not exercised on device.
3. **Overflow recovery not exercised on device.** No `context_overflow` marker appeared on either phone, so the overflow path is covered by unit tests only.
4. **Two planned S21 turns were never sent.** "Continue with 300 more words on student life" and "Continue with 300 more words on the city climate" failed with `SEND BUTTON NOT FOUND` while a previous generation was still running. They were not resent on S21. S21 counts above reflect what was sent.
5. **S23U soak had a guard defect.** The thermal guard was rewritten while a turn batch was reading it. Two turns ("Dunedin" and "earthquake rebuild") were skipped, then resent. S23U's guard for part of the run paused at 42 °C and resumed at 38 °C. The owner's rule (pause at 44 °C, resume below 41 °C) was applied to the guard after the rewrite. Peak temperatures stayed below 44 °C on both phones, so no thermal pause was required by the owner's rule.
6. **Harness crash, not app:** two `UiAutomationService already registered` fatal exceptions on S21 came from `uiautomator dump` colliding with itself (`com.android.uiautomator`), not from Jandal.
7. **Soak build differs from PR head.** The soak ran `dae1b88cb4`. The PR head adds: epoch-based history replay after engine re-init or foreign generation (H1), MINIMAL-replay restore of the full persona (H2), tool-prompt projection in the proactive-reset budget (M2), completion at or above the window treated as overflow (M3), GPU status-13 retry before the first token and an honest failure reply (M4), and replay-reason logging (L3). None of these ran in the soak.
8. S21 had its `stay_on_while_plugged_in` set to `usb` during the soak and restored to 0 afterward. S23U's setting was not changed; it reads 15.

## Checks run on the soak build (`dae1b88cb4`)

- `./gradlew :feature:chat:testDebugUnitTest :core:inference:testDebugUnitTest`: exit 0. feature/chat 1318 tests, core/inference 348 tests, 0 failures.
- `./gradlew assembleDebug -PversionCode=5581`: exit 0.

Checks for the PR head are in the PR body, not here.

## Device run on the PR head (`23dafa99e`, debug build, versionCode 5582, S23U)

Installed over 5581 with `install -r`. Battery 73–80% during the run. Thermal watcher stayed at 40–43 °C; no pause, resume or stop fired.

- `safe_smoke` (27 cases): PASSED 18, INDETERMINATE 7 (`false_positive_no_fallthrough`), FAILED 2 (`Don't forget to add milk` → save_memory; `What's the weather like in Game of Thrones` → get_weather). Same split as the 5573 baseline in `docs/evidence/2409/s23u-safe-smoke.log`. Log: `s23u-safe-smoke-5582.txt`.
- `deterministic_core` (97 cases): PASSED 82, XFAIL 5, FAILED 10. All 10 failures are routing-stage, before any LLM turn: 8 `regex_or_qir_miss` (set_alarm, add_reminder ×4, add_to_list, remove_from_list ×2) and 2 `field_mismatch` (`chuck milk on the list` → NO_MATCH; `Don't forget to add milk` → save_memory). This branch does not touch QuickIntentRouter, the regexes or the route decision. No same-build baseline was run (the device cannot be downgraded), so attributing these to pre-existing routing gaps is inference. Log: `s23u-deterministic-core-5582.txt`.
- Manual scenario, debug-only `__orchtest:` probes plus one eviction. Logs: `s23u-5582-scenario.txt`, `kai-turn-excerpt-s23u-5582.txt`, `rebuild-tally-s23u-5582.txt`.
  - "What is the capital of Peru?": `query_wikipedia` tool call; 36-character reply "Morena. The capital of Peru is Lima." The stray leading word is not investigated.
  - `load_skill` native continuation probe: `load_skill` result Success, delivered to model; 392-character reply.
  - `load_skill` abort replay probe: `ContextBudgetExceeded` on `load_skill`; honest failure persisted; follow-up injected in the same conversation; history replayed (`afterTurnRestore`); 118-character reply.
  - `am send-trim-memory RUNNING_CRITICAL` called `releaseForMemoryPressure`; the engine re-initialised eagerly on GPU. The next turn logged `CONV_REBUILD_TRIGGER reason=historyReplay replay_reason=externalRebuild` and answered "You asked me to explain why shadows form in one sentence.", the last user message before the eviction. H1 replay confirmed on device.
  - Tally: 5 `historyReplay` rebuilds (`externalRebuild` 2, `safeRunIntentTest` 1, `afterTurnRestore` 2), none proactive.
  - Known: the first send after app launch logs `replay_reason=externalRebuild` on an empty chat. The engine was already ready at 10:16:13 (`kai-turn-excerpt-s23u-5582.txt:3`), 12 s before the send at 10:16:25, so engine init during the send is not the cause and this log does not establish the trigger. One extra reset with empty history; not fixed here.
  - Not reached: peak native tokens were 3281 of a 7000 window, so the >4500 native-context target and the overflow path were not exercised on device.

## Resized N4 with replay budget modes (`ReplayBudgetMode`, review round 3)

Debug build versionCode 5583, installed with `install -r` on S23U and S21. Driver `ui_driver.py`, mode `rare`, trim (not committed; it lives outside the repo). One chat per device. Scenario: list turn ("Make a shopping list with milk, eggs, bread and butter."), three "Write about 300 words on …" turns, `am send-trim-memory RUNNING_CRITICAL`, then "Which item came third?". Log lines: `n4-resized-selection.txt`.

| Device | Plain replies (words) | Max native tokens | Proactive reset before trim | Replay selections (mode, budget, kept, dropped) | Probe answer | List kept |
|---|---|---|---|---|---|---|
| S23U | 268 / 323 / 312 | 4594 | none | `titleGeneration` RARE 3270, 2, 0; `systemPromptInstall` RARE 3402, 4, 0 | "Bread came third on your shopping list." | yes |
| S21 | 732 / 1600 / 965 | 5687 | plain03 (native 5687 > 5250) | `titleGeneration` RARE 3199, 2, 0; `proactiveReset` TRIGGER 1438, 1, 2; `systemPromptInstall` RARE 3395, 1, 3 | "I need more information to tell you which item came third…" | no |

- The post-trim replay is `mode=RARE` on both devices, as expected for `systemPromptInstall`.
- Expectation, 3-pair version: with about 300-word replies the replay keeps the list. Met on S23U. On S21 the replies were 2.4–5× the target, so plain03 hit a proactive reset (TRIGGER, budget 1438) and dropped the list before the trim. RARE cannot restore a pair that was already dropped. This is the capacity limit from the review, not a replay bug: TRIGGER holds about 1.4–1.8k tokens of history between resets.
- The probe on S21 logged `backend=CPU` 5 times and `backend=GPU` 0 times. Cause, from the same run's log: `Available memory (1841 MB) below GPU minimum (2048 MB) — skipping GPU backend`. The engine's memory gate chose CPU, so the probe does not show a GPU defect. The F2 GPU run on the final head is in its own section below.
- One run per device. Not repeated after the S21 result.
- Heat: no pause fired on either device. S23U `stay_on_while_plugged_in` stayed 15. S21 was set to `usb` for the run and restored to 0.

## Review round 4 (F1, F5, F6, F7)

Code fixes after the round-3 review. Each has a test that failed before the fix and passes after it.

- **F1, load_skill envelope on tool turns.** Superseded in part by round 5 (N1): the text predictor `looksLikeLoadSkillRequest` is removed, and every tool turn reserves the 1507-token load_skill envelope. The tool-use rules (1631) are reserved unless the turn is personal-memory or conversation recall. `ContextWindowManager.toolTurnPromptTokens(includeToolUseRules)`. Boundaries on a 7000 window, from `ChatViewModelInitTest`: a tool turn keeps at native 3000 and resets at native 3400. The round-4 mutation check (envelope forced on, native-4500 test) no longer applies.
- **F5, install records the epoch on an empty reply.** The initGemma4 prompt install and the settings-apply install record the conversation epoch when no assistant reply exists, so the first turn does not rebuild for its own install. Before: 2 installs on the first turn. After: 1. Mutation check: removing the record in the settings-apply path fails `ChatViewModelSettingsApplyTest` (`apply installs into the emptied chat and the first turn does not rebuild`).
- **F6, proactive and turn-count resets use TRIGGER.** A pending RARE reason no longer overrides them. Mutation check: restoring RARE-first fails the proactive-reset test.
- **F7, context-limit notice is UI-only.** A reply that completes at the window after a streamed token keeps its text. The notice is a `ChatMessage.contextLimitNotice` flag: not persisted, not indexed, not spoken, not replayed. The flag is lost on reload. The next turn replays with `completionAtWindow`.

Checks on the final source: `:feature:chat:testDebugUnitTest` (full, `--rerun-tasks`): 1345 tests, 0 failures. `:core:inference:testDebugUnitTest`: 363, 0 failures. `:feature:settings:testDebugUnitTest`: 709, 0 failures. `:app:assembleDebug -PversionCode=5584`: succeeded.

## Review round 5 (N1, N2, N3)

Review `/tmp/review_2422_r4.md` on `5bc52cb4e8`: verdict "fix first".

- **N1 (High), device action fails after history builds up.** The reviewer's probe: native 3800 on a 7000 window, then a device action the router misses. The load_skill result hit the budget and the action reported HONEST_ACTION_FAILURE. Cause: the envelope was reserved only when `looksLikeLoadSkillRequest` matched the user text, and that regex misses device-action wording. Fix: every tool turn reserves the envelope (see round-4 F1 above).
  - Red on `5bc52cb4e8`: the new test `device action the router misses at native 3800 on a 7000 window succeeds after one rebuild` fails with `one rebuild before the action: 0 expected 1`. Log: `/tmp/evidence/n1_red.log`. The test asserts the rebuild count before the abort, so the reviewer's abort is not observed in this test on the old head.
  - Green: the same test passes on the fixed head (install count 1, no abort, reply "Hotspot on."). Its stub reply was first "Alarm set" from a default; the stub now returns "Hotspot on.".
- **N2 (Low), PR body.** Stale `externalRebuild` first-send bullet removed. The S21 tool-turn wording now matches the README: 13 turns reached the model, the shopping list, weather and add-to-list were intent-routed.
- **N3 (Low), regex.** `looksLikeLoadSkillRequest` and `LOAD_SKILL_REQUEST_REGEX` are deleted. `grep` finds no references outside the README history. The envelope no longer depends on text matching.
- **Not done (optional refinement).** Aligning the envelope size with the `RESPONSE_RESERVE` / `TOOL_REPLY_RESERVE` budgets would move the reset threshold and the load_skill budget. It needs its own device proof, so it is left out of this round.
- **Owner decisions (10 Dec).** Depth accepted: ~1.8–2.9k tokens of history between resets, with summarisation (#1594) and the memory system as the long-term fix; there is already some episodic summarisation. Release: the Play internal build after merge is the release-behaviour soak, not a local release build.
- **M1 (Medium, not covered).** On a 7000 window, LLM tool turns above about 3.3k native reset to MINIMAL without history, as on main's GPU path. On CPU phones this is a change: main kept live history until the 5,250 trigger. History on reset tool turns moves to #2410.
- **L2 (Low), failure after a tool ran.** A non-overflow failure after a tool has run now says "The action ran, but I couldn't finish the reply." instead of "Please try again", so the user is not invited to repeat the action. Red on the previous head: `L2 generic failure after a run_intent call reports that the action ran, not a retry prompt` got "I couldn't finish that reply. Please try again." Green on this head.
- **L3 (Low), replay log.** `history_replay_selection` logs `tier=`, so a MINIMAL replay is not read as kept history. Logging only: no behaviour change and no unit test, because the log line is the only observable.

Checks on the round-5 head: see the PR body, "Checks on head" section.

Device check, S23U (SM-S918B), debug build versionCode 5585 on `e04672b3a0`, `install -r` over 5583. Driver `ui_driver_n1.py` (outside the repo), modes `n1` and `n1b`, one conversation. Shopping list, then plain turns to native ≥ 3,500, then a device action the router misses ("Could you possibly toggle the phone's hotspot for me?"). Battery 79 → 76%; max 42.8 °C; no heat pause.

| # | Turn | Native before → after | Rebuild | Result |
|---|---|---|---|---|
| 1 | Shopping list | - | none | 29-char reply |
| 2 | plain01 | 3179 | none | 1820-char reply |
| 3 | plain02 | 4270 | titleGeneration | 616-char reply |
| 4 | action1 (hotspot) | 4270 → 3310 | proactiveReset (projected 7438) | fallthrough, `run_intent toggle_hotspot`, Success, `deliveredToModel=true`; reply "OK." |
| 5 | plain03 | 3333 | minimalReplay | 1942-char reply |
| 6 | plain04 | 4516 | none | 1996-char reply |
| 7 | action2 (hotspot) | 4516 → 3430 | proactiveReset (projected 7684) | fallthrough, `run_intent toggle_system_setting`, unregistered, Failure; reply "I couldn't do that one. Try asking another way." |
| 8 | plain05 | 3609 | minimalReplay | 1662-char reply |
| 9 | action3 (hotspot) | 3609 → 5035 | proactiveReset (projected 6777) | fallthrough, four unregistered intents (`toggle_wifi_hotspot`, `toggle_mobile_hotspot`, `toggle_system_hotspot`, `open_app`), Failure; reply "Could not find app: Settings" |

- Backend: GPU on every turn that logged a backend (3–7 `backend=GPU` lines per turn; the list turn logged none), 0 CPU, 0 `Status Code 13`.
- Reset rule: each tool turn reset because projected + `TOOL_REPLY_RESERVE` (512) > 7000. The `threshold=5250` in the `KernelOOM` line is the plain-turn trigger; tool turns do not use it.
- Hotspot state: `toggle_hotspot` routes to `NativeIntentHandler`, which only opens wireless settings. `dumpsys wifi` showed `SoftApManagers:0` in its records, so no SoftAp manager was active and nothing was restored.

What this shows: the tool-turn reset fires before a router-missed action at native 3,600–4,500, and the action dispatch works (action1). What it does not show: the N1 path in the unit test, where `load_skill` returns a result over budget. No action called `load_skill`; the model went straight to `run_intent`. So the device run does not confirm the N1 fix end to end.

Residual, separate from N1: two of three actions failed because the model invented intent names. Round-5 probe (JVM, not a device run): main's release path (`4694f304e`) and this head build byte-identical system prompts for the action turn, with the timestamp normalised. Neither prompt has the prior reply, a catalogue, or `toggle_hotspot`. So the failures are pre-existing model guessing, not caused or worsened by this PR. `load_skill` was never called on any device action (0 `load_skill` lines in `logcat_full.txt`). Probe copies: `/tmp/pr2422/r5/`.

Log markers, per turn: `ADB_ROUTE_DECISION`, `KernelOOM` (`native_tokens`, `projected`, `proactive_reset`), `history_replay_selection`, `CONV_REBUILD_TRIGGER`, `llm_tools_skill_result`, `NativeIntentHandler` (unregistered intent). Raw logs: `/tmp/evidence/n1-s23u-r5b/`.

## F2: S21 GPU run on the final source

Debug build versionCode 5584, `install -r` on S21 (SM-G991B). Driver mode `gpu15` (`/tmp/evidence/ui_driver.py`, not committed): shopping list, 12 plain topics with no early break, 3 tool turns, unfiltered logcat. Heat guard and battery guard active; no pause fired. Memory gate: no `Available memory … below GPU minimum` line, so the engine chose GPU (`Engine path: backend=GPU activation=default`).

| Check | Result |
|---|---|
| Turns sent / replies persisted | 16 / 16 (one conversation, 92 conversation ids in the DB overall) |
| Turns that reached the LLM | 13 (12 plain, tool1). Shopping list (`create_list`), tool2 weather (`get_weather`), tool3 add oat milk (`add_to_list`) were intent-routed, no model call |
| TTFT lines | 13, all `backend=GPU`. 0 CPU |
| `backend=GPU` / `backend=CPU` log lines | 47 / 0 |
| `Status Code 13` | 0 |
| OpenCL errors (E or W level) | 0. 99 info-level lines mention OpenCL |
| Generation retries scheduled | 0 |
| `FATAL EXCEPTION` | 0 |
| Peak native tokens (window 7000) | 5094 |
| Rebuilds | `titleGeneration` RARE budget 3199, kept 2; `proactiveReset` TRIGGER 1456, kept 1, dropped 4; `proactiveReset` TRIGGER 1428, kept 3, dropped 7 |
| Heat pauses | 0 (`pauses.jsonl` absent). Peak temperature not logged by the driver |

Pass rule (0 `Status Code 13`, 0 OpenCL errors, every TTFT line `backend=GPU`): met.

Answers: "Which item came third?" (tool1) → "I need more context to answer that. What are you referring to?" **Failed.** The two proactive resets dropped the shopping list before tool1 (`dropped=4`, then `dropped=7`). [INFERENCE] This is replay capacity, not GPU: the list turn was intent-routed and the TRIGGER budget held 1.4–1.5k tokens. "What's the weather like in Dunedin?" (tool2) and "Add oat milk to the shopping list." (tool3) answered correctly.

Aborted first attempt, no turns sent: the app was on the Chats list, so the driver found no Send control. Not evidence. Second attempt is the run above.

Owner question, F1 bounds: with the envelope on skill-like turns a tool turn resets at about native 3400; otherwise it resets between 4500 and 4900. Both sit on a 7000 window and are unit-test bounds, not device measurements.

## Waivers

| Waived item | Rationale |
|---|---|
| Release build, signed | Debug build stands in for release; production signing needs approval. |
| Overflow recovery on device | Not reached; the 7001 turn (flag 2) had no overflow marker. Covered by `ContextWindowManagerReplayBudgetTest` and ChatViewModel unit tests. |
| Attribution of the 3 unattributed rebuilds | The soak build logged no per-site reason (flag 1). The PR head adds the tag; the soak was not rerun. |
| Soak on the PR head | The soak was not rerun. Final-source device evidence is one S21 GPU run (section "F2: S21 GPU run on the final source"). No S23U run on the final head. |
| CI run | Run on the PR. |

## Known limitations

- Two devices, one debug build, one soak pass each. No longer-session soak (hours) and no release build.
- Rebuild attribution is inferred from the logs and the `KernelOOM` line, not from a per-site trace, for the soak build.
- No logged tool turn in the soak, so tool-turn coverage is unverified.
