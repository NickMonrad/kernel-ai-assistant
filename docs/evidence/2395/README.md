# PR #2395 on-device evidence

Devices: S23U `RFCW11265XH` (SM-S918B, MemTotal 10.8 GiB, QTI FLAGSHIP) and S21 `R5CR605B71K`
(SM-G991B, MemTotal 7.2 GiB, Samsung MID_RANGE). Builds: base `64f603fd1` (versionCode 5450, built with
`-PversionCode=5450`), head `0f23ac4b1` (versionCode 5451). Both installed with `adb install -r`.

## Method

- `scripts/run_turns.py`: one fresh conversation per turn (force-stop debug and Play apps, remove
  `kernel_db*`), typed prompt via the debug harness token, reply read from `uiautomator dump`
  after generation stops. Raw UI XML saved per turn (`<id>.ui.xml`).
- `scripts/screen_off_turns.py`: screen-off (`KEYCODE_SLEEP`) for 30 s mid-generation, 5 runs on S21 head.
- `scripts/score.py` re-parses replies from the saved XML and writes `SCORES.md`.
- Plans: `plan_common.json` (3 quality prompts ×2, 3 digit-copy strings ×3), `plan_upgrade.json`
  (head installed over the base DB, no wipe), `plan_probe.json` (`make_call` with CALL_PHONE revoked).
- The phone's 30 s screen timeout dozes the display mid-turn; the harness sends `KEYCODE_WAKEUP`
  before reading the UI. The timeout setting was not changed.

## Caveats

- Quality prompts and expected answers are author-written, not the #2130 originals. Only the
  structure (corruption categories, counts) is comparable.
- The digit-copy prompt is routed through the intent classifier. On S21 many replies were
  tool-routed (`get_system_info`), empty, or a greeting only, so the S21 digit set does not measure copy quality.
- The S23U head `d3-r1` did not reach generation STOPPED within 420 s (`generation_stopped: false`).
- S23U screen-off ×5 was not run (owner-run).

## Rework series (S23U, 7000 window, FLOAT32 gate)

Device: S23U `192.168.31.198:5555` (serial `RFCW11265XH`, SM-S918B, Android 17, MemTotal 10.8 GiB,
QTI FLAGSHIP). Window: 7000 tokens. 7000 confirmed by logcat for d1; for d2/d3 inferred from the database wipe plus the AUTO cap.

| Set | Build label | Code commit | versionCode | Turns | Directory |
|---|---|---|---|---|---|
| d2, d3 | `head-7000` | `3e24d2c0e` (merge of main #2407) | 5580 | 6 | `s23u/rework-7000/` |
| d1 | `head-7000-5581` | built from the working tree committed as `002ccbb53` (head code; later commits touch docs/evidence only) | 5581 | 3 | `s23u/rework-head/` |

- d1 (5581) and d2/d3 (5580) differ in production code: #2417 (context-overflow recovery) changed
  `LiteRtInferenceEngine`, `ContextWindowManager`, `ChatViewModel`, `GenerationResult`,
  `InferenceException`. The precision files (`BackendType`, `EngineAttemptPlan`,
  `HardwareProfileDetector`) differ only in comments. d2/d3 were not re-run on 5581.
- Results: d1 3/3 exact, d2/d3 6/6 exact. All runs `activation=FLOAT32 reason=float32`, READY
  `total_ram_mb=11044`, `mem_after_mb` 1,350–1,736 MB across all nine runs.
- Temperature and battery (d1 run only): 34.3–38.0 °C, no pause at 44 °C; battery 79% to 78%.
  d2/d3 battery 75–77% and 38.0–42.3 °C (from `35ae7b329`).
- `superseded-d1/`: earlier d1 from an unidentified build on `192.168.31.248` (no `total_ram_mb`,
  no `maxTokens` in logcat). Not scored.
- `superseded-d1r2-timeout/`: first run of d1-r2 on 5581. Reply matched the expected string, but the
  harness saw no event lines and waited the full 420 s (`generation_stopped: false`). Logcat shows the
  decode completed. Re-run as `d1-r2.json` (`generation_stopped: true`, 51.3 s).
- `scripts/run_turns.py` now captures `Engine ready` lines (`maxTokens`). `scripts/score.py` scores
  the rework sets and divides digit counts by the number of digit turns in each set.
- `head-7000-5581-series.log` is assembled by hand from the saved per-turn captures, ordered by logcat time (r1, r2 timed out, r3, r2 re-run). It is not raw `run_turns.py` stdout.
