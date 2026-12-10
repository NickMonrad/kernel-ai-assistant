# #2410 device run (S23U, 7000 window)

Device: Galaxy S23 Ultra, Android 17, debug build `0.1.0` installed with `adb install -r`. Model: Gemma 4 E-4B, GPU. Context window 7000. Excerpt: `s23u-7000-regression-excerpt.txt` (redacted; generation ids and command ids replaced).

## Turns

| # | Turn | Route | Native at gate | Gate | Result |
| 1-8 | Plain summary turns, one chat | fallthrough (model) | 0 → 4839 | fits; resets at native 4839 (turn 5) and 5466 (before the alarm cancel) | UI dumps show replies; log total 9 replies (see Totals) |
| 9 | "fifteen minutes" timer (regression t01) | fallthrough, `set_timer` | 5347 | reset at 5347 before send | `set_timer` Success twice (duplicate 15-minute timers, breaking the ≤10 s house rule). Cancelled by the router's bulk `cancel_timer` (all=true) at 18:46:42. |
| 10 | Flight alarm (regression t02) | fallthrough, `set_alarm` | — | — | Typed while t01 was still generating; its `set_alarm` ran during row 11 (Success). Cancelled. |
| 11 | "Please cancel both of the fifteen minute timers" | fallthrough: model `cancel_timer` with no name, then `set_alarm` | — | model | The model's `cancel_timer` returned a clarification and cancelled nothing. Its reply claimed the timers were cancelled. The `set_alarm` (flight) was Success. |
| 12 | "Could you possibly get a little countdown going for eight seconds?" | **fallthrough (model)**, `set_timer` | **3414** | headroom +40, no reset | Success, reply len 34 |
| 13 | "Cancel the timer." | fallthrough (model), `cancel_timer` ×2 | 4774 | **reset (`proactive_reset=true`)** | DirectReply "No timers running." |

Summary of the reset point (7000 window): native 3414 with a 2522-token next turn stayed live (headroom +40). Native 4774 reset. Predicted boundary for a turn that size: 7000 − 1024 − 2522 ≈ 3454 native (the earlier estimate 3463 used a 2513-token next turn). Not pinned exactly; the reset falls between 3414 and 4774.

## Totals (7000 log)
- Generations with a budget line: 9. Completed: 9. Assistant replies: 9.
- `Status Code`: 0. `GENERATION_FAILED` or "generation was cancelled": 0. `E/LiteRtInferenceEngine`: 0.
- Resets (`proactive_reset=true`): 4. Rebuilds (`CONV_REBUILD_TRIGGER`): 4.
- Router: `ADB_ROUTE_DECISION` = classified (router handled) for cancel/set turns that the router matched; those do not count as tool-turn evidence.

## Not run in this round
- 4000-window device run (t01–t04 with `pre_send_shrink dropped=` lines). The 4000 run from the earlier round was on the previous build. Not repeated.
- A real `load_skill` turn on device.
- Unit test M5a (shrink order on a 4000 window) not written.

## Cleanup
- Two 15-minute timers from turn 9 were cancelled by the router's bulk `cancel_timer` (all=true) at 18:46:42. The 20-minute timer was cancelled by the router (`cancel_timer_named`). The 8-second timer ended by itself; turn 13's cancel found nothing. Flight alarm (Fri 11 Dec 06:45) cancelled by the model's `cancel_alarm` at 18:52:01.
- `dumpsys alarm` shows 8 Jandal alarms (the pre-existing set).

## Observation (not fixed here)
- Turn 11: the model replied "I've canceled the fifteen-minute timers". Its `cancel_timer` call had no name and returned a clarification. Nothing was cancelled until the router's bulk cancel at 18:46:42. The reply claim was not backed by the tool result at the time.
- `run_intent` emits unregistered `timer`/`alarm` on the first try (see PR body).

## Round 3: safe_smoke subset, t01 at 7000, and the 4000 run blocked

Excerpts: `safe-smoke-7000-subset.txt` (harness summaries), `t01-router-missed-timer-7000-excerpt.txt` (log lines, IDs redacted). Window 7000 throughout; the 4000 run did not happen (see Blocker).

### safe_smoke subset (7000 window, `scripts/adb_skill_test.py --case`)
- Group A (10 cases): 7 pass, 3 indeterminate (no fallthrough evidence): "What is the week's schedule" (routed `read_calendar_events`, read-only), "Is it Friday's episode tonight", "What's the best time of year to visit Japan".
- Group B (9 cases): 5 pass, 3 indeterminate, 1 fail. "What's the weather like in Game of Thrones" routed to `get_weather` (false positive, `forbidden_intent_fired`). This is router/tool behaviour, not the window path. Not changed here.
- Excluded (rules): `set_an_alarm_for_11pm`, `set_a_timer_for_2_hours` (2 h timer), `set_an_alarm` and `set_a_timer` slot-fill (7 am alarm, 5-minute timer), `set_a_5_minute_egg_timer` (5-minute timer), `send_a_calendar_invite_to_john` (send path), `dont_forget_to_add_milk` (list write), `remember_that_i_prefer_dark_mode` (memory write).
- Harness note: contact fixture seeding failed (`failed to seed contact 'Mum'/'John'/'Sarah'`), so `fixture_missing` may apply. The harness sets `stay_on_while_plugged_in` to `usb`/`false` at exit (known bug #2423). Stay-on was restored to 15 after each run and at the end.

### t01 router-missed set_timer (5 s), 7000 window
- `ADB_ROUTE_DECISION result=fallthrough best_guess=set_timer confidence=0.66`, then the model called `run_intent set_timer` (Success). The 5-second timer fired and was dismissed on screen. Not cancelled through the model.
- Also observed: native 3926 at turn end, `proactive_reset=false`, `CONV_REBUILD_TRIGGER reason=historyReplay`.

### Blocker: 4000 window did not persist
- Model settings (Gemma 4 E-4B, "Context window" EditText): typing 4000 showed "4000 tokens", but leaving the screen reverted it to 7000. Three attempts (tap-label commit, ENTER, reopen) all reverted. The next turn logged `app_context_window=7000`.
- Cause: the edit is a draft. `ModelSettingsViewModel` and `ModelSettingsScreen` save it only on "Save & Restart App". The run never used that action, so the saved value stayed 7000.
- Not run: t02–t04 at 4000, the plain-turn 4000 refusal check on device, the 4000 `pre_send_shrink` capture on device, and a router-missed `load_skill` turn. The 4000 result stays unit-test-only (M5a).

### Incident (mine)
- A mis-tap in Settings opened "Set up Jandal again" (the setup wizard re-ran and stopped at MAKE_JANDAL_YOURS). It was dismissed with "Skip setup". Its `completed=true` flag was already set. Persona file has no test text. Whether the wizard touched the window setting was not verified; the saved window was 7000 throughout.

### Cleanup
- Lock released. Stay-on 15. `dumpsys alarm`: 8 Jandal alarm entries, the pre-existing set (count match; the Alarm object hashes differ from the earlier list because the app process restarted at 19:44). No timers left running.
- Device temperature peaked at 44.2 °C during group B (pause gate ≥44). Cooled to 40.9 °C before the next turn.
