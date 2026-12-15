#!/usr/bin/env python3
"""Router golden table gate (#2631, M5).

Compares the PR's golden.jsonl with the base branch's. A change that can hide a regression needs a line in the PR
body that names the row id:

- a row whose status goes from `pass` to anything else (a downgrade);
- a row whose `expect` changes;
- a deleted row.

A line "names" a row when the row id appears in it as a whole token (so `lead.text` does not match
`lead.text_mum_cancel_alarm`). Exit 1 and list the problems when a change is not named.
"""

import argparse
import json
import os
import re
import sys


def load_rows(path):
    rows = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.strip():
                row = json.loads(line)
                rows[row["id"]] = row
    return rows


def named_in_body(body, row_id):
    pattern = re.compile(r"(?<!\w)" + re.escape(row_id) + r"(?!\w)")
    return any(pattern.search(line) for line in body.splitlines())


def find_problems(base, head, body):
    """Return a list of problem strings. [base] and [head] map row id to row; [body] is the PR body."""
    problems = []
    for row_id, before in sorted(base.items()):
        after = head.get(row_id)
        if after is None:
            if not named_in_body(body, row_id):
                problems.append(f"deleted row {row_id}: name it in the PR body")
            continue
        if before["status"] == "pass" and after["status"] != "pass" and not named_in_body(body, row_id):
            problems.append(f"{row_id}: pass -> {after['status']} (downgrade): name it in the PR body")
        if before.get("expect") != after.get("expect") and not named_in_body(body, row_id):
            problems.append(f"{row_id}: expect changed: name it in the PR body")
    return problems


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base", required=True, help="golden.jsonl on the PR base")
    parser.add_argument("--head", required=True, help="golden.jsonl on the PR head")
    parser.add_argument("--pr-body", required=True, help="file holding the PR body")
    args = parser.parse_args(argv)

    if not os.path.exists(args.base):
        print("router golden gate: the PR base has no golden table yet; nothing to compare")
        return 0
    base = load_rows(args.base)
    head = load_rows(args.head)
    with open(args.pr_body, encoding="utf-8") as f:
        body = f.read()
    problems = find_problems(base, head, body)
    print(f"router golden gate: {len(base)} base rows compared, {len(problems)} unnamed change(s)")
    for problem in problems:
        print(f"  - {problem}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
