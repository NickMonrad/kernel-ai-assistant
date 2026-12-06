# #2392 A vs B progress log (S23U)

Status at pause (owner paused the device for the #2397 S23U drag check):

- Battery: 43% (charging on USB), temperature 36.8 °C at pause.
- Lock `/tmp/jandal-s23u.lock` released after this note.
- cfgA, tool prompts early: 15 of 27 entries done (`s23u-A-e4b-fp32-4000/early/tool_results.json`). Config verified on every Gemma turn: `app_context_window=4000`. No calendar denials recorded so far.
- Runner fix: `tool_run.py` `config_lines()` now returns its dict (before it returned None).
- Deep harness written, not yet run: `deep_run.py` (one long conversation past 2,048 tokens and the 75% reset, then all 27 prompts). Usage: `JANDAL_CONFIG=cfgA deep_run.py <serial> s23u-A-e4b-fp32-4000 <prefill_turns>`.

Next step on resume: `JANDAL_CONFIG=cfgA python3 tool_run.py 192.168.31.248:5555 s23u-A-e4b-fp32-4000 --mode early --chunk-min 20` (the runner skips finished entries; `w01` is done, so it resumes at the next unfinished entry), then the cfgB early run, then deep A and deep B, memory, kill survival, numbers, quality, speed, blind pairs, cleanup.

Battery gate: generation only at ≥50%. The gate is the same in the runner.
