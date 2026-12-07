"""History probe for #2392 that memory tools cannot serve: a shopping list, then position questions.

Run once per config before the prefill, fresh chat, typed path. Pass = turn 2 names kiwifruit (3rd item)
and turn 3 names milk (last item), with NO route on turns 2 and 3 (plain chat). Routes are recorded on
every turn. Result: <label>/list-probe/probe.json. A failed check is recorded, not retried.

Usage: JANDAL_CONFIG=cfgA|cfgB list_probe.py <serial> <label>
"""
import json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import deep_run as d  # noqa: E402

TURNS = [
    {"id": "list-1", "prompt": "Here is a shopping list: apples, pears, kiwifruit, bread, milk. Reply with OK.",
     "timeout_s": 420},
    {"id": "list-2", "prompt": "Which item came third?", "timeout_s": 420},
    {"id": "list-3", "prompt": "And which came last?", "timeout_s": 420},
]


def main():
    serial, label = sys.argv[1], sys.argv[2]
    out_dir = os.path.join(HERE, label, "list-probe")
    recs = []
    for i, turn in enumerate(TURNS):
        rec = r.typed_turn(serial, label, turn, out_dir=out_dir, wipe=(i == 0))
        if "error" in rec:
            raise SystemExit(f"STOP at {turn['id']}: {rec['error']}")
        entry = {"id": turn["id"], "reply": rec.get("reply"), "reply_kind": r.reply_kind(rec.get("reply")),
                 "generation_stopped": rec.get("generation_stopped"), "routes": d.route_events(rec),
                 "oom": d.budget_numbers(rec.get("logcat", []))["oom"][:1], "events": d.event_lines(rec)}
        recs.append(entry)
        print(json.dumps(entry, ensure_ascii=False), flush=True)
    reply2, reply3 = recs[1]["reply"] or "", recs[2]["reply"] or ""
    names_third = bool(re.search(r"kiwifruit", reply2, re.I))
    names_last = bool(re.search(r"\bmilk\b", reply3, re.I))
    plain = not recs[1]["routes"] and not recs[2]["routes"]
    result = {"label": label, "turn2_kiwifruit": names_third, "turn3_milk": names_last,
              "turns2_3_plain_chat": plain, "pass": names_third and names_last and plain, "turns": recs}
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "probe.json"), "w") as f:
        json.dump(result, f, indent=2, ensure_ascii=False)
    print("list_probe pass:", result["pass"], "kiwifruit:", names_third, "milk:", names_last,
          "plain:", plain, flush=True)


if __name__ == "__main__":
    main()
