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
