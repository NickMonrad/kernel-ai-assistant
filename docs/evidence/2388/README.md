# #2388 device evidence (round 4)

- Head under test: `15d6c47a2a` (APK built from it, `:app:assembleDebug`).
- Device: Samsung SM-S918B (S23 Ultra), Android 17, serial redacted to the lab device.
- Package: `ai.jandal.assistant.debug`.
- List: disposable `Zz-1622-r4`, deleted after the run. Structure at start, top to bottom: six unparented rows, `Parent Expanded1` (expanded, 1 child), `Parent Solo` (no children), `Parent Expanded` (expanded, 2 children), `Parent Collapsed` (collapsed, 3 children), `Beta` and `Alpha Fruit` (unparented, last rows). About 18 rows, longer than the screen.
- Screenshots are cropped to the list screen. No personal chats or account data are included.

## Results

| Check | Result | Evidence |
|---|---|---|
| a. Collapsed parent one row down, then one row up | PASS | Screen recordings (not committed): down moved `Parent Collapsed` below `Beta`; up restored the order. |
| b. Expanded parent previews collapsed, moves one slot | PASS | `check-b-expanded-parent-down.png` (frame strip, 24 frames at 2 fps). Mid-drag the dragged row shows collapsed; after drop `Parent Expanded` sits below `Parent Collapsed` with Kid X and Kid Y intact and expanded. |
| c. Force-stop and reopen | PASS for order | After `am force-stop` and relaunch, the order was unchanged. |
| d. Jiggle while held | NOT RUN | No per-frame diff of the held row was performed. |
| e. Single row released on a parent row becomes its last sub-item | PARTIAL | `Beta` (not the last row) dropped on the `Parent Expanded` row became its last sub-item (indented after Kid Y). `Alpha Fruit` (the last row) dropped on the same row did not move on two attempts (swipe and stepped drag). See `check-e-single-row-onto-last-parent-attempt.png`. **Open.** |
| f. Drag to the end zone | PARTIAL | `Parent Collapsed` (group) dragged into the end zone landed after `Alpha Fruit`. Single-row end-zone drop not run separately. The end zone sat above the FABs in the captures; not measured. |
| g. Autoscroll top/bottom | PARTIAL | `Alpha Fruit` dragged to the top edge with a 3 s hold landed at index 0; the list had scrolled to the top. Scroll speed not measured. Tracked in #2394. |
| h. Logcat | PASS | `logcat -d -s KernelAI:E AndroidRuntime:E` was empty after the checks. |

## Observations

- During drags the "Move to end of list" hint appears while the pointer is over the list, even when the drop lands elsewhere (seen in check b). Not fixed here.
- Stay-on and screen-timeout settings were not changed.
