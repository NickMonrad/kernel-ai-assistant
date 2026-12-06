# S23U config B (E-2B FP32, context 8000): tool set, early, PARTIAL

Stopped. Owner battery rule: level 29% and discharging at stop. App process died; a calendar permission dialog (Allow / Don't allow) was then on screen. Not tapped: focus was not Jandal. Owner decision needed.

Valid turns (Gemma-reached, route LLM): t01, t02, t03, t04, r02, r03, l02, l03, l04, c03 (10 of 27 prompts); plus 4 router-taken valid (r01, l01, c01, c02). Router took r01, l01, c01, c02 (FAST/NONE). 12 prompts invalid (w01, w02, u01, u02, u03, m01, m02, x01, n01, n02, s01, s02; see invalid_app_dead.json).

Every tool call logged so far: see tool_results.json. Schema gaps seen (args/intents Gemma used that do not match the catalogue):
- set_timer: duration_minutes sent (app needs duration_seconds). Repaired by the 2nd call in t01 only.
- intent names not in catalogue: timer_set, set_reminder, alarm_set, alarm, list_manage. Real names: set_timer, add_reminder, set_alarm, remove_from_list/add_to_list.
- remove_important_date: label sent (app expects name).
- add_to_list: items array sent; list_name "Packing Checklist" (not the list the user named).

Config A (E-4B FP32, 4000): not run.
