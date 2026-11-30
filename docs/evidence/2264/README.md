# #2264 device evidence (review-2272 round)

Filtered logcat from the debug build `ai.jandal.assistant.debug`, versionCode 5023 for the S23U runs and 5121 for the S21 runs. The S23U APK was built from commit `6fa0fa92c` (code before the review-round fixes in `c99b7a06f`; the merge with `origin/main` is `54df27649`). The S21 APK was built from `c885b8119`. Only marker lines are kept. Generated text, RAG content, and the harness token are not in these files.

## S23U (`RFCW11265XH`, screen on and unlocked)

Device: Samsung S23 Ultra (`SM-S918B`), Android 15, screen on and unlocked for both runs. The S23U must never sleep, so no S23U screen-off run was made, including the GPU init during a pending handoff.

1. `warm-generation.log`: warm `onNewIntent` path. A cold launch first, then a voice quick action (`quick_action_input` = a generation prompt, `quick_action_is_voice=true`) delivered to the running activity.
   - `external_prompt_trust trust=DIRECT`
   - `voice handoff hold set`, then FGS start
   - Route `fallthrough` to chat, engine ready (`GPU`), generation runs, `type=complete`
   - `generation service stop`, FGS stopped
2. `warm-local-answer.log`: warm `onNewIntent` with a local regex route (`what day of the week is it`, no model).
   - `voice handoff hold set`, then FGS start
   - `voice handoff hold released` (from `ActionsViewModel`'s local-route release), then service stop

No speech markers (`SpeakingStarted`, `speech hold`) appear in S23U run 1. Speech is not part of the handoff claim there.

## S21 (`R5CR605B71K`, screen off)

The S21 lock was free for this round. The screen was turned off 0.5 s after each launch (`input keyevent 223`).

3. `s21-screen-off-fallthrough.log`: screen-off fallthrough, `Give me eight short sentences about jandals.` (voice).
   - `goToSleep` (sleep button) at 675.80, before the handoff.
   - `external_prompt_trust trust=DIRECT`, `voice handoff hold set`.
   - `Background started FGS: Allowed` for `InferenceGenerationService` with `uidState: TRNB`, `code:ACTIVITY_STARTER`, `targetSdkVersion:36`. It is shown in full because the line is long.
   - Route `fallthrough` to chat, GPU engine ready, `type=complete`.
   - `Reply ended with screen off or locked; service kept promoted for 30000ms`.
   - `SpeakingStarted engine=sherpa`, `speech hold set`, `Background started FGS` for `SpeechPlaybackService` (`code:PROC_STATE_FGS`).
4. `s21-screen-off-meal-planner-cap.log`: screen-off voice `plan my meals` (routes to `start_meal_planner`), then no further input.
   - `goToSleep` at 829.12, `voice handoff hold set` at 830.98, FGS started.
   - `SpeakingStarted engine=sherpa chars=45` at 897.02, then `speech hold set`, then `speech hold released` at 922.99. The planner reply was spoken with the screen off.
   - `voice handoff hold released at cap` at 1011.01 (180.03 s after the hold was set), then `generation service stop` and the FGS stops at 1011.05.
5. `s21-notifications.txt`: `dumpsys notification` for ids 9001 (loading) and 9002 (generation).
   - Both are listed at the end of the fallthrough run.
   - Both are still listed at the end of the planner run, and at live dumps at 21:27:34 and 21:28:00 device time, about 40 to 70 s after the services stopped (cap release at about 21:26:51).

### S21 finding: leftover foreground notifications (pre-existing, not changed here)

`InferenceGenerationService` and `InferenceLoadingService` call `startForeground` but never `stopForeground`; the services stop with `stopSelf` only. `origin/main` has the same stop path, so this is not introduced by #2264. The S21 dumps show the notifications remain posted after the services stop. This needs its own fix (remove the notification on stop) and is out of scope for this PR.

## Not in this evidence

- Cap expiry on S23U and the screen-off meal planner on S23U are not run. S23U is not used for screen-off checks.
- Unit test results and the earlier S21 builds (versionCode 5021) are in the PR body, not here.
