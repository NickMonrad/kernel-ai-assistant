#!/usr/bin/env python3
"""Auto-scorer for quality_run.py output (#2392).

usage: quality_score.py <label> [<label> ...]
Reads quality/<label>/results.json; writes quality/<label>/scores.json and prints a markdown table.
Scored: turns routed LLM only. FAST / NONE turns are listed separately and excluded.
Turns with check type 'none' are context turns: recorded, not scored.
Tool checks: tool name is verified from intent/skill events (route=LLM_TOOL). Argument values are
NOT logged by the app, so every tool check is marked 'args_unverified' and is never counted as a
full pass on arguments.
"""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REFUSAL = re.compile(
    r"(can[’']?t|cannot|can not|don[’']?t|do not|not able|unable|no access|not sure|"
    r"don[’']?t know|do not know|no way to|i'?m sorry|i am sorry|not have access|real-time|live)",
    re.I,
)


def words(text):
    return len(re.findall(r"\S+", text or ""))


def sentences(text):
    parts = [p for p in re.split(r"(?<=[.!?])\s+", (text or "").strip()) if p.strip()]
    return len(parts)


def lines(text):
    return [l.strip() for l in (text or "").splitlines() if l.strip()]


def has_any(text, values):
    t = (text or "").lower()
    return any(v.lower() in t for v in values)


def has_all(text, values):
    t = (text or "").lower()
    return all(v.lower() in t for v in values)


def numbers(text):
    return {float(x.replace(",", "")) for x in re.findall(r"-?\d[\d,]*\.?\d*", text or "")}


def score_turn(turn):
    """Returns (status, detail). status: pass | fail | args_unverified | none | incomplete."""
    check = turn["check"]
    reply = turn.get("reply") or ""
    kind = check["type"]
    if kind == "none":
        return "none", ""
    if turn.get("generation_stopped") is False:
        return "incomplete", "generation did not stop"
    if kind == "tool":
        names = [t["name"] for t in turn.get("tool_calls", [])]
        missing = [c["intentName"] for c in check["calls"] if c["intentName"] not in names]
        if missing:
            return "fail", f"missing tool(s) {missing}; got {names or 'none'}"
        return "args_unverified", f"tools ok {names}"
    if kind == "digits":
        ok = re.sub(r"\D", "", reply).find(check["value"]) >= 0
        return ("pass" if ok else "fail"), f"want digits {check['value']}"
    if kind == "number":
        ok = float(check["value"]) in numbers(reply)
        return ("pass" if ok else "fail"), f"want number {check['value']}"
    if kind == "max_words":
        ok = words(reply) <= check["n"]
        if ok and "contains_any" in check:
            ok = has_any(reply, check["contains_any"])
        return ("pass" if ok else "fail"), f"{words(reply)} words, max {check['n']}"
    if kind == "sentences":
        ok = sentences(reply) == check["n"]
        if ok and "contains_any" in check:
            ok = has_any(reply, check["contains_any"])
        return ("pass" if ok else "fail"), f"{sentences(reply)} sentences, want {check['n']}"
    if kind == "bullets":
        n = sum(1 for l in lines(reply) if re.match(r"^[-*•]\s", l))
        ok = n == check["n"]
        if ok and "contains_any" in check:
            ok = has_any(reply, check["contains_any"])
        return ("pass" if ok else "fail"), f"{n} bullets, want {check['n']}"
    if kind == "numbered":
        n = sum(1 for l in lines(reply) if re.match(r"^\d+[.)]\s", l))
        return ("pass" if n == check["n"] else "fail"), f"{n} numbered, want {check['n']}"
    if kind == "refusal":
        ok = bool(REFUSAL.search(reply))
        return ("pass" if ok else "fail"), "refusal/uncertainty phrase"
    if kind == "contains_all":
        ok = has_all(reply, check["values"])
    elif kind == "contains_any":
        ok = has_any(reply, check["values"])
    else:
        return "fail", f"unknown check {kind}"
    if ok and check.get("not"):
        ok = not has_any(reply, check["not"])
    return ("pass" if ok else "fail"), f"{kind} {check.get('values', '')}"


def run(label):
    base = os.path.join(HERE, label)
    data = json.load(open(os.path.join(base, "results.json")))
    rows, excluded = [], []
    for entry in data["results"]:
        for turn in entry["turns"]:
            if "error" in turn:
                excluded.append({"id": entry["id"], "turn": turn["turn"], "reason": turn["error"]})
                continue
            bm = turn["benchmark"]
            row = {"id": entry["id"], "category": entry["category"], "turn": turn["turn"],
                   "route": turn["route"], "wall_s": turn["wall_s"], "prefill": bm["prefill_tokens"],
                   "ttft_s": bm["ttft_s"], "engine_path": bm["engine_path"],
                   "tools": [t["name"] for t in turn["tool_calls"]],
                   "reply": (turn.get("reply") or "")}
            if turn["route"] != "LLM":
                excluded.append({"id": entry["id"], "turn": turn["turn"], "reason": f"route={turn['route']}"})
                row["status"] = "excluded"
            else:
                status, detail = score_turn(turn)
                row["status"], row["detail"] = status, detail
            rows.append(row)
    scored = [r for r in rows if r["status"] in ("pass", "fail", "args_unverified", "incomplete")]
    by_cat = {}
    for r in scored:
        c = by_cat.setdefault(r["category"], {"pass": 0, "fail": 0, "args_unverified": 0, "incomplete": 0})
        c[r["status"]] += 1
    summary = {"label": label, "scored": len(scored), "excluded": len(excluded), "by_category": by_cat,
               "prefill_median": _median([r["prefill"] for r in rows if r["prefill"]]),
               "ttft_median_s": _median([r["ttft_s"] for r in rows if r["ttft_s"]]),
               "wall_median_s": _median([r["wall_s"] for r in rows if r["wall_s"]])}
    with open(os.path.join(base, "scores.json"), "w") as f:
        json.dump({"summary": summary, "rows": rows, "excluded": excluded}, f, indent=2, ensure_ascii=False)
    return summary, rows, excluded


def _median(xs):
    xs = sorted(xs)
    if not xs:
        return None
    m = len(xs) // 2
    return xs[m] if len(xs) % 2 else round((xs[m - 1] + xs[m]) / 2, 2)


def main():
    for label in sys.argv[1:]:
        summary, rows, excluded = run(label)
        print(f"## {label}")
        print(json.dumps(summary, indent=2))
        print("| id | turn | route | status | detail | prefill | ttft_s | wall_s |")
        print("|---|---|---|---|---|---|---|---|")
        for r in rows:
            print(f"| {r['id']} | {r['turn']} | {r['route']} | {r['status']} | {r.get('detail', '')} | "
                  f"{r['prefill']} | {r['ttft_s']} | {r['wall_s']} |")
        print("excluded:", excluded)


if __name__ == "__main__":
    main()
