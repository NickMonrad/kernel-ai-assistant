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
