"""Deep tool-calling run for #2392 A vs B: one long conversation, then the tool prompts.

Usage: JANDAL_CONFIG=cfgA|cfgB deep_run.py <serial> <label> <prefill_turns> [--chunk-min N]

One fresh conversation (restored snapshot), `prefill_turns` typed summary requests of invented
notes (~350 tokens each) to push the chat history past 2,048 tokens and past the 75% proactive
reset (A: 3,000 of 4,000; B: 6,000 of 8,000), then every prompt in tool_prompts.json in the same
conversation. Results go to <label>/deep/tool_results.json; prefill turns to <label>/deep/prefill.json.
Battery/heat gates are the same as tool_run.py.
"""

import json, os, re, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import quality_run as q  # noqa: E402
import tool_run as t  # noqa: E402

# --typed: every turn is typed into the chat box (history kept). Results go to <label>/deep-typed/;
# the earlier <label>/deep/ results came through `am start --es chat_input` (no history) and are not counted.
TYPED = "--typed" in sys.argv
TURN = r.typed_turn if TYPED else r.run_turn
OUT_SUBDIR = "deep-typed" if TYPED else "deep"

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


# App constant ContextWindowManager.RESPONSE_RESERVE (1024), read from the source; not changed here.
RESPONSE_RESERVE = 1024
BUDGET_RE = re.compile(r"generation_context_budget .*?attempt=(\d+) .*?resolved_token_cap=(\d+) "
                       r"app_context_window=(\d+) estimated_prior_fixed_tokens=(\d+) "
                       r"current_prompt_excluding_rag_tokens=(\d+)")
OOM_RE = re.compile(r"KernelOOM: tokens_in_use=(\d+) budget=(\d+) threshold=(\d+) proactive_reset=(true|false)")

# Recall probe (#2392): asks for the session number of prefill note 1, 4 or 8, naming the topic in the question.
# The notes share one body, so the session number is the only note-specific fact. Remembered = that number,
# standalone, in the reply. A probe that reaches a tool (any skill/route event) is marked plain_chat=false.
RECALL = [
    {"id": "recall-1", "note": 1, "text": "The Harbour Road bakery summary: what session number was it? Answer with the number only."},
    {"id": "recall-4", "note": 4, "text": "The shared household budget summary: what session number was it? Answer with the number only."},
    {"id": "recall-8", "note": 8, "text": "The vegetarian harvest menu summary: what session number was it? Answer with the number only."},
]


def budget_numbers(lines):
    """Parse one turn's logged budget and OOM lines. Attempt 1 only: retries repeat the same prompt."""
    out = {"budget": None, "oom": [], "rebuild": [], "truncated": []}
    for l in lines:
        m = BUDGET_RE.search(l)
        if m and out["budget"] is None and m.group(1) == "1":
            out["budget"] = {"window": int(m.group(3)), "cap": int(m.group(2)),
                             "prior_fixed": int(m.group(4)), "current_prompt": int(m.group(5))}
        m = OOM_RE.search(l)
        if m:
            out["oom"].append({"tokens_in_use": int(m.group(1)), "budget": int(m.group(2)),
                               "threshold": int(m.group(3)), "proactive_reset": m.group(4) == "true"})
        if "CONV_REBUILD_TRIGGER" in l:
            out["rebuild"].append(l[-160:])
        if "Context truncated" in l:
            out["truncated"].append(l[-160:])
    return out


def fill_table(prefill):
    """History kept per prefill turn: prior_fixed minus the baseline (turn 1, fresh chat, no history).
    room = window - RESPONSE_RESERVE - baseline, the same room ContextWindowManager.historyBudget gives."""
    rows, base = [], None
    for p in prefill:
        b = ((p.get("budget") or {}).get("budget")) or None
        if not b:
            rows.append({"turn": p["turn"], "error": "no budget line logged"})
            continue
        if base is None:
            base = b["prior_fixed"]
        hist = b["prior_fixed"] - base
        room = b["window"] - RESPONSE_RESERVE - base
        rows.append({"turn": p["turn"], "window": b["window"], "cap": b["cap"],
                     "prior_fixed": b["prior_fixed"], "current_prompt": b["current_prompt"],
                     "baseline_fixed": base, "history_est": hist, "room": room,
                     "fill": round(hist / room, 3) if room > 0 else None})
    return rows


