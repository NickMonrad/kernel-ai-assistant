"""Correct turn replies from the app's own Room store (#2392 audit).

Usage: db_reply_correct.py <run_dir> <kernel_db copy> [--apply]

Each turn record's user prompt is matched in the DB by its turn_accepted timestamp (the chat
can hold the same prompt text twice, e.g. prefill prompts repeat by topic). The reply is the
assistant row that follows that user row in timestamp order.
reply_status: 'confirmed' (scraped reply equals DB reply), 'corrected' (DB reply replaces the
scraped one; scraped kept in reply_scraped), 'unknown' (no DB user row matched).
Only turns that belong to the chat in the DB are touched.
"""
import glob
import json
import os
import re
import sqlite3
import sys

ts_re = re.compile(r"^(\d{13})\|")


def accepted_ts(rec):
    for l in rec.get("events", []):
        if "|chat|turn_accepted" in l:
            return int(ts_re.match(l).group(1))
    return None


def main():
    run_dir, db_path = sys.argv[1], sys.argv[2]
    apply = "--apply" in sys.argv
    c = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    msgs = c.execute("select role, content, timestamp from messages order by timestamp").fetchall()
    users = [(i, m) for i, m in enumerate(msgs) if m[0] == "user"]
    files = sorted(glob.glob(os.path.join(run_dir, "deep-typed", "*.json")))
    counts = {"confirmed": 0, "corrected": 0, "unknown": 0}
    for f in files:
        base = os.path.basename(f)
        if base in ("results.json", "tool_results.json", "prefill.json", "recall.json"):
            continue
        r = json.load(open(f, encoding="utf-8"))
        t0 = accepted_ts(r)
        if t0 is None:
            continue
        hit = [(i, m) for i, m in users if abs(m[2] - t0) < 1000]
        if not hit:
            continue  # turn not in this chat
        i, user = hit[0]
        if user[1] != r.get("prompt"):
            print(f"MISMATCH {base}: DB prompt differs from record prompt")
            continue
        db_reply = msgs[i + 1][1].strip() if i + 1 < len(msgs) and msgs[i + 1][0] == "assistant" else None
        scraped = (r.get("reply") or r.get("reply_scraped") or "").strip()
        if db_reply is None:
            status = "unknown"
        elif db_reply == scraped:
            status = "confirmed"
        else:
            status = "corrected"
        counts[status] += 1
        print(f"{base:<22} {status:<10} src={r.get('reply_source')} db={(db_reply or '')[:50]!r}")
        if apply and db_reply is not None:
            if status == "corrected":
                r.setdefault("reply_scraped", r.get("reply"))
            r["reply"] = db_reply
            r["reply_source"] = "db"
            r["reply_status"] = status
            with open(f, "w", encoding="utf-8") as fh:
                json.dump(r, fh, indent=2, ensure_ascii=False)
    print(counts)


if __name__ == "__main__":
    main()
