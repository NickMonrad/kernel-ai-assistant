# Test-created items to remove from the S23U (cfgA, deep tool run)

Each row: what was created, which prompt, and the record that shows it. Delete on the device only; verify afterward.

| # | Prompt | Created | Record |
|---|---|---|---|
| 1 | t01 | Timer, 15 min (run_intent, "fifteen minutes") | s23u-A-e4b-fp32-4000/deep-typed/deep-t01-t1.json |
| 2 | r01 | Note "plumber", dripping tap, Thursday 14:30 (create_note) | deep-typed/deep-r01-t1.json |
| 3 | r02 | Memory entry: Ngaio's birthday, 12 March (save_memory). Owner asked for this entry on the list. | deep-typed/deep-r02-t1.json |

Open: t02–t04 replied "generation was cancelled"; t02 may have set an alarm, t03 may have cancelled the timer from t01, t04 may have turned off the 6 am alarm. Check the device before deleting or restoring anything.

Earlier items (B v3 list probe, save_memory) are in memory-cleanup/NOTE.md.

## B (cfgB, E2B 8000) items, from records (checked 2026-12-08)

Each row is a SUCCESS event in the record's event lines. Device check required before deleting.

| # | Prompt | Created (event) | Record |
|---|---|---|---|
| B1 | deep t01 | Timer 15 min, set_timer SUCCESS 1796697004722 (first attempt FAILURE 1796696985343) | s23u-B-e2b-fp32-8000/deep-typed/deep-t01-t1.json |
| B2 | deep t02 | Alarm 6:45 (quarter to seven), set_alarm SUCCESS 1796697080151 | deep-typed/deep-t02-t1.json |
| B3 | deep t03 | cancel_timer SUCCESS 1796703171615: cancels a timer; removes B1 or another timer. Not a create. | deep-typed/deep-t03-t1.json |
| B4 | deep r01 | Note "plumber" (create_note SUCCESS 1796703232218) | deep-typed/deep-r01-t1.json |
| B5 | deep r02 | Memory entry: Ngaio's birthday, 12 March (save_memory SUCCESS 1796703299493) | deep-typed/deep-r02-t1.json |
| B6 | deep l04 | add_to_list SUCCESS 1796703643368. Item text not in the record; prompt l04 is the Waikato packing list. Verify on device. | deep-typed/deep-l04-t1.json |
| B7 | deep s01 (tool phase, turn 2) | Two set_timer SUCCESS 1796704323069 and 1796704330517: two timers, 8 min. | deep-typed/deep-s01-t2.json |
| B8 | multi s01 turn 1 | set_timer SUCCESS 1796705882329 (first attempt FAILURE 1796705861093). Timer length not in the record. | multi-typed/s01-t1.json |
| B9 | multi s01 turn 2 | set_timer SUCCESS 1796705910042: 8 min (reply "set for eight minutes"). | multi-typed/s01-t2.json |
| B10 | multi s02 turn 1 | add_to_list SUCCESS 1796705989786. Reply reads "default_list … Please tell me what you would like to add": may be a read, not a write. Verify on device. | multi-typed/s02-t1.json |
| B11 | multi s02 turn 2 | add_to_list SUCCESS 1796706030799: "Eggs" on the groceries list (prompt text). Verify on device. | multi-typed/s02-t2.json |
| B12 | deep n01 | UNCONFIRMED. Event send_email SUCCESS 1796704193245 (route SLOT_FILL), but the reply asks for the subject and the record has no ACTION_SENDTO, mailto: or compose evidence. Cannot confirm a compose screen opened or that nothing was sent. Check the device compose history and the record before deleting anything. | deep-typed/deep-n01-t1.json |

Not created (no SUCCESS event): w01 (weather SUCCESS only; reply text mentions calendar, the record is weather), m01, m02, x01, s03 (both configs), r03 (search_memory read), u02/w02 (read-only tools).