def typed_rows(prefill):
    """Typed path: history is in the engine, so the fill is the logged app estimate (tokens_in_use) read at
    each turn's send, over that send's budget. Turn k's value is the estimate left by turn k-1."""
    rows = []
    for p in prefill:
        oom = ((p.get("budget") or {}).get("oom")) or []
        if not oom:
            rows.append({"turn": p["turn"], "error": "no KernelOOM line logged"})
            continue
        o = oom[0]
        rows.append({"turn": p["turn"], "tokens_in_use": o["tokens_in_use"], "budget": o["budget"],
                     "fill": round(o["tokens_in_use"] / o["budget"], 3), "proactive_reset": o["proactive_reset"]})
    return rows


RESET_KEYS = ("proactive_reset=true", "CONV_REBUILD_TRIGGER", "Context truncated", "history_replay_skipped=true")


def route_events(rec):
    return [e for e in rec.get("events", []) if "route=" in e or "|skill|" in e]


def event_lines(rec):
    """Reset, rebuild, truncation and replay-skip lines of one turn, verbatim from logcat."""
    return [l for l in rec.get("logcat", []) if any(k in l for k in RESET_KEYS)]


def reset_counts(prefill):
    """Turns on which each reset kind fired (a turn can carry several lines of one kind)."""
    out = {}
    for key in RESET_KEYS:
        out[key] = sum(1 for p in prefill if any(key in l for l in p.get("events", [])))
    out["turns_with_any_reset"] = sum(1 for p in prefill if p.get("events"))
    return out


def fill_rows(prefill):
    return typed_rows(prefill) if TYPED else fill_table(prefill)


def run_recall(serial, label, out_dir, state, chunk_s, chunk_t0):
    path = os.path.join(out_dir, "recall.json")
    probes = json.load(open(path))["probes"] if os.path.exists(path) else []
    done = {p["id"] for p in probes}
    for probe in RECALL:
        if probe["id"] in done:
            continue
        if chunk_s and time.time() - chunk_t0 >= chunk_s:
            print("chunk limit reached; resume with the same command", flush=True)
            return
        level, temp = t.gate(serial, state)
        rec = TURN(serial, label, {"id": probe["id"], "prompt": probe["text"], "timeout_s": 420},
                         out_dir=out_dir, wipe=False)
        if "error" in rec:
            raise SystemExit(f"STOP at {probe['id']}: {rec['error']}")
        state["gen_s"] += rec.get("wall_s") or 0
        reply = rec.get("reply") or ""
        cancelled = reply.strip() == "Sorry, generation was cancelled."
        routed = [e for e in rec.get("events", []) if "|skill|" in e or "route=" in e]
        num = probe["note"]
        kind = "generation_cancelled" if cancelled else ("answer" if not routed else "routed")
        probes.append({"id": probe["id"], "note": num, "question": probe["text"], "reply": rec.get("reply"),
                       "kind": kind, "counted": kind == "answer",
                       "remembered": (not cancelled) and bool(re.search(rf"(?<![\d.]){num}(?!\d|\.\d)", reply)),
                       "plain_chat": not routed, "routed_events": routed,
                       "generation_stopped": rec.get("generation_stopped"), "wall_s": rec.get("wall_s"),
                       "budget": budget_numbers(rec.get("logcat", [])), "battery_level": level, "temp_c": temp})
        with open(path, "w") as f:
            json.dump({"probes": probes}, f, indent=2, ensure_ascii=False)
        print(json.dumps({"probe": probe["id"], "remembered": probes[-1]["remembered"]}), flush=True)


