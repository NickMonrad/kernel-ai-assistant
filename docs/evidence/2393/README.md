# Evidence for PR #2393 (interrupted-reply notice)

Head `ff71a03a58`. CI prerelease `pr-2393` APK, built from the PR merge ref `0ee508bb9` (head plus main). Local debug build sha256 prefix `b796ee5a28f53cac`, byte-identical to the prerelease APK. Typed prompts only.

| File | Shows |
|---|---|
| `notice-a-r2.png` | Scenario (a) on S21 at `5dda4e996d`: one notice after kill mid-turn, before first token. The S23U results below are logged, not screenshotted. |
| `s21-v60-sent.png` | S21 on the v60 build (main `debug-latest`): prompt sent, reply generating |
| `s21-v60-typed-reply.png` | S21 on the v60 build: reply "Kia ora" complete, DB `user_version` 60 |
| `s21-pr-upgrade-chat.png` | S21 after `install -r` of the PR APK: conversation intact, both messages present, no notice |

## S21 upgrade run (v60 → PR APK, head `ff71a03a58`)

Samsung S21 (`R5CR605B71K`, SM-G991B), Android 15 (SDK 35), build AP3A.240905.015.A2.G991BXXSJHZC2.

| Step | Result |
|---|---|
| Install v60 debug build (`debug-latest`, versionCode 5424) | PASS. Onboarding completed on Wi-Fi (active network WIFI, unmetered). Gemma 4 E-2B (2,588,147,712 bytes) and Arctic Embed M v1.5 (113,850,784 bytes) downloaded. |
| Typed conversation on v60 | PASS. Prompt "Say hi in one word." → reply "Kia ora". DB `user_version` 60, 1 conversation, 2 messages. |
| `adb install -r` PR APK (versionCode 5437) | PASS. No `-d` needed: versionCode increased. |
| Reopen conversation on PR build | PASS. Both messages intact, no "Jandal was closed…" notice. DB `user_version` 61, 2 messages. `jandal_events.log` has 0 `turn_interrupted` entries. |

A stray BACK press happened right after the first send attempt, before a turn started (the text was still in the field, nothing sent). The field was cleared, the prompt retyped and sent again. The v60 DB shows a single user message, so the stray press did not create a turn.

## Instrumented checks (head `ff71a03a58`)

| Check | Device | Result |
|---|---|---|
| `KernelDatabaseMigration60To61Test` (`am instrument`) | S21 | OK (1 test) |
| `ConversationPendingReplyAndroidTest` (`am instrument`) | S21 | OK (10 tests) |

## S23U scenarios (debug APK sha `b796ee5a…`)

Samsung S23 Ultra (`RFCW11265XH`, SM-S918B), Android 17 (SDK 37), build CP2A.260605.016.S918BXXUAGZIF.

| Scenario | Steps | Result |
|---|---|---|
| (a) kill -9 mid-turn, before first token, relaunch | Send long prompt, kill -9 while generating, relaunch | PASS. One notice "Jandal was closed before it could answer. Ask again to retry." Event `turn_interrupted\|same_process=false`. |
| (b) completed reply, kill -9, relaunch | Short prompt completes, kill -9, relaunch | PASS. Reply kept, no notice, no new event. |
| (e') BACK while thinking, process alive, reopen | BACK during generation, reopen | PASS. One notice. Event `same_process=true`. |
| (f) Stop, then BACK, reopen | Stop the turn, BACK, reopen | PASS. No notice, no new event. |

Scenario (c), swipe from recents, was not reproduced on this build; the process survives the task swipe.

## Not run

- Typed v60→v61 check on S23U. S21 is the only device run for that path.
- Partial-reply persistence (scenario e text saved on teardown) is out of scope for this PR.
