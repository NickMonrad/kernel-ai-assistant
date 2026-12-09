# #2409 evidence

Device: Samsung S21 (serial redacted), app `ai.jandal.assistant.debug`. Message text is redacted in these logs; model output content is omitted.

## Files

- `run6-reset-on-17-turns.log`: branch build, versionCode 5, reset trigger enabled (shipped config). 17 user turns completed. Each turn has `turn_context` and `Generation complete`. Three proactive resets fired (`proactive_reset=true` at native ≈5,000 tokens, threshold 5,250). No `on_error`, no `context_overflow_retry_scheduled`. The overflow retry path was not exercised by this run. The run stopped at turn 18 because the driver's idle check counts a tool-continuation `send_start` as an extra start; the app was idle.
- `run5-overflow-retry-clean.log`: earlier branch build with the proactive reset disabled (debug experiment, since removed). Overflow at turn 16 (`RESOURCE_EXHAUSTED`, status 8) → `context_overflow_retry_scheduled` → `CONV_REBUILD` → retry completed → turns 17–19 completed. Shows the retry path works end to end. It is not the shipped configuration.
- `main-stop-prefill-bisect.log`: `origin/main` (1e560830c), stop tapped 2.8 s into a long-history prefill. Later sends completed. Used for the stop-wedge attribution.

## Stop-wedge attribution

- Earlier branch runs (reset disabled) saw: stop during the retry prefill, then every later send in that conversation cancelled about 20 ms after `send_start`. A new conversation completed normally. Root cause is not isolated. No regression test yet.
- `origin/main` did not wedge under the stop-during-prefill test. It did not exercise an overflow, so the attribution to the retry path is provisional.
