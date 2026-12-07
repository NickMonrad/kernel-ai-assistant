# Test-created items to remove from the S23U (cfgA, deep tool run)

Each row: what was created, which prompt, and the record that shows it. Delete on the device only; verify afterward.

| # | Prompt | Created | Record |
|---|---|---|---|
| 1 | t01 | Timer, 15 min (run_intent, "fifteen minutes") | s23u-A-e4b-fp32-4000/deep-typed/deep-t01-t1.json |
| 2 | r01 | Note "plumber", dripping tap, Thursday 14:30 (create_note) | deep-typed/deep-r01-t1.json |
| 3 | r02 | Memory entry: Ngaio's birthday, 12 March (save_memory). Owner asked for this entry on the list. | deep-typed/deep-r02-t1.json |

Open: t02–t04 replied "generation was cancelled"; t02 may have set an alarm, t03 may have cancelled the timer from t01, t04 may have turned off the 6 am alarm. Check the device before deleting or restoring anything.

Earlier items (B v3 list probe, save_memory) are in memory-cleanup/NOTE.md.
