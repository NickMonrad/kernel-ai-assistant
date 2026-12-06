# #2388 device evidence

## Round 7 (current)

See `round7/RESULTS.md`. Head `9172ba9f2` (docs and evidence on top of `5920b09fe`; code identical to `6499a0c48`), APK versionCode 5451 (sha256 `60643c32…`) on SM-G991B (Android 15, serial R5CR605B71K). Round 7 ran on the S21 because the S23U was offline (`.docs/agents/risk-based-evidence-policy.md:9`); round 6 on the S23U ran the same code.

| Check | Result |
|---|---|
| b. Expanded parent moves one slot, children kept | PASS (readout) |
| a. Collapsed parent one row down then up | PASS (readout) |
| C8. Collapsed ParM below F4 gives `F4 ParM` | PASS (readout) |
| c. Force-stop and reopen keeps order | PASS (readout) |
| h. Logcat free of KernelAI:E and AndroidRuntime:E | PASS (logcat) |

No frame strips in round 7: the screen recordings were not finalised on the device.

Light-theme end zone (S21, `cmd uimode night no`; recorded state before was `no`, so nothing to restore; cropped to app content; list `Zz-1622-r7`):

| Frame | File |
|---|---|
| Idle, list at rest | `round7/lt_endzone_idle_light.png` |
| During a held drag: "Move to end of list" shown | `round7/lt_endzone_drag_light.png` |

Dark-theme end zone: `round6/r6_dark_endzone_drag.png` (S23U, round 6).

### Moved to #2394
- Single-row end zone and autoscroll (check f) and the single-row drop onto the last parent's row (check e1): `check-e-single-row-onto-last-parent-attempt.png` shows the e1 attempt. Diagnosis: https://github.com/NickMonrad/kernel-ai-assistant/issues/2394#issuecomment-7452925591

## Round 6 (S23U)

- Head under test: `b69f6ad31` (`origin/main` merged in, which brings schema 61). APK: CI `pr-2388` asset from run 47613420241, versionCode 5448, sha256 `eae53f1a4a47633e9ebbd6fab8ab4d088551aa056d46dd7c5f2694296d8a939a`, installed with `adb install -r`.
- Device: Samsung SM-S918B (S23 Ultra), serial `RFCW11265XH`. Night mode on. Stay-on and screen timeout were not changed.
- Package: `ai.jandal.assistant.debug`. No crash, no migration error.
- List: disposable `Zz-1622-r5`.

| Check | Result | Evidence |
|---|---|---|
| d. Jiggle while held | PARTIAL | 8px drift held 3 s; order unchanged. Not a back-and-forth jiggle; no per-frame diff. |
| e1. Single row released on the last parent's ROW | NO MOVE | `e_row_contact.png`. Open, moved to #2394. |
| e2. Single row released over the last parent's CHILD | PASS | `e_child_contact.png`. |
| f. Single row dragged into the end zone | FAIL | `f_contact.png`. Open, moved to #2394. |
| g. Single row dragged to the top | NOT ACHIEVED | `g_top_contact.png`, `g2_top_contact.png`. Open, moved to #2394. |
| Dark-mode end zone | PASS (screenshot) | `r6_dark_endzone_drag.png`. |

Round-6 unit tests: `ListHierarchyInteractionTest` 59 tests, 0 failures.
