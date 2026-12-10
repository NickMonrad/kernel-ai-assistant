"""Multi-turn typed reruns of s01-s03 (#2392), replacing the earlier harness-path runs.

Usage: multi_typed_run.py <serial> <cfgA|cfgB> <label>

Each s-entry gets a clean start: deploy.sh pushes the config's snapshot and relaunches the app, then
turn 1 and turn 2 are typed into the same chat (history kept, unlike the chat_input harness path).
Results: <label>/multi-typed/<id>-t<n>.json (+ .ui.xml), summary in <label>/multi-typed/results.json.
Stops (SystemExit) on battery < 25 %; pauses are handled by tool_run.gate (42 C, 20 min generation).
"""
import json, os, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import quality_run as q  # noqa: E402
import tool_run as t  # noqa: E402

ENTRIES = ("s01", "s02", "s03")


def main():
    serial, cfg, label = sys.argv[1], sys.argv[2], sys.argv[3]
    out_dir = os.path.join(HERE, label, "multi-typed")
    os.makedirs(out_dir, exist_ok=True)
    prompts = {e["id"]: e for e in json.load(open(os.path.join(HERE, "tool_prompts.json")))["prompts"]}
    results = []
    for eid in ENTRIES:
        subprocess.run(["/tmp/cfg/deploy.sh", cfg], check=True, capture_output=True, text=True)
        state = {"gen_s": 0}
        turns_out = []
        for i, turn in enumerate(prompts[eid]["turns"]):
            level, temp = t.gate(serial, state)
            text = turn["text"].replace("\n", " ")
            rec = r.typed_turn(serial, label, {"id": f"{eid}-t{i + 1}", "prompt": text, "timeout_s": 420},
                               out_dir=out_dir, wipe=(i == 0))
            if "error" in rec:
                raise SystemExit(f"STOP at {eid}-t{i + 1}: {rec['error']}")
            state["gen_s"] += rec.get("wall_s") or 0
            events = q.parse_events(rec.get("events", []))
            route, tools = q.classify(events)
            turns_out.append({"turn": i + 1, "prompt": text, "reply": rec.get("reply"),
                              "generation_stopped": rec.get("generation_stopped"), "wall_s": rec.get("wall_s"),
                              "route": route, "tool_calls": tools,
                              "benchmark": q.benchmark(rec.get("logcat", [])),
                              "battery_level": level, "temp_c": temp})
            print(json.dumps({"entry": eid, "turn": i + 1, "route": route,
                              "tools": [x["name"] for x in tools], "wall_s": rec.get("wall_s")}), flush=True)
        results.append({"id": eid, "turns": turns_out})
        with open(os.path.join(out_dir, "results.json"), "w") as f:
            json.dump({"label": label, "serial": serial, "config": cfg, "results": results},
                      f, indent=2, ensure_ascii=False)
    print(f"done {label} multi-typed", flush=True)


if __name__ == "__main__":
    main()
