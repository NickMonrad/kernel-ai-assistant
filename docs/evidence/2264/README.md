# #2264 device evidence (review-2272 round)

Filtered raw logcat from the debug build `ai.jandal.assistant.debug`, versionCode 5023, built from commit `6fa0fa92c` (code at that commit, before the review-round fixes in `c99b7a06f`; the merge with `origin/main` is `54df27649`). Only marker lines are kept. Generated text, RAG content, and the harness token are not in these files.

Device: Samsung S23 Ultra (`SM-S918B`), Android 15, screen on and unlocked for both runs.

## Runs

1. `warm-generation.log`: warm `onNewIntent` path. A cold launch first, then a voice quick action (`quick_action_input` = a generation prompt, `quick_action_is_voice=true`) delivered to the running activity.
   - `external_prompt_trust trust=DIRECT`
   - `voice handoff hold set`, then FGS start
   - Route `fallthrough` to chat, engine ready (`GPU`), generation runs, `type=complete`
   - `generation service stop`, FGS stopped
2. `warm-local-answer.log`: warm `onNewIntent` with a local regex route (`what day of the week is it`, no model).
   - `voice handoff hold set`, then FGS start
   - `voice handoff hold released` (from `ActionsViewModel`'s local-route release), then service stop

## Not in this evidence

- Screen-off runs (the `Background started FGS` line with `reasonCode` and `uidState`) need the S21 (`R5CR605B71K`). It was held by the #2262 agent's lock (`/tmp/jandal-s21.lock`) during this round and was not taken. Not run.
- Cap expiry (`voice handoff hold released at cap`) and screen-off meal planner were not run.
- S23U screen-off GPU init during a pending handoff is skipped: the S23U must never sleep.
- No speech markers (`SpeakingStarted`, `speech hold`) appear in run 1 on this screen-on device. Speech is not part of the handoff claim here.
- Unit test results and the earlier S21 builds (versionCode 5021) are in the PR body, not here.
