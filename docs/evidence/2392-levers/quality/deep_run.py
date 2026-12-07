"""Deep tool-calling run for #2392 A vs B: one long conversation, then the tool prompts.

Usage: JANDAL_CONFIG=cfgA|cfgB deep_run.py <serial> <label> <prefill_turns> [--chunk-min N]

One fresh conversation (restored snapshot), `prefill_turns` typed summary requests of invented
notes (~350 tokens each) to push the chat history past 2,048 tokens and past the 75% proactive
reset (A: 3,000 of 4,000; B: 6,000 of 8,000), then every prompt in tool_prompts.json in the same
conversation. Results go to <label>/deep/tool_results.json; prefill turns to <label>/deep/prefill.json.
Battery/heat gates are the same as tool_run.py.
"""

import json, os, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import quality_run as q  # noqa: E402
import tool_run as t  # noqa: E402

TOPICS = [
    "bakery opening plan for the Harbour Road shop",
    "garden layout for the back courtyard with raised beds",
    "trip notes for a long weekend in the Kaikoura hills",
    "budget review for the shared household account",
    "reading list for a winter course on river ecology",
    "repair log for an old bicycle and two spare wheels",
    "rota draft for a volunteer library on Mill Street",
    "menu test notes for a vegetarian harvest dinner",
    "maintenance schedule for a small rented cottage",
    "project plan for a community noticeboard redesign",
    "training log for a ten kilometre walking goal",
    "seed-saving notes for heirloom beans and squash",
    "workshop safety checklist for a woodwork room",
    "photography notes from a dawn walk along the estuary",
    "event checklist for a neighbours' street picnic",
    "study plan for an introductory course in statistics",
]


def prefill_text(i):
    topic = TOPICS[i % len(TOPICS)]
    body = (f"Summarise these working notes on the {topic} (session {i + 1}). The working group met on a Tuesday evening in a room with "
            "two long tables and a whiteboard. We agreed the first milestone is due in five weeks, "
            "that Maro owns the supplier list, that Ilse checks the costs against last quarter, and "
            "that nobody starts ordering stock until the draft is signed. Open questions: whether the "
            "delivery window moves to mornings, whether two volunteers can cover Saturdays, and how "
            "often the group reviews progress. Risks: a late permit, a supplier that changes prices "
            "with little notice, and a shortage of storage space in the back room. Each risk has an "
            "owner and a date to check again. Please give me a short summary in three bullet points "
            "of the decisions, the owners, and the open questions.")
    return body


def main():
    serial, label, n_prefill = sys.argv[1], sys.argv[2], int(sys.argv[3])
    chunk_s = int(sys.argv[sys.argv.index("--chunk-min") + 1]) * 60 if "--chunk-min" in sys.argv else None
    out_dir = os.path.join(HERE, label, "deep")
    os.makedirs(out_dir, exist_ok=True)
    state = {"gen_s": 0}
    chunk_t0 = time.time()
    # House rule (owner, 2026-12-07): start a chunk at >=40%, stop below 25%; record start level.
    start_level, _, start_temp, _ = t.battery(serial)
    if start_level < 40:
        print(f"waiting for 40%: battery {start_level}% at chunk start", flush=True)
        return
    chunks_path = os.path.join(out_dir, "chunks.json")
    chunks = json.load(open(chunks_path))["chunks"] if os.path.exists(chunks_path) else []
    chunks.append({"label": label, "mode": "deep", "started": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                   "battery_start_pct": start_level, "temp_start_c": start_temp})
    with open(chunks_path, "w") as f:
        json.dump({"chunks": chunks}, f, indent=2)
    prefill_path = os.path.join(out_dir, "prefill.json")
    prefill = json.load(open(prefill_path))["turns"] if os.path.exists(prefill_path) else []
    # Fresh conversation only once; resume keeps the same chat (no wipe on resume).
    fresh = not prefill
    for i in range(len(prefill), n_prefill):
        if chunk_s and time.time() - chunk_t0 >= chunk_s:
            print("chunk limit reached; resume with the same command", flush=True)
            return
        level, temp = t.gate(serial, state)
        rec = r.run_turn(serial, label, {"id": f"prefill-{i + 1}", "prompt": prefill_text(i),
                                         "timeout_s": 420}, out_dir=out_dir, wipe=(fresh and i == 0))
        if "error" in rec:
            raise SystemExit(f"STOP at prefill-{i + 1}: {rec['error']}")
        lines = t.logcat_kernel(serial)
        state["gen_s"] += rec.get("wall_s") or 0
        prefill.append({"turn": i + 1, "wall_s": rec.get("wall_s"), "reply": rec.get("reply"),
                        "battery_level": level, "temp_c": temp, "config": t.config_lines(lines, [])})
        with open(prefill_path, "w") as f:
            json.dump({"label": label, "turns": prefill}, f, indent=2, ensure_ascii=False)
        print(json.dumps({"prefill": i + 1, "wall_s": rec.get("wall_s")}), flush=True)

    prompts = json.load(open(t.PROMPTS))["prompts"]
    out_path = os.path.join(out_dir, "tool_results.json")
    results = json.load(open(out_path))["results"] if os.path.exists(out_path) else []
    done = {e["id"] for e in results}
    for entry in prompts:
        if entry["id"] in done:
            continue
        if chunk_s and time.time() - chunk_t0 >= chunk_s:
            print("chunk limit reached; resume with the same command", flush=True)
            break
        turns_out = []
        for i, turn in enumerate(entry["turns"]):
            level, temp = t.gate(serial, state)
            denied = t.deny_calendar_dialog(serial)
            rec = r.run_turn(serial, label, {"id": f"deep-{entry['id']}-t{i + 1}", "prompt": turn["text"],
                                             "timeout_s": 420}, out_dir=out_dir, wipe=False)
            if "error" in rec:
                raise SystemExit(f"STOP at {entry['id']}-t{i + 1}: {rec['error']} (not recorded)")
            denied = denied or t.deny_calendar_dialog(serial)
            lines = t.logcat_kernel(serial)
            events = q.parse_events(rec.get("events", []))
            route, _ = q.classify(events)
            calls = t.gemma_calls(lines)
            wall = rec.get("wall_s") or 0
            state["gen_s"] += wall
            turns_out.append({
                "turn": i + 1, "prompt": turn["text"], "expect": turn.get("expect"),
                "reply": rec.get("reply"), "generation_stopped": rec.get("generation_stopped"),
                "wall_s": wall, "route": route, "gemma_tool_calls": calls,
                "permission_denied": denied,
                "execution_note": "execution blocked: permission denied" if denied else None,
                "config": t.config_lines(lines, events), "battery_level": level, "temp_c": temp,
                "benchmark": q.benchmark(rec.get("logcat", [])),
                "reset_events": [e["raw"] for e in events if "reset" in e["raw"].lower()],
            })
            print(json.dumps({"entry": entry["id"], "turn": i + 1, "route": route,
                              "calls": [c["skill"] for c in calls], "wall_s": wall}), flush=True)
        results.append({"id": entry["id"], "category": entry["category"], "turns": turns_out})
        with open(out_path, "w") as f:
            json.dump({"label": label, "mode": "deep", "serial": serial, "prefill_turns": len(prefill),
                       "results": results}, f, indent=2, ensure_ascii=False)
    print("done", label, "deep", flush=True)


if __name__ == "__main__":
    main()
