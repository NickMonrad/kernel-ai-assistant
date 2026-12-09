#!/usr/bin/env python3
"""Paired comparison of the #2392 quality scores (A: E-4B FP32 4000, B: E-2B FP32 8000).

usage: paired_table.py   (run from anywhere; reads the two scores.json files next to this script)

Scored rows are those with status pass, fail or args_unverified. Pairs are matched on (id, turn).
Medians use scored rows only; the summary medians in scores.json include excluded rows.
Writes paired_summary.json next to this script and prints the same numbers.
"""
import json
import os
import statistics

HERE = os.path.dirname(os.path.abspath(__file__))
SCORED = {"pass", "fail", "args_unverified"}
A_PATH = os.path.join(HERE, "s23u-A-e4b-fp32-4000-quality", "scores.json")
B_PATH = os.path.join(HERE, "s23u-B-e2b-fp32-8000-quality", "scores.json")


def load(path):
    d = json.load(open(path, encoding="utf-8"))
    rows = d["rows"]
    scored = [r for r in rows if r["status"] in SCORED]
    return d, rows, scored


def key(r):
    return (r["id"], r["turn"])


def med(values):
    return round(statistics.median(values), 2) if values else None


def main():
    da, rows_a, a_scored = load(A_PATH)
    db, rows_b, b_scored = load(B_PATH)
    a = {key(r): r for r in a_scored}
    b = {key(r): r for r in b_scored}
    common = sorted(set(a) & set(b))

    out = {
        "scored_rows": {"A": len(a_scored), "B": len(b_scored)},
        "scored_summary_says": {"A": da["summary"]["scored"], "B": db["summary"]["scored"]},
        "statuses_all_rows": {
            "A": {s: sum(1 for r in rows_a if r["status"] == s) for s in sorted({r["status"] for r in rows_a})},
            "B": {s: sum(1 for r in rows_b if r["status"] == s) for s in sorted({r["status"] for r in rows_b})},
        },
        "paired_common": len(common),
        "A_pass_on_common": sum(a[k]["status"] == "pass" for k in common),
        "B_pass_on_common": sum(b[k]["status"] == "pass" for k in common),
        "B_args_unverified_on_common": sum(b[k]["status"] == "args_unverified" for k in common),
        "pass_fail_discordant": {
            "A_pass_B_fail": [f"{k[0]}-t{k[1]}" for k in common
                              if a[k]["status"] == "pass" and b[k]["status"] == "fail"],
            "A_fail_B_pass": [f"{k[0]}-t{k[1]}" for k in common
                              if a[k]["status"] == "fail" and b[k]["status"] == "pass"],
        },
        "fail_vs_args_unverified": [f"{k[0]}-t{k[1]}" for k in common
                                    if {a[k]["status"], b[k]["status"]} == {"fail", "args_unverified"}],
        "scored_medians": {
            "A": {"ttft_s": med([r["ttft_s"] for r in a_scored]),
                  "wall_s": med([r["wall_s"] for r in a_scored]),
                  "prefill": med([r["prefill"] for r in a_scored])},
            "B": {"ttft_s": med([r["ttft_s"] for r in b_scored]),
                  "wall_s": med([r["wall_s"] for r in b_scored]),
                  "prefill": med([r["prefill"] for r in b_scored])},
        },
        "all_row_medians_from_summary": {
            "A": {"ttft_s": da["summary"]["ttft_median_s"], "wall_s": da["summary"]["wall_median_s"],
                  "prefill": da["summary"]["prefill_median"]},
            "B": {"ttft_s": db["summary"]["ttft_median_s"], "wall_s": db["summary"]["wall_median_s"],
                  "prefill": db["summary"]["prefill_median"]},
        },
    }
    out["pass_fail_discordant_count"] = (len(out["pass_fail_discordant"]["A_pass_B_fail"])
                                         + len(out["pass_fail_discordant"]["A_fail_B_pass"]))
    out["differing_pairs_total"] = out["pass_fail_discordant_count"] + len(out["fail_vs_args_unverified"])
    text = json.dumps(out, indent=2, ensure_ascii=False)
    with open(os.path.join(HERE, "paired_summary.json"), "w", encoding="utf-8") as f:
        f.write(text + "\n")
    print(text)


if __name__ == "__main__":
    main()
