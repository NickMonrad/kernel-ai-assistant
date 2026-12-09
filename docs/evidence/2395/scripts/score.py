#!/usr/bin/env python3
"""Score the PR #2395 evidence runs.

Replies are re-parsed from the saved UI XML (`<id>.ui.xml`) with run_turns.reply_from_nodes, so
the scorer does not depend on the harness version that produced each record.

Quality expectations are the ones written in plan_common.json / this file (author-written prompts,
not the #2130 originals). Digit copies are exact strings from plan_common.json.

Digit categories: exact | corrupt (digits-only, mismatched) | tool (tool-routed output) |
empty (no reply node) | other (non-digit text, e.g. greeting only).

usage: score.py <evidence-dir>   (writes SCORES.md into it)
"""
import glob
import json
import os
import re
import sys
from datetime import datetime

sys.path.insert(0, os.path.dirname(__file__))
import run_turns as r  # noqa: E402

EVI = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..")
PLAN = json.load(open(os.path.join(EVI, "plan_common.json")))
DIGITS = {t["id"]: t["expected"] for t in PLAN["turns"] if t["id"].startswith("d")}
YEARS_Q1 = ["1987", "2011", "2015"]
YEARS_Q3 = [str(y) for y in range(2001, 2011)]
TOOL_PREFIXES = ("get_system_info",)


def quality(turn_id, reply):
    years = re.findall(r"\b\d{4}\b", reply)
    if turn_id.startswith("q1"):
        return sorted(years) == sorted(YEARS_Q1)
    if turn_id.startswith("q2"):
        return all(s in reply for s in ("2007", "2009", "Hiphopopotamus vs. Rhymenoceros", "Binary Solo"))
    if turn_id.startswith("q3"):
        return years == YEARS_Q3
    return None


def digit_category(turn_id, reply):
    expected = DIGITS.get(turn_id)
    if expected is None:
        return None
    if not reply.strip():
        return "empty"
    if reply.startswith(TOOL_PREFIXES):
        return "tool"
    norm = re.sub(r"\s", "", reply)
    if norm == expected:
        return "exact"
    if re.fullmatch(r"\d+", norm):
        return "corrupt"
    return "other"


def prefills(lines):
    return [int(m.group(1)) for l in lines for m in [re.search(r"prefill=(\d+) tokens", l)] if m]


def init_ms(events):
    start = ready = None
    for line in events:
        ts, _, rest = line.partition("|")
        if "init_stage|stage=START" in rest and start is None:
            start = int(ts)
        if "init_stage|stage=READY" in rest and ready is None:
            ready = int(ts)
    return (ready - start) if (start is not None and ready is not None) else None


def event_field(events, key):
    for line in events:
        if "init_stage|stage=READY" in line:
            m = re.search(rf"\b{key}=([^|\s]+)", line)
            if m:
                return m.group(1)
    return None


def load(dirpath, label):
    rows = []
    for path in sorted(glob.glob(os.path.join(dirpath, "*.json"))):
        rec = json.load(open(path))
        if rec.get("error") or not rec.get("prompt"):
            continue
        xml = path[:-5] + ".ui.xml"
        reply = r.reply_from_nodes(r.nodes_of(open(xml).read()), rec["prompt"]) or "" if os.path.exists(xml) else ""
        ev = rec.get("events", [])
        pf = prefills(rec.get("logcat", []))
        rows.append({
            "build": label, "id": rec["id"], "reply": reply,
            "quality": quality(rec["id"], reply),
            "digit": digit_category(rec["id"], reply),
            "prefill_max": max(pf) if pf else None, "prefill_all": pf,
            "activation": event_field(ev, "activation"), "reason": event_field(ev, "reason"),
            "total_ram_mb": event_field(ev, "total_ram_mb"), "init_ms": init_ms(ev),
            "stopped": rec.get("generation_stopped"),
        })
    return rows


def median(xs):
    xs = sorted(x for x in xs if x is not None)
    return xs[len(xs) // 2] if xs else None


def main():
    sets = [
        ("S21 base", "s21/base"), ("S21 head", "s21/head"),
        ("S23U base", "s23u/base"), ("S23U head", "s23u/head"),
        ("S23U rework d2-d3 (5580 @3e24d2c0e)", "s23u/rework-7000"),
        ("S23U rework d1 (5581 @head)", "s23u/rework-head"),
    ]
    all_rows = {}
    for name, sub in sets:
        d = os.path.join(EVI, sub)
        if os.path.isdir(d):
            all_rows[name] = load(d, name)

    out = ["# PR #2395 evidence scores", "",
           f"Generated {datetime.now().isoformat(timespec='seconds')} by scripts/score.py. "
           "Quality prompts are author-written (see README), not the #2130 originals.", "",
           "## Summary", "",
           "| Build | Turns | Quality exact | Digit exact | Digit categories | Digit exact (of d-turns) | Prefill min/max | activation/reason | init median ms |",
           "|---|---|---|---|---|---|---|---|---|"]
    for name, rows in all_rows.items():
        q = [x for x in rows if x["quality"] is not None]
        d = [x for x in rows if x["digit"] is not None]
        cats = {}
        for x in d:
            cats[x["digit"]] = cats.get(x["digit"], 0) + 1
        pf = [x["prefill_max"] for x in rows if x["prefill_max"]]
        ar = sorted({f"{x['activation']}/{x['reason']}" for x in rows if x["activation"]})
        out.append(f"| {name} | {len(rows)} | {sum(x['quality'] for x in q)}/{len(q)} | "
                   f"{sum(x['digit'] == 'exact' for x in d)}/{len(d)} | "
                   f"{', '.join(f'{k}={v}' for k, v in sorted(cats.items())) or '-'} | "
                   f"{sum(x['digit'] == 'exact' for x in d)}/{len(d)} | "
                   f"{min(pf) if pf else '-'}/{max(pf) if pf else '-'} | {', '.join(ar) or '-'} | "
                   f"{median([x['init_ms'] for x in rows])} |")

    out += ["", "## Per turn", "",
            "| Build | Turn | Quality | Digit | Prefill max (all) | Activation/reason | Init ms | Reply |",
            "|---|---|---|---|---|---|---|---|"]
    for name, rows in all_rows.items():
        for x in rows:
            q = "-" if x["quality"] is None else ("exact" if x["quality"] else "wrong")
            rep = x["reply"].replace("|", "\\|").replace("\n", " / ")
            out.append(f"| {name} | {x['id']} | {q} | {x['digit'] or '-'} | "
                       f"{x['prefill_max'] or '-'} ({','.join(map(str, x['prefill_all'])) or '-'}) | "
                       f"{x['activation'] or '-'}/{x['reason'] or '-'} | {x['init_ms'] or '-'} | {rep} |")
    path = os.path.join(EVI, "SCORES.md")
    with open(path, "w") as f:
        f.write("\n".join(out) + "\n")
    print(path)


if __name__ == "__main__":
    main()
