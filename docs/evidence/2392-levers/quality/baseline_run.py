#!/usr/bin/env python3
"""Fresh-chat baseline for #2392: one turn in a new conversation (restore config, wipe chat).

Records the budget line of that turn. Its prior_fixed is the no-history baseline:
system prompt + tools, nothing else. Used for the history fill of A and B.

usage: JANDAL_CONFIG=cfgA python3 baseline_run.py <serial> <label>
"""
import json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import deep_run as d  # noqa: E402

PROMPT = "In one short line, what can you help me with?"


def main():
    serial, label = sys.argv[1], sys.argv[2]
    out_dir = os.path.join(HERE, label, "deep")
    rec = r.run_turn(serial, label, {"id": "baseline", "prompt": PROMPT, "timeout_s": 240},
                     out_dir=out_dir, wipe=True)
    if "error" in rec:
        raise SystemExit(f"baseline failed: {rec['error']}")
    budget = d.budget_numbers(rec.get("logcat", []))
    summary = {"prompt": PROMPT, "reply": rec.get("reply"), "reply_source": rec.get("reply_source"),
               "generation_stopped": rec.get("generation_stopped"), "wall_s": rec.get("wall_s"),
               "budget": budget, "battery_level": rec.get("battery_level")}
    with open(os.path.join(out_dir, "baseline.json"), "w") as f:
        json.dump(summary, f, indent=2, ensure_ascii=False)
    print(json.dumps({"reply": (rec.get("reply") or "")[:120], "budget": (budget.get("budget") or None)}), flush=True)


if __name__ == "__main__":
    main()
