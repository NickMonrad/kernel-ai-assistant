---
status: accepted
date: 2026-05-02
decided-by: app-owned backend: #527 (filed 17 Apr 2026), clock direction in #719 (2 May); USE_EXACT_ALARM: owner decision 26 Nov 2026 (#2126, PR #2119)
---

# Alarms and timers run on Jandal's own clock backend, and exact alarms use USE_EXACT_ALARM

Alarms and timers are scheduled by Jandal's own clock repository, scheduler and notification pipeline. They are not
handed to the OEM Clock app. Exact delivery uses `USE_EXACT_ALARM`, which replaces the earlier `SCHEDULE_EXACT_ALARM`
choice (#1794). Without exact-alarm access, delivery is inexact.

Why app-owned: #527 records that alarms had relied on `AlarmClock` intents, which left reliability gaps, mismatched
state and no in-app countdown. The spec says Jandal should not bounce the user into a system clock app that Jandal
cannot track (the alarm and timer ownership note in SPECIFICATION §4).

Why `USE_EXACT_ALARM`: on Android 14+, `SCHEDULE_EXACT_ALARM` is denied by default, so timers fell back to inexact
delivery (PR #2119). The owner's decision on 26 Nov 2026 (#2126) is that timers and alarms must ring at the exact
time the user set. #2126's justification names alarms and timers only. In the code, `USE_EXACT_ALARM` also
schedules list due reminders and important-date reminders, each after the user creates or enables it. That reverses the removal made in
PR #1795.

## Considered options

- **The system Clock app through `AlarmClock` intents** (#257, #262). Replaced, as above.
- **`SCHEDULE_EXACT_ALARM`** (#1794). Denied by default on Android 14+, so timers were inexact.
- **Inexact delivery only.** Kept as the fallback when exact access is not granted (`alarmDeliveryFor`).

## Consequences

- The Play Console `USE_EXACT_ALARM` justification (#2126) must name all four uses: alarms, timers, list due
  reminders and important-date reminders. Keep it in step with
  [`../release-audit/play-permission-declarations.md`](../release-audit/play-permission-declarations.md).
- Some tests still refer to `SCHEDULE_EXACT_ALARM` or the exact-alarm permission flow. They are not in the unit-test
  CI step, and the PR #2119 notes list them as obsolete (`PermissionFlowTest`, `acceptance/boot-restore`,
  `acceptance/timer-cancel`).

## References

#527, #719, #720, #726, #734, #1794, #257, #262, PR #2119, #2126; `docs/research/clock-system-spec.md`;
the alarm and timer ownership note in SPECIFICATION §4.
