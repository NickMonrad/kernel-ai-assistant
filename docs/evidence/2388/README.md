# #2388 device evidence (round 6)

- Head under test: `b69f6ad31` (`origin/main` merged in, which brings schema 61). APK: CI `pr-2388` asset from run 47613420241, versionCode 5448, sha256 `eae53f1a4a47633e9ebbd6fab8ab4d088551aa056d46dd7c5f2694296d8a939a`, installed with `adb install -r`.
- Device: Samsung SM-S918B (S23 Ultra), serial `RFCW11265XH`. Night mode on (`cmd uimode night` = yes). Stay-on and screen timeout were not changed.
- Package: `ai.jandal.assistant.debug`. Launch after install: no crash, no migration error, data kept (no clear).
- List: disposable `Zz-1622-r5` (kept from earlier rounds, not deleted). Structure at start, top to bottom: T5..T1 (plain), F1, F2, F3 (plain), `ParM` (M1, M2), F4, `Solo` (single row), `ParL` (L1, L2, last parent).
- Screenshots are cropped to the list screen. No personal chats or account data.
- Round-4 results (a, b, c, h) were not re-run on this build; see git history for `docs/evidence/2388` at `1a2e351f39`.

## Results

| Check | Result | Evidence |
|---|---|---|
| d. Jiggle while held | PARTIAL | 8px drift held 3 s on T4's handle; order unchanged. This was not a back-and-forth jiggle and no per-frame diff was made. |
| e1. Single row released on the last parent's ROW (`ParL`) | NO MOVE | `Solo` lifted, the "Move to end of list" zone appeared mid-drag, and `Solo` settled back above `ParL`. Order unchanged. `e_row_contact.png` (frames, 4 fps). **Open.** |
| e2. Single row released over the last parent's CHILD (L1) | PASS | `Solo` nested under `ParL` before L1 (indent matches L1). Parent and children highlighted green during hover; settled with "Updated today". `e_child_contact.png`. |
| f. Single row dragged into the end zone | FAIL in this run | `F4` released near the bottom; autoscroll moved the list and the drop resolved inside `ParL` (F4 now a child, between Solo and L2). The end zone was shown during the drag but was not reached at release. `f_contact.png`. **Open.** |
| g. Single row dragged to the top (index 0) | NOT ACHIEVED | Attempt 1 (drag 1250px up): no move. Attempt 2 (drag 1490px up, 1.2 s hold): `F2` nested under `T5` (the first plain row), not above it. The group-first variant was not run. `g_top_contact.png`, `g2_top_contact.png`. **Open.** |
| Dark-mode end zone | PASS (screenshot) | `r6_dark_endzone_drag.png`: "Move to end of list" on the dark surface during a held drag, with the child-insert hint. `r6_dark_endzone.png` is the list at rest for reference. |

Round-6 tests on the code: `ListHierarchyInteractionTest` 59 tests, 0 failures (see PR body). The fix in this head restores the `15d6c47a2a` single-row rule (no `nestedUnder` block).

## Observations

- During drags the "Move to end of list" hint shows while the pointer is over the list, even when the drop lands elsewhere (seen in f). Not fixed here.
- Autoscroll during a drag can move the list under the finger. The check f drop lost the end zone this way. Scroll speed is tracked in #2394.
- Single-row flicker against its own gaps on `main` is tracked in #2394.
- The `pr-2388` release body still names commit `fe968e0`; the asset itself was updated by this run's publish step (asset timestamp 05:41Z). The body is stale, not the APK.
