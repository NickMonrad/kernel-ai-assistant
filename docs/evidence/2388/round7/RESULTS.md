# Round 7 readouts (#2388), 2026-12-06

Device: SM-G991B (Galaxy S21), Android 15, serial R5CR605B71K. Package `ai.jandal.assistant.debug`, versionCode 5451, APK = `pr-2388` test merge `fe8caf4d` of head `5920b09fe`, sha256 `60643c3289d1bc7f20c86eb24d2ba723f8ab8ab32dfbeeff1bf41592569b3f2d`, installed with `adb install -r` (device previously had 5451 from another build, sha `5871255352b0…`). Installed base APK sha matches.

List: disposable `Zz-1622-r7` (created for this round). Rows, top to bottom at start: `Solo`, `Solo`, F4, F3, F2, F1 and `ParM` (M1, M2) expanded. Order readouts come from `uiautomator dump` (`readout_*.txt`: name, handle x, y, top, bottom, indent; `>` marks a child).

Focus was checked (`mCurrentFocus` = Jandal) before every input. The device dozed once; woken with `KEYCODE_WAKEUP` + `wm dismiss-keyguard`, no PIN. Stay-on and screen timeout were not changed.

| Check | Input | Before | After | Result |
|---|---|---|---|---|
| b. Expanded parent previews collapsed, moves one slot, children kept | ParM handle dragged 260px down, 800ms hold | `ParM M1 M2 Solo Solo F4 F3` (`readout_pre_b.txt`) | `Solo ParM M1 M2 Solo F4 F3` (`readout_post_b.txt`) | PASS: one slot down, M1 and M2 still indented under ParM |
| a. Collapsed parent one row down, then up | ParM collapsed, dragged 260px down, then 260px up | `Solo ParM Solo F4 F3 F2 F1` (`readout_pre_a.txt`) | down: `Solo Solo ParM F4 F3 F2 F1` (`readout_down_a.txt`); up: `Solo ParM Solo F4 F3 F2 F1` (`readout_post_a.txt`) | PASS: one slot down, back to origin |
| C8. Collapsed ParM dragged below F4 | ParM collapsed, dragged to F4's row + 12dp, 1000ms hold | `Solo ParM Solo F4 F3 F2 F1` (`readout_pre_a.txt`) | `Solo Solo F4 ParM F3 F2 F1` (`readout_post_c8.txt`) | PASS: `F4 ParM` |
| c. Force-stop and reopen, order kept | `am force-stop`, `am start`, reopen list | `Solo Solo F4 ParM F3 F2 F1` (`readout_pre_c.txt`) | `Solo Solo F4 ParM F3 F2 F1` (`readout_post_c.txt`) | PASS: order identical |
| h. Logcat free of KernelAI:E and AndroidRuntime:E | `adb logcat -v time` from before the drags to after check c | 215,472 lines, 490 `KernelAI` lines | 0 `E` or `F` lines from `KernelAI`, `AndroidRuntime` or the app | PASS |

Notes:
- The `Solo` row appears twice in this list: the first add of `Solo` was not visible on screen and was retried. Both rows are disposable test data.
- Screen recordings were made for a, b and C8, but the `.mp4` files were not finalised on the device (no `moov` atom) and could not be played or sampled. They are not in this folder. No frame strips for round 7. The readouts are the evidence.
- Check c had no recording.
