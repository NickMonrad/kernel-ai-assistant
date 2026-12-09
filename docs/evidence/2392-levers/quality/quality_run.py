#!/usr/bin/env python3
"""Response-quality driver for #2392 (memory-lever work). Raw capture only; scoring is in quality_score.py.

usage: quality_run.py <serial> <label> [--only id,id,...]
Writes docs/evidence/2392-levers/quality/<label>/<entry>-t<n>.json (+ .ui.xml) and
docs/evidence/2392-levers/quality/<label>/results.json.

Each entry is one fresh conversation: app data restored from the config snapshot before turn 1 (run_turn wipe=True: force-stop + restore_config). Turns 2..n of a
multi-turn entry run without wiping, in the same conversation.
Captured per turn: reply, generation-stopped flag, wall time, JandalEvents lines, logcat
(engine path, LiteRT benchmark: prefill tokens, TTFT, decode), route, tool calls.
Route: LLM if a generation START event exists; FAST if a non-LLM intent route fired with no
generation; NONE otherwise. Tool calls: intent/skill events with route=LLM_TOOL.
Taps and input only after the focus check in run_turns.run_turn (ensure_focus).
"""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPTS = os.path.join(HERE, "..", "scripts")
sys.path.insert(0, SCRIPTS)
import lever_run  # noqa: E402,F401  (also installs the 300 s logcat override)
import run_turns as r  # noqa: E402

PROMPTS = os.path.join(HERE, "prompts.json")
LLM_ROUTE_FIELD = "LLM_TOOL"
FAST_ROUTES = {"QUICK_REGEX", "QUICK_CLASSIFIER", "SLOT_FILL", "CONFIRMATION", "RECOVERY", "ACTION_UI"}


def parse_events(lines):
    out = []
    for line in lines:
        parts = line.split("|")
        if len(parts) < 3:
            continue
        fields = {}
        for p in parts[3:]:
            if "=" in p:
                k, v = p.split("=", 1)
                fields[k] = v
        out.append({"category": parts[1], "name": parts[2], "fields": fields, "raw": line})
    return out


def classify(events):
    gen_start = any(e["category"] == "generation" and e["fields"].get("stage", "").upper() == "START"
                    for e in events)
    fast = any(e["category"] == "intent" and e["fields"].get("route", "") in FAST_ROUTES for e in events)
    if gen_start:
        route = "LLM"
    elif fast:
        route = "FAST"
    else:
        route = "NONE"
    tools = []
    for e in events:
        if e["category"] in ("intent", "skill") and e["fields"].get("route") == LLM_ROUTE_FIELD:
            tools.append({"category": e["category"], "name": e["name"],
                          "success": e["fields"].get("success"), "outcome": e["fields"].get("outcome")})
    return route, tools


def benchmark(logcat_lines):
    b = {"prefill_tokens": None, "ttft_s": None, "decode_tokens": None, "engine_path": None}
    for l in logcat_lines:
        m = re.search(r"prefill=(\d+) tokens", l)
        if m:
            b["prefill_tokens"] = int(m.group(1))
            t = re.search(r"TTFT=([\d.]+)s", l)
            b["ttft_s"] = float(t.group(1)) if t else None
            d = re.search(r"decode=(\d+) tokens", l)
            b["decode_tokens"] = int(d.group(1)) if d else None
        if "Engine path:" in l:
            b["engine_path"] = l.split("Engine path:", 1)[1].strip()
    return b


def wake_if_dozing(serial):
    if "Dozing" in r.shell(serial, "dumpsys power | grep -m1 mWakefulness"):
        r.shell(serial, "input keyevent KEYCODE_WAKEUP")
        r.shell(serial, "wm dismiss-keyguard")


def main():
    from tool_run import gate  # lazy: tool_run imports this module (battery 25% stop, 42 C pause, 10 min pause after 20 min generation)
    serial, label = sys.argv[1], sys.argv[2]
    only = None
    if "--only" in sys.argv:
        only = set(sys.argv[sys.argv.index("--only") + 1].split(","))
    prompts = json.load(open(PROMPTS))
    para = prompts["paragraph_f1"]
    out_dir = os.path.join(HERE, label)
    os.makedirs(out_dir, exist_ok=True)
    results = []
    state = {"gen_s": 0}
    for entry in prompts["prompts"]:
        if only and entry["id"] not in only:
            continue
        turns_out = []
        for i, turn in enumerate(entry["turns"]):
            gate(serial, state)
            wake_if_dozing(serial)
            text = turn["text"].replace("{{paragraph_f1}}", para).replace("\n", " ")
            rec = r.run_turn(serial, label, {"id": f"{entry['id']}-t{i + 1}", "prompt": text, "timeout_s": 420},
                             out_dir=out_dir, wipe=(i == 0))
            state["gen_s"] += rec.get("wall_s", 0)
            if "error" in rec:
                turns_out.append({"turn": i + 1, "error": rec["error"]})
                break
            events = parse_events(rec.get("events", []))
            route, tools = classify(events)
            turns_out.append({
                "turn": i + 1,
                "prompt": text,
                "reply": rec.get("reply"),
                "generation_stopped": rec.get("generation_stopped"),
                "wall_s": rec.get("wall_s"),
                "route": route,
                "tool_calls": tools,
                "benchmark": benchmark(rec.get("logcat", [])),
                "check": turn["check"],
            })
            print(json.dumps({"entry": entry["id"], "turn": i + 1, "route": route,
                              "tools": [t["name"] for t in tools], "wall_s": rec.get("wall_s")}), flush=True)
        results.append({"id": entry["id"], "category": entry["category"], "turns": turns_out})
        with open(os.path.join(out_dir, "results.json"), "w") as f:
            json.dump({"label": label, "serial": serial, "results": results}, f, indent=2, ensure_ascii=False)
    print("done", label, flush=True)


if __name__ == "__main__":
    main()
