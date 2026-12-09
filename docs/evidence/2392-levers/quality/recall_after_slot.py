#!/usr/bin/env python3
"""Typed recall probes, run only after the chat's pending slot question is closed.

Usage: JANDAL_CONFIG=cfgC recall_after_slot.py <serial> <label>

1. Answer the pending slot question ("Morning.") and let that turn finish.
2. Send one plain turn and require a real model answer (DB reply, no slot re-ask).
3. Run recall-1/4/8 typed (deep_run.run_recall, heat gate on every turn).
The plain turn must be a real answer, otherwise the script stops before recall.
"""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import deep_run as d  # noqa: E402
import tool_run as t  # noqa: E402
import run_turns as r  # noqa: E402

PLAIN = "What is two plus two? Answer with the number only."


def main():
    serial, label = sys.argv[1], sys.argv[2]
    d.TURN = r.typed_turn
    out_dir = os.path.join(d.HERE, label, "deep-typed")
    os.makedirs(out_dir, exist_ok=True)
    state = {"gen_s": 0}
    slot = r.typed_turn(serial, label, {"id": "recall-slot", "prompt": "Morning.", "timeout_s": 420},
                        out_dir=out_dir, wipe=False)
    if "error" in slot:
        raise SystemExit(f"STOP slot: {slot['error']}")
    t.gate(serial, state)
    plain = r.typed_turn(serial, label, {"id": "recall-plain", "prompt": PLAIN, "timeout_s": 420},
                         out_dir=out_dir, wipe=False)
    if "error" in plain:
        raise SystemExit(f"STOP plain: {plain['error']}")
    reply = plain.get("reply") or ""
    if plain.get("reply_source") != "db" and plain.get("reply_source") != "bubble":
        raise SystemExit(f"STOP plain: reply source {plain.get('reply_source')!r}")
    if "4" not in reply or "Morning or evening" in reply or "Sorry, I didn't catch" in reply:
        raise SystemExit(f"STOP plain: not a real answer: {reply[:120]!r}")
    print("plain ok:", reply[:80].replace("\n", " "), flush=True)
    d.run_recall(serial, label, out_dir, state, None, time.time())
    print("done recall", label, flush=True)


if __name__ == "__main__":
    main()
