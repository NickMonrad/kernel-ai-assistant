"""Typed-path history check for #2392: two consecutive typed turns in one fresh chat.

Turn 1 gives a code word; turn 2 asks for it. History is verified only if BOTH hold:
  - the logged app estimate (KernelOOM tokens_in_use) at turn 2's send is larger than at turn 1's send;
  - turn 2's reply contains the code word.
Results: <label>/history-verify/verify.json. A failed check is recorded, not retried.

Usage: JANDAL_CONFIG=cfgA|cfgB history_verify.py <serial> <label>
"""
import json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import deep_run as d  # noqa: E402  (budget_numbers; TYPED is False here, which is fine)
import tool_run as t  # noqa: E402

CODE = "HARBOUR-7"
TURNS = [
    {"id": "verify-1", "prompt": f"Note this word, I will ask for it later: {CODE}. Reply with just OK.",
     "timeout_s": 420},
    {"id": "verify-2", "prompt": "What was the word I asked you to note a moment ago? Answer with the word only.",
     "timeout_s": 420},
]


def main():
    serial, label = sys.argv[1], sys.argv[2]
    out_dir = os.path.join(HERE, label, "history-verify")
    state = {"gen_s": 0}
    level, temp = t.gate(serial, state)
    recs = []
    for i, turn in enumerate(TURNS):
        rec = r.typed_turn(serial, label, turn, out_dir=out_dir, wipe=(i == 0))
        if "error" in rec:
            raise SystemExit(f"STOP at {turn['id']}: {rec['error']}")
        oom = d.budget_numbers(rec.get("logcat", []))["oom"]
        recs.append({"id": turn["id"], "reply": rec.get("reply"), "reply_kind": r.reply_kind(rec.get("reply")),
                     "generation_stopped": rec.get("generation_stopped"), "oom": oom[:1],
                     "routed_events": [e for e in rec.get("events", []) if "route=" in e or "|skill|" in e],
                     "history_replay_skipped": any("history_replay_skipped" in l for l in rec.get("logcat", []))})
        print(json.dumps(recs[-1], ensure_ascii=False), flush=True)
    grows = bool(recs[0]["oom"] and recs[1]["oom"]
                 and recs[1]["oom"][0]["tokens_in_use"] > recs[0]["oom"][0]["tokens_in_use"])
    remembers = bool(re.search(CODE, recs[1]["reply"] or ""))
    plain = not recs[1]["routed_events"]
    result = {"label": label, "code": CODE, "estimate_grows": grows, "turn2_has_code": remembers,
              "turn2_plain_chat": plain, "history_verified": grows and remembers and plain, "turns": recs,
              "battery_pct": level, "temp_c": temp}
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "verify.json"), "w") as f:
        json.dump(result, f, indent=2, ensure_ascii=False)
    print("history_verified:", result["history_verified"], "grows:", grows, "code:", remembers,
          "plain_chat:", plain, flush=True)


if __name__ == "__main__":
    main()
