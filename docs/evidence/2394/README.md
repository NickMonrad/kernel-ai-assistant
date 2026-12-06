# #2394 device evidence

Device: Samsung S21 (`R5CR605B71K`), list `Zz-2394` (disposable).

## Pinning proof (bottom-edge hold, 25 rows): PASS

- Build: versionCode 5462 (`:app:assembleDebug -PversionCode=5462`).
- Row01 held at the bottom edge for 5 s: list autoscrolled; dropped in the gap above Row20 (after Row19).
- Result order: Row18, Row19, Row01, Row20, Row21. No pointercancel, no KernelAI:E in logcat.
- Files: `pinning-proof-s21.mp4`, `pinning-hold-bottom-edge.png`, `pinning-target-above-row20.png`.

## Owner case (versionCode 5461): PASS

- `owner-case-before-5461.png`: Orange juice top-level below Pantry (Rice and Pasta are Pantry's sub-items).
- `owner-case-mid-drag-5461.png`: finger held over Pantry's header; the line sits after Pasta and the chip reads "Into Pantry, after Pasta". Rows stay still.
- `owner-case-after-5461.png`: Orange juice is a sub-item of Pantry after Pasta.

## Device checks C1–C8: NOT COMPLETED

- C2 (Row02 onto Pantry, 1.5 s hold, expected last sub-item of Pantry): the drag applied; Row02 is indented under Pantry after Rice, Pasta and Orange juice. Screenshot shows the result; no recording of the hold was kept.
- C3–C8: not reliably run. Repeated attempts were interrupted: the notification shade returned after gestures and aborted the scripted runs, and interrupted runs left the list order changed (Row02 and Orange juice both still under Pantry). No pass/fail result is claimed for C3–C8.
- C1 and C7 require per-frame indicator timing and a jiggle-highlight check that was not measured.
- Plan fixture names (Solo, ParL, T1–T5, F2, F4) do not exist on the `Zz-2394` list; any check would have mapped them to the current rows.

Automated coverage for the same rules (not device): `HierarchyDragControllerTest` (21 JVM tests) and `HierarchyDragFrameTest` (androidTest, fixed-geometry harness, not the full screen).

## Light and dark: chip and line (versionCode 5462)

- `light-chip-line-5462.png`, `dark-chip-line-5462.png`: captured during a hold (finger down, 1.5 s). Both show the accent line and the chip "Top of list". The hold position (Pantry header, y≈623 px) read "Top of list", not "Into Pantry". Cause unknown (see the correction below). Not a group-highlight capture.
- Chip contrast (sampled from the screenshots): white text on #4F7942 background = 5.07:1 in both themes (WCAG 4.5:1 threshold met).
- Night mode set with `cmd uimode night yes` for the dark capture and restored to `no` afterwards.

## Device checks, second pass (heads-up set to 0 for the run, restored to 1 afterwards)

Starting state was not re-seeded: the list had been left in an interrupted order (Row03 top-level; Pantry with Rice, Pasta, Row02, Orange juice). Each check read its own start order.

- C1 (drag top-level row 420 dp down, ~2 s): recorded `c1-stall-drag-down-s21.mp4`. Chip read "Into Pantry, before Row02." during the drag. Per-frame timing NOT valid: first parser used wrong framestats columns; not re-measured for C1.
- C3, C4, C5: gestures did not apply (no chip, order unchanged). C3 and C5 used the wrong handle x for child rows. Not counted as pass.
- C6: started; list left the screen mid-run. Not counted.
- C7 (jiggle): NOT RUN. C8 (collapsed group): NOT RUN.
- Light/dark "Into Pantry" capture: NOT done in this pass.

## Third pass: C3–C8 root cause, re-seeded list (S21, debug build 5463 with temporary KernelAI log, removed before commit)

SUPERSEDED. The results below were measured on 5463. They are not re-verified on any later build, and the C4, C5 and C8 recordings were deleted: the mp4 files lacked a moov atom (`pkill` on the local adb process, not on-device), so they cannot be played.

Re-seed start order (top to bottom, Zz-2394, 33 rows): Top01, Top02, Top03, Top04, Pantry (children Rice, Pasta, Orange_juice), Row01.–Row25.

Log: `2394-DBG target=` (hover change) and `2394-DBG release ... highlighted= committed=` (release). Every release logged highlighted == committed.

- C3 (child to top gap of a top-level row): two failed attempts, both gesture problems, no app bug.
  - Attempt 1: release point y≈2081 sat inside the bottom 64 dp autoscroll band. The list scrolled under the still finger, so the target swept ParentRow 83→75 (Row01→Row09) and the release committed Row09. The chip read "Into Row07" was stale by the time it was read.
  - Attempt 2: y=1562 was inside Row08's middle parent band, so it committed "Into Row08" (highlight == release). Text-node bounds were used instead of row bounds, which caused the misestimate.
  - Attempt 3 (y=1500, Row08 top gap): chip "Above Row08." held; release `TopLevelInsertion(beforeParentRowId=76)`. PASS.
- C4 (top-level row to bottom edge, 4 s hold): chip "Move to end of list"; release committed Top01 last. PASS on 5463 (superseded). Recording deleted (corrupt).
- C5 (top edge, 4 s hold): Top02 was already first, so no change and no chip (no-op, expected). Pantry to top edge: chip "Top of list"; release `TopLevelInsertion` at top, highlight == release. PASS on 5463 (superseded). Recording deleted (corrupt).
- C6 (top-level row into Pantry): Top03 held over Pantry (y≈596). Light chip "Into Pantry, after Pasta", release `ParentRow(87)`. Dark chip "Into Pantry, after Top03", release `ParentRow(87)`. Captures: `into-pantry-light-s21.png`, `into-pantry-dark-s21.png`. Pantry sits in the top band region (y≈596), outside the autoscroll band but not mid-screen; the list cannot scroll Pantry lower because it is the first row.
- C7 (3 s hold, ±8 px jiggle): NOT VALID. No target was ever entered (no log lines, empty chip), so the check tested nothing. Not claimed as a pass.
- C8 (collapsed group below): NOT RUN.

### Completion of C7 and C8 (same pass)

- C7 PASS (hold and ±8 px jiggle, 40 moves): source Row02, target Row01 centre. Chip "Into Row01." before and after the jiggle; log shows no target transitions between entry (22:19:19.715) and release (22:19:35.995); release committed `ParentRow(83)`. Recording `c7-hold-and-jiggle-s21.mp4`. Earlier C7 attempts were invalid: a 3 s hold on the row long-pressed into multi-select mode, and that blocked drags. Selection was cleared with the close X.
- C8 PASS on 5463 (superseded; collapsed group below): Row01 collapsed, Row05 dropped in the gap below it. Chip "Above Row03."; release `TopLevelInsertion(beforeParentRowId=81)`, highlight == release; order Row01, Row05, Row03 (Row05 not nested into the collapsed group). Recording deleted (corrupt).
- Device restored: heads-up 1, night mode no, logcat stopped, lock released.

## Fourth pass (versionCode 5465, Android 15, S21 `R5CR605B71K`)

Build: `:app:assembleDebug -PversionCode=5465` on the H1/M1/M2/M3/H2/L-series changes. Android version `ro.build.version.release` = 15.

- Gfx drag (`gfxinfo framestats`, scripted drag of row 1 over the 33-row `Zz-2394` list, 120 frames):
  - Baseline 5464 (two runs): p50 11.85/10.49 ms, p90 32.66/31.72 ms, p99 38.65/42.13 ms, frames over 16.7 ms 34.2%/35.0%.
  - 5465 (two runs): p50 11.06/10.59 ms, p90 30.45/27.97 ms, p99 116.48/111.97 ms, max 127.54/119.81 ms, frames over 16.7 ms 20.0%/15.8%.
  - Read: fewer frames over budget, but a tail of about two frames near 110–120 ms that recurs in both runs. The cause is not isolated; it was not investigated further in this pass.
- C3 (child to top gap of a top-level row): NOT PASSED in this pass. The gap above Top02 is also Pantry's trailing child gap, so the chip read "Into Pantry, after Top04". The gap above Row01 gave "Into Top02". Cause (H3): the hover hysteresis was 8 dp, wider than the 6 dp spacing between a group's final child gap and the next row's top gap, so the target could not hand over between them on a downward drag. The earlier explanation (rows shifting under a held finger) was wrong: a 5 s stillness check on 5465 showed no non-source row bounds changing. H3 is fixed in code; the device run on 5466 is not done.
- C4, C5, C7, C8: NOT RUN in this pass. The scripted run stopped at C3 (its fixed item was absent). Results from the third pass (versionCode 5463) are not valid for 5465.
- C9 (10-child parent, final child gap below the fold): superseded by the ninth-pass C9 result (PASS on 5483, line 143). C10 (group over another parent's child gap, "Can't drop here"): NOT RUN on this pass. Covered by JVM tests only: `HierarchyDragControllerTest` (12-child parent, `dragMustEnd` truth table) and `ListHierarchyInteractionTest` (`group over a child gap is disallowed and release commits nothing`).
- Device restored after the run: heads-up 1, night mode `no`, `/tmp/jandal-s21.lock` released, no `screenrecord` running.

Correction (L11, L17): the "Top of list" captures in the 5462 section were taken with the finger on the Pantry header during a hold, not as a group-highlight capture. The cause of the chip text is unknown: no per-frame log was kept. The autoscroll band is not an input to hover resolution (`hoverTargetAt` takes no scroll input), so the band is not an explanation for it.

Automated: `:feature:settings:testDebugUnitTest` green (670 tests, 0 failures). `:feature:settings:compileDebugAndroidTestKotlin` compiles. The androidTest suite (`HierarchyDragFrameTest`, including `removingTheHandleMidDragEndsTheDragOnce`) was not run on a device.

## Fifth pass (versionCode 5467, Android 15, S21 `R5CR605B71K`)

Build: `:app:assembleDebug -PversionCode=5467`, includes the 100 ms hover dwell (`947f06b20`) on top of the H3 hysteresis cap.

- C3 up (child Rice to gap above Top02): PASS. Hold chip "Above Top02"; release moved Rice to top level before Top02. Recording `C3up.mp4` (53 s).
- C3 down (child Rice to gap above Row01): PASS. Hold chip "Above Row01."; release moved Rice to top level before Row01. Recording `C3down2.mp4` (45 s).
- C4 (top-level Top03 to bottom end zone): PASS on order: Top03 ended after Row25. The "Move to end of list" hold chip was not logged by the script. Recording `C4.mp4` (45 s).
- C7 (Top01 held over Pantry with jiggle): chip stayed "Into Pantry, after Orange juice" across all nine samples; release made Top01 a child of Pantry. Recording `C7.mp4` (35 s).
- C5 (child Rice to top edge, release at Top01 top minus 24 px): PASS. Hold chip "Top of list"; release placed Rice top-level at the top of the list, before Top01. An earlier C5 run released at y=560 (over Top01, hold chip "Into Top01"); that was the wrong target and is not counted. Recording `C5c.mp4` (44 s).
- C6 (top-level Top03 onto Pantry): PASS. Hold chip "Into Pantry, after Orange juice"; Top03 is now a child of Pantry after Orange juice. Recording `C6.mp4` (45 s).
- C8, C9, C10, owner case: NOT RUN.
- Screenshots: light, dark (night mode `yes`), and font 1.3 list states captured (`shot_light.png`, `shot_dark.png`, `shot_font13.png`, local only). The "Can't drop here" and "Scrolling…" states were NOT captured.
- Framestats 60/120 Hz for head 5467 and the 50ce8e211 baseline (M10): NOT RUN.
- H4 (first row of a 40-row list, screenrecord with frame grabs): NOT RUN. H4 is device-only; no androidTest covers it.
- M11: `HierarchyDragFrameTest`, `HierarchyDisclosureAndDropTargetTest`, `HierarchySwipeRevealTest` on the S21 after wake and keyguard dismissal: 7/7 OK (`/tmp/2394_dev/m11_r3b.log`).
- Recordings are local only (`/tmp/2394_dev/*.mp4`), not committed; each has a valid duration per ffprobe.
- Device restored: heads-up 1, night mode `no`, font scale 1.0, androidTest APK removed, `/tmp/jandal-s21.lock` released, no `screenrecord` running.

Automated (this pass): `HierarchyDragControllerTest` 26/26, `ListHierarchyInteractionTest` 50/50, `:feature:settings:testDebugUnitTest` 672 tests, 0 failures.

## Sixth pass (head `8fe3b2d72`, versionCode 5474, S21 `R5CR605B71K`)

Build: `:app:assembleDebug -PversionCode=5474` from `8fe3b2d72` (M12 return-only dwell, M13 top zone, L18 unwritten-drop clear, L20 copy-on-change). Pushed to `origin/feat/2394-list-drag-controller`; CI on this head was not checked in this pass.

- C5b (child Rice held at screen y=560, list at start): PASS. Hold chip "Top of list" (was "Into Top01" on 5467). Release committed Rice as top-level at index 0; DB `list_items` Rice `orderKey=-1`, `parentItemId` empty. Recording `C5b_head.mp4` (44.1 s). No state screenshot: the post-release capture caught the notification shade.
- Note: after the top drop Compose keeps the first visible key (Top01), so Rice sits above the viewport until the user scrolls up. Not fixed in this pass; UX finding.
- C3 down (Orange juice at human speed to gap above Row03): PASS on order: Orange juice between Row02 and Row03. Recording `C3_head.mp4` (38.5 s).
- C3 brisk release (fast stop-and-release; the move timing was not measured): release at Row05 centre + 30 px is inside the row body, so the commit was a ParentRow nest under Row05 (DB `parentItemId` = Row05 id). The target was wrong, not the controller; the stop-frame highlight itself was not captured. Recording `C3brisk_head.mp4` (37.9 s). An earlier brisk attempt with 6 moves in 120 ms ended before the drag started (no move); not counted.
- C4, C6, C7, owner case, C8, C9, C10, "Can't drop here" and "Scrolling…" captures, H4 40-row check: NOT RUN in this pass.
- M11 (head `8fe3b2d72`): `HierarchyDragFrameTest`, `HierarchyDisclosureAndDropTargetTest`, `HierarchySwipeRevealTest`, `HandleAccessibilityActionsTest` on the S21: `OK (9 tests)` (`m11_head8fe_r2.log`). First run errored with "No compose hierarchies found" because the app was behind the notification shade; cleared by wake, dismiss-keyguard, collapse. Not a test failure.
- M10 (debug build, head `8fe3b2d72`, one drag of 20 steps): 161 frames, janky 20.5%, p95 36 ms, p99 53 ms (`gfx_head8fe_debug.txt`). The earlier 5465 p99 of 116 ms is a different build and is NOT a baseline; the release baseline `50ce8e211` comparison was NOT run, so M10 is open.
- Automated: `:feature:settings:testDebugUnitTest` for `HierarchyDragControllerTest` 30/30, `ListHierarchyInteractionTest` 50/50, `ListsItemSortPersistenceTest`, `ListsViewModelCheckedReminderTest` all green; `:feature:settings:compileDebugAndroidTestKotlin` and `:feature:settings:assembleDebugAndroidTest` compile.
- Device restored after the run: heads-up 1, night mode `no`, font scale 1.0, no `screenrecord` running, `/tmp/jandal-s21.lock` released.
- C4 (top-level Top03 held over the bottom edge at y=2200, then released on the "Move to end of list" zone): PASS. Chip reads "Move to end of list"; Top03 is the last row after release. Screenshot `scrolling_light_head8fe.png` taken during the bottom-edge hold shows the "Scrolling…" hint (light mode only; dark mode not captured).
- Still NOT run: owner case, C8, C9, C10, H4 40-row check, "Can't drop here" capture, dark-mode captures, M10 release-build framestats (50ce8e211 baseline), C7 at a junction (L19), M7 (S23U, blocked by another agent).

## Seventh pass (head `a3226aa3b8`, S21 `R5CR605B71K`, H5 and M14)
- Build: `:app:assembleDebug -PversionCode=5480` from `a3226aa3b8` (drag-only top zone H5, scroll to a top drop M14). Installed with `install -r`.
- Automated: `HierarchyDragControllerTest` 31/31, `ListHierarchyInteractionTest` 50/50, `ListsItemSortPersistenceTest` 24/24 (L23 onUnwritten cases), all green. `:feature:settings:compileDebugAndroidTestKotlin` compiles.
- C5 (child Rice held at the top edge, y=560, list at start, H5): PASS. Hold chip "Top of list". Release placed Rice top-level at index 0; DB `orderKey=-1`, `parentItemId` empty (list id 15, `zz-2394`). Recording `C5_h5.mp4`; screenshots `h5_after_release.png`, `h5_reload.png` (after force-stop and relaunch: same order).
- Owner case: Orange juice dragged onto Pantry. Chip "Into Pantry, after Pasta". DB: Orange juice `parentItemId`=Pantry, `orderKey` 2 (after Pasta 1). Recording `owner_case.mp4`.
- Still NOT run in this pass: C11, C7 junction (L19), C8, C9, C10 captures, H4 40-row check, dark-mode captures, M10 head-versus-baseline framestats, M7.
- Device state: heads-up set to 0 during runs; restore to 1 at end of run.

## Eighth pass: C11 and C10 (debug build 5480, S21 R5CR605B71K)

- C11, drop into first row of a short list (H5 regression): PASS on the target, with a finding (superseded by the ninth pass). List `zz-short` (Charlie, Bravo, Alpha). Alpha dropped into Charlie: chip "Into Charlie", Alpha is now Charlie's child (`C11_after_release.png`, `C11_into_first_row_hold.png`). Finding: on this short list "Top of list" covers Charlie's band from about y 470 to 695; "Into Charlie" appears only at y 720 to 745. Reachable but narrow. Review H5 zone layout on short lists.
- C10, "Can't drop here" on a group over its own children: captured light (`C10_cant_drop_light.png`, y 1956) and dark (`C10_cant_drop_dark.png`, y 1936). The refusal lands in the gap between Top04 and Row01, not inside Pantry's child gap as the spec describes. Release at the refusal left the order unchanged. Dark frames were taken with dark mode set before the drag; toggling night mode mid-drag cancels the drag.
- Not run in this pass: C8, C9, H4, C7, M10.

## Ninth pass (head `e54b7737e`, S21 `R5CR605B71K`, debug build 5483, H6 M16 L26)
- Build: `:app:assembleDebug -PversionCode=5483` from `e54b7737e` (H6 top zone only on a list that can scroll at lift, M16 top-edge arming, L26 source-gap no-target). Installed with `install -r`. CI on `e54b7737e` (run 47677567742) passed all jobs.
- C11 on a 3-row list (`Zz-short`: Charlie, Bravo, Alpha): at lift Charlie stayed at bounds (336,554,500,626) with no top zone; Bravo dropped "Into Charlie" and is a child of Charlie after release (indent x 408). Screenshot `h6_c11_3row_hover_charlie.png`. A second attempt hit a multi-select long-press and committed nothing; its capture was discarded.
- First row lifted at the top edge of the long list (`Zz-2394`), 4 s hold, tiny move: Top02 and Pantry bounds unchanged at hold (no autoscroll, M16). Release on the origin left the order unchanged.
- C5 long list (child Rice held at y=560): PASS. Chip "Top of list". Rice committed top-level at index 0 (indent x 336). Screenshot `h6_c5_long_top_after.png`.
- Owner case (Orange juice onto Pantry): PASS for the chip and parent ("Into Pantry, after Pasta"; Orange juice indent x 408 under Pantry). Pantry was on screen (not below the fold), so the M15 below-fold autoscroll clause is NOT covered by this pass.
- C7 junction (Top01 held over Pantry, 8 px jiggle, 9 chip samples): chip stayed "Into Pantry, after Orange juice" in every sample; no alternation (PASS for stability, not for the sway itself). Side effect: the C7 script ends with an UP at the target without a chip gate, so Top01 was committed under Pantry after Orange juice. Top01 was restored to top level at index 0 (chip "Top of list"); Rice is now at index 1, not 0. Test-data order differs from the seeded order.
- H4 (Rice, top level, held in the bottom band at y 2200 for 8 s): list autoscrolled to the end; chip "Move to end of list". Frames `h4_bottom_hold_t0.png` (t=2 s) and `h4_bottom_hold_t8.png` (t=10 s); full recording local only. The release was on the origin row after scroll, not a verified no-op: Rice was still top-level afterwards, but the bottom-list state was not verified row by row.
- C8 (collapsed group, top-level drop below it): PASS on build 5483. The first attempt targeted "Below Pantry", which is not a chip the controller emits (gap chips are "Above <row>" and "Into <parent>…"); that attempt stays NOT PASS. Retry: Pantry collapsed via "Collapse sub-items"; Top04 dragged to the gap above Row09 (the first top-level row after the collapsed Pantry); chip "Above Row09.", released. Order after: Pantry, Top04, Row09. Screenshot `c8_collapsed_group_above_row09_after.png`.
- C9 (10-child parent, chip and anchor): PASS on build 5483. Pantry was seeded to 10 children (Pasta, Orange juice, Row01–Row08; each drop released on an "Into Pantry" chip). Top03 was dragged onto Pantry's row: chip "Into Pantry, after Row08.", released; Top03 left the top level and sits below the Pantry children (not visible in the final screenshot). Screenshot `c9_pantry_10child_after.png` shows Pasta, Orange juice, Row01–Row03 indented under Pantry. The anchor was taken from the chip text; the final child, Top03, is below the fold and was not re-read.
- M10 framestats (same script `gfx_drag.py 30`, debug builds, one S21, 120 frames per run, `gfx_stats.py`): head `e54b7737e`/5483: p50 10.8, 9.6, 9.6 ms; p90 26.4, 24.6, 23.7 ms; p99 31.0, 30.2, 26.2 ms; over 16.7 ms 16.7%, 14.2%, 15.0%. `50ce8e211` (versionCode 5470, built from a detached worktree at `/home/lokhor/.omp/wt/m10-50ce8e211`) is an EARLY PR build (commit 9 of this PR, already on the own controller), NOT the library baseline: p50 27.8, 38.2, 43.4 ms; p90 53.8, 68.6, 87.2 ms; p99 75.2, 112.7, 191.4 ms. Raw framestats: `m10_120hz_5483_run1.txt`, `m10_120hz_early_pr_50ce8e211.txt`.
- M10 caveats: list rows drifted between runs (each drag moved a row), so the two DB states differ; framestats are debug-only. Direction, not a controlled benchmark. Release-build comparison is still open.
- C10 dark was captured on build 5480 (see eighth pass).
- Device restore: heads-up set back to 1 at the end, lock `/tmp/jandal-s21.lock/` released (rmdir), screen_off_timeout restored to 30000.

## Tenth pass (round 6: head `c5a9220314` M17 fix, androidTests, M10, L28; S21 `R5CR605B71K`)

- M17 (top zone decided once, on the first drag frame): commit `c5a9220314`. JVM: `HierarchyDragControllerTest` 35/35, `ListHierarchyInteractionTest` 50/50, `ListsItemSortPersistenceTest` 24/24.
- androidTest manifest: commit `e39458357e` added `androidTestImplementation(libs.compose.ui.test.manifest)`. Round 7 (L31) removes it again: the merged androidTest manifest is byte-identical with and without the line, so it was a no-op. The 96 "No compose hierarchies found" failures in the 04:37 to 04:54 run were device dozing (#1483, `validation.md:36`): `PermissionFlowContextualSmokeTest`'s `setUp` wakes the device, and every later compose class passed in the same APK. `/tmp/2394_dev/instr_settings.log`.
- androidTests on S21 (`am instrument`, test APK from `e39458357e`):
  - `HierarchyDisclosureAndDropTargetTest` + `HierarchyDragFrameTest`: OK (8 tests).
  - Full package `com.kernel.ai.feature.settings`: 175 run, 173 pass, 2 fail. Neither is in this PR's diff; neither is proven on main:
    - `ListsRowOverflowActionsTest.strandedWorkOffersKeepOrDiscardInsteadOfAPlainCopy`: "Failed to inject touch input" on the second `performClick` (fails 1 of 12 in a class run).
    - `PermissionFlowContextualSmokeTest.handsFreeCalling_revokedShowsContextualSurface`: "Expected text not visible: Allow hands-free calling?".
- S5 group-collapse replica (`liftingAGroupThatCollapsesToAShortListKeepsTheRowsAboveInPlace`; 800 dp viewport, 88 dp spacer, `animateItem(tween(250))`): it discriminates M17.
  - Zone decided before the collapse: FAIL, "R1 must not move at 100 ms", R1 moved 61 px.
  - Fixed order: PASS, R1 unchanged at 16, 100 and 300 ms.
  - Limit: this is a replica, not the Robolectric scratch S5. The 48 dp end-gap growth during drag is not in it, so the 48 dp figure is not reproduced on device.
- M10, 120 Hz, like for like (`m10_120hz_*.txt`; `gfx_stats.py` output):

  | Build | Runs: p50 / p90 / p99 (ms) | Frames over 16.7 ms |
  |---|---|---|
  | 5464, library baseline (`origin/main` 578969867, built from `git archive` at `/tmp/m10-5464`) | 11.85, 10.49 / 32.7, 31.7 / 38.7, 42.1 | 34.2%, 35.0% |
  | 5465, PR build (fourth pass) | 11.06, 10.59 / 30.5, 28.0 / 116.5, 112.0 | 20.0%, 15.8% |
  | 5483, head at the time (`e54b7737e`), 3 runs | 10.78, 9.61, 9.63 / 26.4, 24.6, 23.7 / 31.0, 30.2, 26.2 | 16.7%, 14.2%, 15.0% |

- M10 at 60 Hz (`settings put system peak_refresh_rate 60` and `min_refresh_rate 60`; values confirmed by `dumpsys display` fps=60):
  - Head with M17 (`c5a9220314`, versionCode 5490), 2 runs, 120 frames each: p50 11.09, 11.59 ms; p90 20.59, 22.00 ms; p99 29.67, 30.70 ms; over 16.7 ms 19.2%, 21.7% (`m10_60hz_head_run1.txt`, `m10_60hz_head_run2.txt`).
  - 5464 library baseline at 60 Hz: NOT obtained. The seed script fails on the library build (its Rice to Pantry drag does not engage), so the list state differed from the head run. Not reported as a baseline. The 60 Hz comparison the owner asked for is still open.
  - Caveat: no 120 Hz run of the M17 head; the 120 Hz head rows are `e54b7737e`/5483.
- L28 (scrolled list, row handle in the top 64 dp, lift and hold 2 s, then move up): PASS for the autoscroll gate.
  - No chip during the 2 s hold (the list was not re-read during the hold).
  - After the lift and an upward move, chip "Top of list" on the first poll.
  - Release placed the row first: order `Row22., Top01, Top02, Top03, Top04, Pantry, Rice`.
- M15 owner case with all parents expanded (Row20 parent, Top01 dropped as its last child, Pantry below the fold, autoscroll): PASS, recorded earlier in this pass. The Pantry-specific variant is NOT RUN.
- NOT RUN in this pass: M15 Pantry-specific case, L19 sway across a real junction, L25 60 Hz release frame (an earlier attempt aborted), L22 brisk real-speed run, M7 (S23U, held by another agent).
- Device restore: heads-up 1, screen_off_timeout 30000, `peak_refresh_rate` and `min_refresh_rate` unset (null), night mode no, font scale 1.0, screenrecord stopped. Lock `/tmp/jandal-s21.lock` released.

## Eleventh pass (round 6b: M15 Pantry-specific case, L19 sway, main androidTest comparison; S21 `R5CR605B71K`, head 5490 app)

- M15 Pantry-specific case (all parents expanded, Pantry below the fold, bottom-edge autoscroll): PASS.
  - Setup: Pantry group moved to the end of the list (bottom hold, chip "Move to end of list", released; DB `orderKey` 33).
  - Orange juice lifted at the top of the list (Pantry off-screen), held at the bottom edge (y 2200). The list autoscrolled until Pantry's header was on screen.
  - Release at Pantry's header (y 798): chip "Into Pantry, after Pasta".
  - DB (`list_items`, `zz-2394`): Orange juice `parentItemId` = Pantry's `itemId` `4991e987-…`, `orderKey` 2, after Rice (0) and Pasta (1). Last child.
  - Known observation: the chip set at release held two labels, "Into Pantry, after Pasta" and "Move to end of list". The UI shows both, not one. Not isolated; the release target was the Pantry chip.
  - Contact sheet `m15_pantry_case_contact_sheet.png` (8 s per frame). Recording `m15p_b.mp4` local only.
- L19 sway: PARTIAL.
  - Lift Row25 (top-level, DB orderKey 32) to the Pantry-to-Rice seam (y 936). Sway ±8 px (3 dp at density 2.625), 10 cycles, 20 MOVE events.
  - Measured per-side time, 115–172 ms (target 110–150 ms; the max 172 ms is over target). Each side was one `adb shell input motionevent` plus a 65 ms sleep.
  - Chip read "Into Pantry, after Orange juice" before and after the sway (no per-cycle chip read).
  - Contact sheet `l19_sway_contact_sheet.png` (4 s per frame). Per-cycle flicker is not visible at this sampling; the recording `l19.mp4` (local only) was not frame-analysed.
  - Observation: the list autoscrolled during the recording (Row25 moved up about 2 rows over the frames) with the finger at y 936, not the bottom edge. Cause not isolated. Not counted as a pass.
  - DB unchanged after the run: Row25 top-level orderKey 32, Pantry 33, children Rice, Pasta, Orange juice.
- Main androidTest comparison (worktree `/home/lokhor/.omp/wt/main-2394` detached at `origin/main` `578969867`, `:feature:settings:assembleDebugAndroidTest`, test APK installed on S21):
  - Test-only change in the temp worktree, not committed: `androidTestImplementation(libs.compose.ui.test.manifest)` added to `feature/settings/build.gradle.kts`. Main has the dependency as `debugImplementation` only; without this, every compose androidTest fails with "No compose hierarchies found" and the comparison would not be like for like.
  - `ListsRowOverflowActionsTest` (class, 12 tests): 3 of 3 runs, 1 failure each, `strandedWorkOffersKeepOrDiscardInsteadOfAPlainCopy`, "Failed to inject touch input" (node `lists_row_discard_local_changes` not found). Logs `androidtest_main_rowoverflow_{1,2,3}.log`.
  - `PermissionFlowContextualSmokeTest#handsFreeCalling_revokedShowsContextualSurface`: 3 of 3 runs FAIL, "Expected text not visible: Allow hands-free calling?". Logs `androidtest_main_permflow_{1,2,3}.log`.
  - Result: both failures also occur on main. Neither is caused by this PR's hierarchy code. Head reproduced the row-overflow failure 1 of 12 in a class run; main reproduced it 3 of 3 class runs (small sample, different run conditions).
- Device state: the main androidTest APK (`com.kernel.ai.feature.settings.test`) is now installed on the S21 in place of the head test APK. Reinstall the head test APK before the next head androidTest run.
- Device restore: heads-up 1, screen_off_timeout 30000, screenrecord stopped, lock `/tmp/jandal-s21.lock` released. Heads-up 0 and screen timeout 1800000 during runs.

## Twelfth pass (round 7: L31, M18, L28, M15 rerun, L32, L29; S21 `R5CR605B71K`, head 5490 app, build 5483 for the c10b frames [INFERENCE])

- L31: `feature/settings/build.gradle.kts` ui-test-manifest line removed. The eleventh-pass "no-op" wording is corrected above: the removal is a dependency cleanup; the 96 compose failures were device dozing (#1483, `validation.md:36`).
- L32: lowercase `c10_cant_drop_{light,dark}.png` (different content, unreferenced) renamed to `c10b_group_over_other_child_{light,dark}.png`. The uppercase `C10_cant_drop_*` files stay and are referenced at eighth-pass line 131.
- L29: KDoc in `HierarchyDragController.kt` and `docs/UX_PATTERNS.md` line 495 now say a group drag collapses its children at lift; eighth-pass C11 bullet marked superseded.
- M18 (60 Hz controlled pair, final run, `m18r7_*`): device seeded with head before each half; base half is `install -r -d` 5464 over the head-seeded data; selection cleared before each drag.
  - Head: warm-up discarded; run1 120 frames, p50 14.5 ms, p90 41.0, p99 52.9, max 57.1, over16.7 43 (35.8%); run2 120 frames, p50 14.2, p90 38.4, p99 42.7, max 42.9, over16.7 38 (31.7%).
  - Base 5464: warm-up discarded; run1 88 frames, p50 29.0, p90 80.7, p99 95.9, max 95.9, over16.7 83 (94.3%); run2 7 frames (p99 252 ms), NOT A VALID SAMPLE. The app drew only 7 frames across the drag window. Same failure in 3 of 3 base run2 attempts (see below).
  - Pair result: NOT COMPLETE. The base run2 is unusable, so the 5464 vs head comparison rests on one base run. Treat the base numbers as single-run.
  - Invalid attempts, kept out of the table: attempt1 (head seed failed, head install refused with downgrade, base ran on unseeded data); attempt2 (base run2 7 frames, selection state unknown); attempt3 (base run2 7 frames with "1 selected" state on screen, Row03 checked). Final run cleared selection before every drag and still got 7 frames.
  - Observation (not diagnosed): on 5464 the second drag in the same session stops drawing after about 7 frames. logcat has `Choreographer: Skipped N frames` on other runs; no ANR was logged. Cause not isolated.
- L28 (redo, can fail): lift past touch slop first (40 px over 10 steps), then hold 2.0 s, then move up 30 px. Script `l28b.py`, log `l28r7_hold_autoscroll_run.log`.
  - Lifted row moved with the finger (523 to 539). Reference row top stayed at 775 at 0.2 s and 2.0 s (no autoscroll during hold).
  - After the upward move, chip "Top of list" on the first poll (autoscroll triggered).
  - PASS on this check. Earlier version (`l28.py`) was not a valid test: the band was wrong, and the hold happened before touch slop.
  - Two false-positive bugs in my own assertion were found and fixed before this run (first-visible row changes when the lifted row leaves the flow). The final check tracks a non-dragged row.
- M15 owner case rerun (`m15r7_owner_attempt_*`): NOT REPRODUCED.
  - Top01 dragged from the top toward Row20. The chip read "Into Row22." on every frame in the hover loop, never "Into Row20.".
  - The script's fallback returned to origin and released. DB after: Top01 is now depth 1 with parent `c454b759-…` (the Row22 group). Before: top-level, orderKey 0.
  - The drop into Row22 happened on a release the script did not intend to be a Row22 drop. This is an unexplained nested drop. It is an OPEN QUESTION for review, not a pass. The eleventh-pass owner case result is not reproduced by this run.
  - Video `m15r.mp4` (29 MB) kept local, not committed.
- L19 sway at the junction: NOT RUN this pass. Remains PARTIAL from the eleventh pass.
- Not run: M7 (S23U, held by another agent; waits on owner), L22, L25.
- Device restore: heads-up 1, screen_off_timeout 30000, night mode no, font 1.0, screenrecord stopped, lock `/tmp/jandal-s21.lock` removed. Device runs head 5490.

## Thirteenth pass (round 8: M15 chip-aimed rerun, L19 junction sway, M18 base run2 retry; S21 `R5CR605B71K`, head 5490 app, base 5464 for M18)

- M15 owner case, chip-aimed rerun: PASS (`m15r8_owner_chip_aimed_run.log`, `m15r8_db_before.txt`, `m15r8_db_proof.txt`, `m15r8_owner_chip_aimed_recording.mp4`).
  - Sweep 700 to 1900 px in 16 px steps, 0.2 s settle, chip read each step. Released only on the exact chip "Into Row20." (y 1132, chip held 2 s, then released).
  - DB: Top01 `parentItemId` = `f0ad603a-…`, which is Row20's `itemId` (orderKey 27). Top01 orderKey 0 is its only child. Before: Top01 top-level, orderKey 0.
  - Order after: Row18, Row19, Row20, Top01, Row21, Row22, Row23.
  - The first attempt with a narrow sweep (±60 px around stale row bounds) read "Into Row21." across the band and did not release (`m15r8_first_attempt_no_match_run.log`, DB unchanged).
  - The round-7 attempt (`m15r7_owner_attempt_*`) landed in Row22 because of script targeting, not a controller defect. The release chip matched the highlight at release time; the r7 script's fallback sweep aimed at a stale row position. The round-7 "unexplained nested drop" entry above is superseded by this explanation, which the logs support.
- L19 junction sway (Pasta to Orange juice, ±8 px, 10 cycles): NOT A PASS. Observed chip flicker; cause not established.
  - Setup: Top03 (top-level) lifted; junction measured after lift (Pasta 1778 to 1850, Orange juice 2030 to 2102, junction y 1940). Sway 20 half-cycles. Script `l19c.py`, log `l19r8_sway_run.log`.
  - Chip label sequence from the 120 fps decode (`l19r8_chip_label_runs.txt`, crop y 1620 to 1880, label from chip right edge):
    - 2.71 to 3.30 s: "Into Pantry, after Pasta" (visible 0.6 s)
    - 3.31 to 3.81 s: no chip (0.5 s blank)
    - 3.82 to 4.88 s: "Into Pantry, before Pasta"
    - 4.89 to 14.97 s: "Into Pantry, after Pasta" (until the end-of-script release)
    - 14.98 s onward: no chip
  - Frame checks: 4.0 s reads "Into Pantry, before Pasta" (`l19r8_chip_before_pasta_t4s.png`); 6.0 s reads "Into Pantry, after Pasta" (`l19r8_chip_after_pasta_t6s.png`).
  - Timing: logged per-side times 149 to 231 ms, median 169 ms (mev + 65 ms). The recording shows only three label changes across about 2 s, not 20 alternations, and the 4.89 to 14.97 s "after" run does not match the script's timeline (the release should follow the sway within about 1 s). Screenrecord is variable frame rate (83 source pts over 15 s), so per-side flips are not resolvable from this file.
  - The release at the junction committed Top03 into Pantry after Pasta (test data).
  - Reading: during a ±8 px sway the target flips between "after Pasta" and "before Pasta" and the indicator briefly disappears (0.5 s). That is a flicker candidate for review. I did not diagnose it and did not confirm the mechanism. Earlier L19 (round 6) was on the Pantry/Rice seam and is not comparable.
- M18 base run2 retry (after force-stop and cold relaunch): FAIL, recorded as is. Base 5464, head-seeded data (seed exit 0 this time; logs `m18r8_seed_head.log`, `m18r8_run.log`).
  - Base warm-up discarded; run1 90 frames, p50 21.94, p90 53.58, p99 71.22, max 71.22 ms, 63.3% over 16.7 ms; run2 7 frames (p99 259.5 ms, NOT A VALID SAMPLE). Same failure as the 3 earlier base run2 attempts (round 7) and now 4 of 4.
  - Two earlier round-8 attempts are invalid and excluded: attempt 1 (seed failed "not on Lists screen" after a cold relaunch, base ran on stale data); attempt 2 (device had dozed to the always-on lock screen because screen timeout was 30 s; seed failed again). The fix was screen timeout 1800000 for the run, wake, and a cold launch checked for Lists before seeding.
  - No head run was taken in this round; the head comparison rests on round 7 numbers.
- Device: head 5490 reinstalled (`install -r`, versionCode 5490 confirmed). Heads-up 1, screen timeout 30000, night mode no, font 1.0, screenrecord stopped, lock `/tmp/jandal-s21.lock` removed.
- Not run this pass: L22, L25; M7 (S23U owned by agent 3a86e90, see S23U pass).

## S23U pass (M7, owner case, C11, C12, M10 at 60 Hz, 120 Hz head runs; S23U `192.168.31.248:5555`, SM-S918B, head 5490, build 5464 for the main controls)

Device lock `/tmp/jandal-s23u.lock` (owner `lokhor-2397-s23u`). Battery 44–46%, 34 °C. Refresh set to 60 or 120 Hz only for the framestats runs, then deleted (both `null` again).

- Owner case: Alpha dragged into Pantry (expanded, 10 children) with chip "Into Pantry, after Quinoa" before release. DB proof: `list_items.parentItemId` of Alpha = `itemId` of Pantry (`a6287650-…`). UI order after release: Quinoa, then Alpha at the end of Pantry. Note: a plain SQL sort on `orderKey` puts Alpha mid-list; that query is not the app's comparator, so it is not used as placement evidence. `owner_s23u_after.png`, `owner_s23u_tail.png`, `owner_s23u_alpha_into_pantry.mp4`.
- C11 on a 3-row list (`zz-short`, created on this device, rows Alpha, Bravo, Charlie): Charlie dropped with chip "Into Alpha" (the first-row target, the H5 case). Charlie is Alpha's child after release (indent x 384). `C11_s23u_after.png`, `C11_3row_s23u.mp4`.
- C12 unscrolled group lift (Pantry, 10 children): Alpha and Charlie bounds unchanged at lift, hold and release; only "Move to end of list" appears. Kiwi is hidden during the lift (group collapsed). `C12_group_lift2.mp4`. A hold with no movement never lifted the group (touch slop); that run was discarded.
- C12 scrolled control, same state, same script (`c12_scrolled.py`, scroll 100 px, lift Pantry): row above (Charlie) top 487 → 541 at lift on head 5490 and on 5464. Released Charlie top 541 on both. The earlier head-only figures (Alpha 487→516, Charlie 699→753 on a different list state) were not reproduced on main; the state had changed in between. Conclusion: the shift is not PR-specific. `C12s_head5490.mp4`, `C12s_main5464.mp4`.
- M10 at 60 Hz (120 frames per run, warm-up discarded, `gfxinfo framestats`, vsync deltas 16.6–16.7 ms confirmed):

| Build | Run | p50 ms | p90 ms | p99 ms | max ms | frames over 16.7 ms |
|---|---|---|---|---|---|---|
| 5464 | 1 | 10.17 | 20.58 | 66.25 | 73.81 | 10.8% |
| 5464 | 2 | 10.07 | 25.27 | 64.68 | 66.54 | 10.8% |
| head 5490 | 1 | 8.88 | 35.35 | 47.88 | 51.03 | 28.3% |
| head 5490 | 2 | 8.60 | 31.93 | 42.88 | 46.68 | 33.3% |

  Trade-off, not a clear win: head has lower p99 and max, but a higher p90 and a higher share of over-budget frames. Decide against the M10 criterion.
- 120 Hz head runs, head 5490 (one warm-up discarded, 120 frames per run; budget 8.33 ms): run1 p50 6.58 / p90 15.70 / p99 37.58 / max 43.55 ms, 34.2% over 8.33 ms; run2 p50 6.59 / p90 15.40 / p99 35.28 / max 41.03 ms, 32.5% over 8.33 ms. No 120 Hz 5464 baseline in this pass; the 120 Hz figures in the PR body are from earlier passes.
- Not run in this pass: L22, L25, a 120 Hz 5464 baseline. The scrolled C12 control is on the current list state only (see above).
- Device settings left: `stay_on_while_plugged_in` unchanged (set earlier; the A/B run needs the screen on). Refresh settings unset. Raw framestats, mp4s and PNGs are in `s23u/`.
