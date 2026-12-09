# #2392 memory-lever measurement: partial record (paused)

Status: PAUSED. The S23U (<s23u-serial>) dropped off adb during attempt 2. Nothing else was run on the S21, which is busy with #2388.

## Build under test
- Source: PR #2388 head `6499a0c48`. Its `core/inference` diff against main `bdf5d59d4` is empty, so the engine is main's.
- Prerelease `pr-2388` APK (`8a95efa`) is versionCode 5449. The S23U had 5451 (the #2392 gate build, which routes DEFAULT on this device, not FP32). `adb install -r` refuses 5449 over 5451, so that APK was not used.
- Built locally from `6499a0c48` with `-PversionCode=5452` (`:app:assembleDebug`, success). Installed with `adb install -r` over 5451: `Success`, versionCode=5452, models kept.
- Engine path on this build, verbatim from logcat: `Engine path: backend=GPU activation=FLOAT32 reason=float32 soc_manufacturer=QTI tier=FLAGSHIP`.

## Config state
- C1 (E-4B FP32, context window 4000): set on device by typing `4000` into the E-4B "Context window" field. Label read back as `4000 tokens`. The setting is `contextWindowSize` (ModelSettingsScreen.kt:171-186), the field the task calls maxTokens.
- C2 (E-2B FP32, 8000): E-2B file pushed to the app's model directory, 2,588,147,712 bytes, which matches the server's Content-Length. Not yet selected (Preferred model is still Auto, which resolves to E-4B on FLAGSHIP). Its context window already reads 8000.

## Results

### C1, smoke turn (one warm-up reply, before the lever runs)
- `LiteRT benchmark: init=33.3s, TTFT=8.4s, prefill=2623 tokens @ 313.9 tok/s, decode=167 tokens @ 18.0 tok/s [backend=GPU]`.
- One meminfo point after this reply: GL mtrack 39,744 kB, MemAvailable 1,397,460 kB. This is not one of the required A/B/C points.

### C1, digit copies, attempt 1 (console output only)
- d1-r1, d1-r2, d1-r3 (`4817362950318274650193847261058392716405`): generation STOPPED, reply exact, 3/3.
- d2-r1 stalled the driver: `adb logcat -d` exceeded the 60 s limit in the shared harness. The driver now raises that limit to 300 s.
- The per-turn JSON files for these three turns were deleted by my `rm -rf` before attempt 2. Only this console output remains. No per-turn record exists for them.

### C1, attempt 2
- The S23U was no longer on adb. Every turn, meminfo read, and soak reply returned `None`. The record is kept as `s23u/c1-e4b-4000-attempt2-no-device.json`, and it is invalid.

## Not run
- C1: meminfo points A/B/C (valid), digits 4–9 of 9, 20-reply Kokoro soak, lmkd and LOW_MEMORY counts, VoiceTiming.
- C2: E-2B selection, E-2B context check, the full metrics set.
- Reference E-4B FP32 8000 run: not re-measured (the base series in docs/evidence/2395 is its reference).
- S23U screen-off: OWNER-RUN, not run. Honor: not used. S21: not used for levers.

## Harness notes
- `lever_run.py` writes `summary.json` after each step. The per-turn JSON for digits is written by `run_turns.run_turn`.
- `lever_ui.py` runs a focus check before every tap. Tap targets come from the live UI dump.
- Soak has no valid run yet. The LOW_MEMORY, lmkd, and Kokoro-fallback greps are unverified.