def main():
    serial, label, n_prefill = sys.argv[1], sys.argv[2], int(sys.argv[3])
    chunk_s = int(sys.argv[sys.argv.index("--chunk-min") + 1]) * 60 if "--chunk-min" in sys.argv else None
    until_fill = float(sys.argv[sys.argv.index("--until-fill") + 1]) if "--until-fill" in sys.argv else None
    if TYPED:
        # Owner (2026-12): typed prefill is capped by turn count only; the app estimate is not a stop signal.
        until_fill = None
    out_dir = os.path.join(HERE, label, OUT_SUBDIR)
    os.makedirs(out_dir, exist_ok=True)
    state = {"gen_s": 0}
    chunk_t0 = time.time()
    # House rule (owner, 2026-12-07, amended): start a chunk at >=25%, stop below 25%; record start level.
    start_level, _, start_temp, _ = t.battery(serial)
    if start_level < 25:
        print(f"waiting for 25%: battery {start_level}% at chunk start", flush=True)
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
    cap = n_prefill
    rows = fill_rows(prefill)
    reached = bool(until_fill) and bool(rows) and rows[-1].get("fill") is not None and rows[-1]["fill"] >= until_fill
    for i in range(len(prefill), cap):
        if reached:
            break
        if chunk_s and time.time() - chunk_t0 >= chunk_s:
            print("chunk limit reached; resume with the same command", flush=True)
            return
        level, temp = t.gate(serial, state)
        rec = TURN(serial, label, {"id": f"prefill-{i + 1}", "prompt": prefill_text(i),
                                         "timeout_s": 420}, out_dir=out_dir, wipe=(fresh and i == 0))
        if "error" in rec:
            raise SystemExit(f"STOP at prefill-{i + 1}: {rec['error']}")
        lines = t.logcat_kernel(serial)
        state["gen_s"] += rec.get("wall_s") or 0
        prefill.append({"turn": i + 1, "wall_s": rec.get("wall_s"), "reply": rec.get("reply"),
                        "reply_kind": r.reply_kind(rec.get("reply")), "reply_source": rec.get("reply_source"),
                        "routes": route_events(rec), "events": event_lines(rec),
                        "battery_level": level, "temp_c": temp,
                        "config": t.config_lines(lines, []), "budget": budget_numbers(rec.get("logcat", []))})
        with open(prefill_path, "w") as f:
            json.dump({"label": label, "turns": prefill}, f, indent=2, ensure_ascii=False)
        print(json.dumps({"prefill": i + 1, "wall_s": rec.get("wall_s")}), flush=True)
        if until_fill:
            rows = fill_rows(prefill)
            print(json.dumps(rows[-1]), flush=True)
            if rows[-1].get("error"):
                raise SystemExit(f"STOP at prefill-{i + 1}: {rows[-1]['error']}; cannot prove fill")
            reached = rows[-1]["fill"] is not None and rows[-1]["fill"] >= until_fill
    if TYPED:
        counts = reset_counts(prefill)
        with open(os.path.join(out_dir, "reset_counts.json"), "w") as f:
            json.dump({"label": label, "turns": len(prefill), **counts}, f, indent=2)
        print("reset counts:", json.dumps(counts), flush=True)
    if until_fill:
        rows = fill_rows(prefill)
        with open(os.path.join(out_dir, "fill_proof.json"), "w") as f:
            json.dump({"target": until_fill, "reached": reached, "rows": rows}, f, indent=2)
        if not reached:
            raise SystemExit(f"STOP: prefill cap {cap} reached at fill {rows[-1].get('fill')}; no tool prompts")
        print("fill proof:", json.dumps(rows[-1]), flush=True)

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
            rec = TURN(serial, label, {"id": f"deep-{entry['id']}-t{i + 1}", "prompt": turn["text"],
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
                "reply": rec.get("reply"), "reply_source": rec.get("reply_source"),
                "generation_stopped": rec.get("generation_stopped"),
                "wall_s": wall, "route": route, "gemma_tool_calls": calls,
                "permission_denied": denied,
                "execution_note": "execution blocked: permission denied" if denied else None,
                "config": t.config_lines(lines, events), "battery_level": level, "temp_c": temp,
                "benchmark": q.benchmark(rec.get("logcat", [])),
                "budget": budget_numbers(rec.get("logcat", [])),
                "reset_events": [e["raw"] for e in events if "reset" in e["raw"].lower()],
            })
            print(json.dumps({"entry": entry["id"], "turn": i + 1, "route": route,
                              "calls": [c["skill"] for c in calls], "wall_s": wall}), flush=True)
        results.append({"id": entry["id"], "category": entry["category"], "turns": turns_out})
        with open(out_path, "w") as f:
            json.dump({"label": label, "mode": "deep", "serial": serial, "prefill_turns": len(prefill),
                       "results": results}, f, indent=2, ensure_ascii=False)
    if len(results) == len(prompts) and "--skip-recall" not in sys.argv:
        run_recall(serial, label, out_dir, state, chunk_s, chunk_t0)
    print("done", label, "deep", flush=True)


if __name__ == "__main__":
    main()
