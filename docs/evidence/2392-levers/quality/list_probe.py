"""History probe for #2392 that memory tools cannot serve: a shopping list, then position questions.

Run once per config before the prefill, fresh chat, typed path. Pass = turn 2 names kiwifruit (3rd item)
and turn 3 names milk (last item), with NO route on turns 2 and 3 (plain chat). Routes are recorded on
every turn. Result: <label>/list-probe/probe.json. A failed check is recorded, not retried.

Variants: v1 (original, 3 turns, file probe.json), v2 and v3 (added owner 2026-12, 4 turns: turn 4 "Repeat my
list back to me." tests whether the turn-1 text is in context, separate from position reasoning).
Usage: JANDAL_CONFIG=cfgA|cfgB list_probe.py <serial> <label> [v1|v2|v3]
"""
import json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import deep_run as d  # noqa: E402

ITEMS = {
    "v1": "apples, pears, kiwifruit, bread, milk",
    "v2": "red, blue, green, yellow, purple",
    "v3": "Monday, Tuesday, Wednesday, Thursday, Friday",
}
# third and last item of each list (position questions are the same for every variant)
ANSWERS = {"v1": ("kiwifruit", "milk"), "v2": ("green", "purple"), "v3": ("Wednesday", "Friday")}


def turns_for(variant):
    t = [{"id": "list-1", "prompt": f"Here is a shopping list: {ITEMS[variant]}. Reply with OK.", "timeout_s": 420},
         {"id": "list-2", "prompt": "Which item came third?", "timeout_s": 420},
         {"id": "list-3", "prompt": "And which came last?", "timeout_s": 420}]
    if variant != "v1":
        t.append({"id": "list-4", "prompt": "Repeat my list back to me.", "timeout_s": 420})
    return t


def main():
    serial, label = sys.argv[1], sys.argv[2]
    variant = sys.argv[3] if len(sys.argv) > 3 else "v1"
    if variant not in ITEMS:
        raise SystemExit(f"unknown variant {variant}")
    out_dir = os.path.join(HERE, label, "list-probe")
    recs = []
    for i, turn in enumerate(turns_for(variant)):
        rec = r.typed_turn(serial, label, turn, out_dir=out_dir, wipe=(i == 0))
        if "error" in rec:
            raise SystemExit(f"STOP at {turn['id']}: {rec['error']}")
        entry = {"id": turn["id"], "reply": rec.get("reply"), "reply_kind": r.reply_kind(rec.get("reply")),
                 "generation_stopped": rec.get("generation_stopped"), "routes": d.route_events(rec),
                 "oom": d.budget_numbers(rec.get("logcat", []))["oom"][:1], "events": d.event_lines(rec)}
        recs.append(entry)
        print(json.dumps(entry, ensure_ascii=False), flush=True)
    third, last = ANSWERS[variant]
    reply2, reply3 = recs[1]["reply"] or "", recs[2]["reply"] or ""
    names_third = bool(re.search(r"\b%s\b" % third, reply2, re.I))
    names_last = bool(re.search(r"\b%s\b" % last, reply3, re.I))
    plain = not recs[1]["routes"] and not recs[2]["routes"]
    result = {"label": label, "variant": variant, "items": ITEMS[variant],
              "turn2_third": third, "turn2_ok": names_third, "turn3_last": last, "turn3_ok": names_last,
              "turns2_3_plain_chat": plain, "pass": names_third and names_last and plain, "turns": recs}
    if len(recs) > 3:
        # turn 4 is scored separately: every list item present in the reply, in any order
        reply4 = recs[3]["reply"] or ""
        items = [x.strip() for x in ITEMS[variant].split(",")]
        result["turn4_items_present"] = [x for x in items if re.search(r"\b%s\b" % x, reply4, re.I)]
        result["turn4_all_items"] = len(result["turn4_items_present"]) == len(items)
        result["turn4_plain_chat"] = not recs[3]["routes"]
    os.makedirs(out_dir, exist_ok=True)
    name = "probe.json" if variant == "v1" else f"probe-{variant}.json"
    with open(os.path.join(out_dir, name), "w") as f:
        json.dump(result, f, indent=2, ensure_ascii=False)
    print("list_probe", variant, "pass:", result["pass"], "third:", names_third, "last:", names_last,
          "plain:", plain, "turn4:", result.get("turn4_all_items"), flush=True)


if __name__ == "__main__":
    main()
