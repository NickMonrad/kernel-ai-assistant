# Evidence for PR #2393 (interrupted-reply notice)

Samsung S21 (`R5CR605B71K`), debug build at commit `5dda4e996d`. Typed test prompts only.

| File | Shows |
|---|---|
| `notice-a-r2.png` | Scenario (a): one notice after a kill mid-turn, before the first token |

## Device scenarios

| Scenario | Steps | Result |
|---|---|---|
| (a) Home mid-turn, kill -9, relaunch | Send long prompt, Home while generating, kill -9 before first token, relaunch | PASS. One notice: "Jandal was closed before it could answer. Ask again to retry." |
| (b) Completed turn, Home, kill, relaunch | Short prompt runs to completion, then Home, kill -9, relaunch | PASS. Reply kept, no notice. |
| (d) Rotation mid-turn | Send poem prompt, set `accelerometer_rotation 0` and `user_rotation 1` while generating, restore to `1` and `0` | PASS. Reply completed, no notice. Both settings verified after restore. |
| (e) BACK before first token, reopen from history | Send long prompt, BACK while generating, process stays alive, reopen from list | PASS with a limit. No notice. The partial text `Kia ora.` was saved as the assistant message on teardown, so the chat has content after the user message. Partial replies are out of scope for this PR. |

Scenario (c), swipe from recents, was not reproduced on this build; the process survives the task swipe.

## Instrumented and upgrade checks (head `7061e29f0d`)

Samsung S21 (`R5CR605B71K`, SM-G991B), Android 15 (SDK 35), build AP3A.240905.015.A2.G991BXXSJHZC2.

| Check | Result |
|---|---|
| `KernelDatabaseMigration60To61Test` (`am instrument`) | OK (1 test) |
| `ConversationPendingReplyAndroidTest` (`am instrument`) | OK (10 tests) |
| DB upgrade v60 → v61 on device | PASS at DB level. `user_version` 60 → 61, `pendingReplyUserMsgId` and `pendingReplyProcessToken` present, seeded user and assistant messages intact, marker null, no notice row written. |

Upgrade method: the v60 database came from the `debug-latest` build (main). It was seeded with one conversation and two messages through `run-as` on the host copy, then the PR debug APK was installed with `-r -d`. `-d` is needed because the local build's versionCode is 1 and the CI baseline is 5424. The seed is not a typed conversation, because chat needs the 2.9 GB model download, which was not started. The UI result after upgrade was not captured; onboarding was still showing.
