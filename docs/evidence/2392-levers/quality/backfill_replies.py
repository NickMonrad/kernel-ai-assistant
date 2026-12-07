#!/usr/bin/env python3
"""Backfill empty replies from the per-turn UI dumps (#2392).

usage: backfill_replies.py <results-json> <turn-dir> [--prefill]

Only turns with an empty `reply` whose per-turn record (<turn-id>.json, written by run_turns.run_turn)
holds `ui_nodes` are touched. The text comes from scripts/run_turns.reply_fallback, the same function
run_turn now uses, so backfilled and new records follow one rule. Every backfilled turn gets
`reply_source: "ui_fallback_backfill_visible_text_only"` so the record shows it. Prints one line per turn.

<turn-id> is `<entry>-t<n>` for tool_run.py turns, `deep-<entry>-t<n>` for deep_run.py tool turns,
and `prefill-<n>` for deep_run.py prefill turns (--prefill).
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402


def turn_id(entry_id, turn_no, prefill, deep):
    if prefill:
        return f"prefill-{turn_no}"
    return f"deep-{entry_id}-t{turn_no}" if deep else f"{entry_id}-t{turn_no}"


def main():
    results_path, turn_dir = sys.argv[1], sys.argv[2]
    prefill = "--prefill" in sys.argv
    deep = "deep" in os.path.basename(os.path.dirname(os.path.abspath(results_path))) or "deep" in results_path
    data = json.load(open(results_path))
    items = []
    if prefill:
        for t in data["turns"]:
            items.append((t, turn_id(None, t["turn"], True, False)))
    else:
        for e in data["results"]:
            for t in e["turns"]:
                items.append((t, turn_id(e["id"], t["turn"], False, deep)))
    fixed = []
    for turn, tid in items:
        if turn.get("reply"):
            continue
        path = os.path.join(turn_dir, f"{tid}.json")
        if not os.path.exists(path):
            print(f"no per-turn record: {tid}")
            continue
        rec = json.load(open(path))
        text, _ = r.reply_fallback(rec.get("ui_nodes") or [], rec["prompt"])
        if not text:
            print(f"no text in UI dump: {tid}")
            continue
        turn["reply"] = text
        turn["reply_source"] = "ui_fallback_backfill_visible_text_only"
        fixed.append(tid)
        print(f"backfilled {tid}: {len(text)} chars")
    with open(results_path, "w") as f:
        json.dump(data, f, indent=2, ensure_ascii=False)
    print("backfilled", len(fixed), "turns in", results_path)


if __name__ == "__main__":
    main()
