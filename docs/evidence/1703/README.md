# #1703 evidence: remove the per-turn GPU conversation reset

Build under test: debug APK from commit `dae1b88cb4` (`fix(#1703): remove per-turn GPU conversation reset`), `versionCode 5581`, `applicationId ai.jandal.assistant.debug`. The debug build stands in for release. Devices and serials are redacted.

## Evidence Manifest

- **Issue:** #1703 (owner option 2: remove the #684 per-turn GPU conversation reset on every phone)
- **Branch:** `fix/1703-remove-per-turn-gpu-reset`, from `origin/main` 48b4f840f
- **Risk tier:** Medium (changes conversation-rebuild behaviour on every GPU turn; no schema or UI change)

| Device | Model | Android | Connection | Soak |
|---|---|---|---|---|
| S21 | SM-G991B | 15 (SDK 35) | USB | 48 intents, 44 LLM replies, 3 chats |
| S23U | SM-S918B | 17 (SDK 37) | Wi-Fi ADB | 48 intents, 43 LLM replies, 3 chats |

Each soak: short plain chat, a tool/intent chat (time, weather, arithmetic), and an overflow-pressure chat with 300-word essays and "continue" follow-ups.

## Results

| Check | S21 | S23U |
|---|---|---|
| Intents sent | 48 | 48 |
| LLM replies logged (`llm_tools_assistant_reply`) | 44 | 43 |
| Intent-routed turns (`result=classified`, no LLM reply marker) | 6 | 5 |
| `CONV_REBUILD_TRIGGER` events | 10 | 16 |
| Rebuilds on a turn with no reset (per-turn rebuild) | 0 | 0 |
| OpenCL errors / `Status Code 13` | 0 / 0 | 0 / 0 |
| `context_overflow` markers | 0 | 0 |
| App `FATAL EXCEPTION` | 0 | 0 |
| Harness `FATAL EXCEPTION` (uiautomator, not Jandal) | 2 | 0 |
| Peak native context tokens (window 7000) | 7001 | 5228 |
| Min battery during soak | 91% | 73% |
| Peak temperature | 42.4 °C | 42.6 °C |

The per-turn GPU reset is gone: no turn rebuilt the conversation just because it was a GPU turn. Rebuilds happen only where the table below attributes them.

Intent-routed turns (time, weather, arithmetic) answer on screen without a model turn. On-screen answers checked: "17 times 23" = 391 (S21). The S23U and S21 weather and time answers were read from logs only, not verified on screen.

## Rebuild attribution (`CONV_REBUILD_TRIGGER reason=historyReplay`)

Every logged rebuild has `reason=historyReplay`. That reason is shared by every path that sets `needsHistoryReplay`, so the reason string alone cannot say which path fired. Attribution below uses the `KernelOOM` `proactive_reset` value at the same second, the title-generation log that precedes it, and the turn ID.

| Trigger | S21 | S23U | Meaning |
|---|---|---|---|
| Context pressure (`proactive_reset=true`) | 6 | 12 | projected tokens above threshold 5250 (window 7000); the reset is context management, not the removed GPU rule |
| New chat, title generation | 2 | 3 | `generateTitle()` sets `needsHistoryReplay = true` (ChatViewModel ~4951) |
| Unattributed (no logged trigger) | 2 | 1 | see flags |
| Overflow | 0 | 0 | not exercised |
| Tool | 0 | 0 | not logged as a rebuild trigger |
| Turn-count reset | 0 | 0 | ruled out: limit is `(7000-1024-1400)/100 = 45` generations; the largest gap between rebuilds was 8 generations |

Rebuild lists: `rebuild-tally-s21.txt`, `rebuild-tally-s23u.txt`. Redacted excerpts: `kai-turn-excerpt-s21.txt`, `kai-turn-excerpt-s23u.txt`.

## Flags

1. **Unattributed rebuilds with no logged trigger (3 total):**
   - S21 `47ceef4c-6` at 00:04:38
   - S21 `e134f364-10` at 00:09:38
   - S23U `cd4cb8fe-10` at 01:05:25 (the plain-chat "Tell me a fun fact about kiwi birds" turn)

   Each is a single rebuild, not repeated every turn. Each has `proactive_reset=false`, no title generation, and no tool or overflow marker. The candidate `needsHistoryReplay` sites with no log line are the hallucination retry, the load-skill abort, `forceHistoryReplayAfterTurn`, and the slot-fill path. The logs cannot tell them apart. Reproducing and attributing these needs a reason tag on each set site. That change is outside this PR's scope and is not made here.
2. **Overflow recovery not exercised on device.** Proactive reset held the native context at or below 7001 tokens (threshold 5250). No `context_overflow` marker appeared on either phone, so the overflow path is covered by unit tests only.
3. **Two planned S21 turns were never sent.** "Continue with 300 more words on student life" and "Continue with 300 more words on the city climate" failed with `SEND BUTTON NOT FOUND` while a previous generation was still running. They were not resent on S21. S21 counts above reflect what was sent.
4. **S23U soak had a guard defect.** The thermal guard was rewritten while a turn batch was reading it. Two turns ("Dunedin" and "earthquake rebuild") were skipped, then resent. S23U's guard for part of the run paused at 42 °C and resumed at 38 °C. The owner's rule (pause at 44 °C, resume below 41 °C) was applied to the guard after the rewrite. Peak temperatures stayed below 44 °C on both phones, so no thermal pause was required by the owner's rule.
5. **Harness crash, not app:** two `UiAutomationService already registered` fatal exceptions on S21 came from `uiautomator dump` colliding with itself (`com.android.uiautomator`), not from Jandal.
6. S21 had its `stay_on_while_plugged_in` set to `usb` during the soak and restored to 0 afterward. S23U's setting was not changed; it reads 15.

## Checks run on the commit

- `./gradlew :feature:chat:testDebugUnitTest :core:inference:testDebugUnitTest`: exit 0. feature/chat 1318 tests, core/inference 348 tests, 0 failures.
- `./gradlew assembleDebug -PversionCode=5581`: exit 0.

## Waivers

| Waived item | Rationale |
|---|---|
| Release build, signed | Debug build stands in for release; production signing needs approval. |
| Overflow recovery on device | Not reached; pressure reset held the context. Covered by `ContextWindowManagerReplayBudgetTest` unit tests. |
| Cause of 3 unattributed rebuilds | Needs a per-site reason tag; left for follow-up, flagged above. |
| CI run | Not requested for this evidence pass; run on the PR. |

## Known limitations

- Two devices, one debug build, one soak pass each. No longer-session soak (hours) and no release build.
- Rebuild attribution is inferred from the logs and the `KernelOOM` line, not from a per-site trace.
