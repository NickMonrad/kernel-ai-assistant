"""Audit of ui_fallback replies and event attribution (#2392).

Usage: audit_ui_fallback.py <run_dir> [--apply]

For every turn record in <run_dir>/{deep-typed,multi-typed}/ (prefill-N.json included):
  - orders records by their turn_accepted timestamp (the true execution order);
  - checks every event line lies inside its own turn window [turn_accepted, next turn_accepted);
  - for reply_source == ui_fallback, checks whether the scraped text repeats another prompt of
    the run ('stale_prompt') or the previous turn's reply ('stale_prev_reply'); otherwise the reply
    is 'unknown' (the true reply is not recoverable: the chat DB was replaced by snapshot deploys,
    logcat holds no reply text, and the UI snapshot does not contain the prompt bubble).
With --apply: the record keeps reply_scraped, reply is set to null and reply_status is set.
Prints one audit table row per ui_fallback turn.
"""
import glob
import json
import os
import re
import sys

ts_re = re.compile(r"^(\d{13})\|")


def load_records(run_dir):
    recs = []
    for sub in ("deep-typed", "multi-typed"):
        for f in sorted(glob.glob(os.path.join(run_dir, sub, "*.json"))):
            base = os.path.basename(f)
            if base in ("results.json", "tool_results.json", "chunks.json", "reset_counts.json",
                        "prefill.json", "recall.json"):
                continue
            recs.append((f, json.load(open(f, encoding="utf-8"))))
    return recs


def accepted_ts(rec):
    for l in rec.get("events", []):
        if "|chat|turn_accepted" in l:
            return int(ts_re.match(l).group(1))
    return None


def main():
    run_dir = sys.argv[1]
    apply = "--apply" in sys.argv
    recs = load_records(run_dir)
    # Turns with no turn_accepted event (prefill, some tool records) fall back to file order.
    timed = [(accepted_ts(r), f, r) for f, r in recs]
    have = sorted([x for x in timed if x[0] is not None], key=lambda x: x[0])
    bad_window = []
    for i, (t0, f, r) in enumerate(have):
        t1 = have[i + 1][0] if i + 1 < len(have) else 1 << 62
        for l in r.get("events", []):
            m = ts_re.match(l)
            if m and not (t0 <= int(m.group(1)) < t1):
                bad_window.append((os.path.basename(f), l[:100]))
    prompts = {r.get("prompt") for _, r in recs if r.get("prompt")}
    here = os.path.dirname(os.path.abspath(__file__))
    for name in ("tool_prompts.json", "prompts.json"):
        spec = json.load(open(os.path.join(here, name), encoding="utf-8"))["prompts"]
        for e in spec:
            for t in e.get("turns", []):
                prompts.add(t["text"])
    rows = []
    prev_reply = None
    for t0, f, r in have:
        reply = r.get("reply")
        if r.get("reply_source") == "ui_fallback":
            lines = [x.strip() for x in (reply or "").splitlines() if x.strip()]
            if lines and any(x in prompts for x in lines) and not (reply or "").strip() == (r.get("prompt") or ""):
                status = "stale_prompt"
            elif reply and prev_reply is not None and reply == prev_reply:
                status = "stale_prev_reply"
            else:
                status = "unknown"
            rows.append((os.path.basename(f), (r.get("prompt") or "")[:48],
                         (reply or "")[:44].replace("\n", " "), status))
            if apply:
                r["reply_scraped"] = reply
                r["reply"] = None
                r["reply_status"] = status
                with open(f, "w", encoding="utf-8") as fh:
                    json.dump(r, fh, indent=2, ensure_ascii=False)
        prev_reply = reply
    print(f"# ui_fallback audit: {run_dir}")
    print(f"ui_fallback turns: {len(rows)}; event lines outside own turn window: {len(bad_window)}")
    print("| record | prompt | scraped reply (first 44) | status |")
    print("|---|---|---|---|")
    for row in rows:
        print("| " + " | ".join(row) + " |")
    for b in bad_window:
        print("WINDOW:", b)


if __name__ == "__main__":
    main()
