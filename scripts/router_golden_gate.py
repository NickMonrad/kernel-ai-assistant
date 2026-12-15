#!/usr/bin/env python3
"""Router golden table gate (#2631, M5).

Compares the PR's golden.jsonl with the base branch's. A change that can hide a regression needs a line in the PR
body's "## Unrequested changes" section that names the row id:

- a row whose status changes, except a `known_fail` row upgraded to `pass`;
- a row whose `expect`, `observed`, `phrase`, `config` or tag set changes;
- a deleted row.

The section must exist while any change exists. A line "names" a row when the row id appears in it as a whole
token (so `lead.text` does not match `lead.text_mum_cancel_alarm`). Exit 1 and list the problems when a change
is not named.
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


UNREQUESTED_HEADING = "## unrequested changes"


def unrequested_section(body):
    """The text of the body's "## Unrequested changes" section, or None when the body has no such section.

    The section runs from its heading to the next level-2 heading, or to the end of the body.
    """
    lines = body.splitlines()
    start = None
    for i, line in enumerate(lines):
        if " ".join(line.split()).lower() == UNREQUESTED_HEADING:
            start = i
            break
    if start is None:
        return None
    section = []
    for line in lines[start + 1:]:
        if line.startswith("## "):
            break
        section.append(line)
    return "\n".join(section)


def named_in_body(body, row_id):
    pattern = re.compile(r"(?<!\w)" + re.escape(row_id) + r"(?!\w)")
    return any(pattern.search(line) for line in body.splitlines())


def changes_between(base, head):
    """The (row id, description) pairs for every change the gate watches, sorted by row id."""
    changes = []
    for row_id, before in sorted(base.items()):
        after = head.get(row_id)
        if after is None:
            changes.append((row_id, "deleted row"))
            continue
        if before["status"] != after["status"] and not (before["status"] == "known_fail" and after["status"] == "pass"):
            changes.append((row_id, f"status {before['status']} -> {after['status']}"))
        for field in ("expect", "observed", "phrase", "config"):
            if before.get(field) != after.get(field):
                changes.append((row_id, f"{field} changed"))
        if set(before.get("tags") or []) != set(after.get("tags") or []):
            changes.append((row_id, "tag set changed"))
    return changes


def find_problems(base, head, body):
    """Return a list of problem strings. [base] and [head] map row id to row; [body] is the PR body.

    Every change except a known_fail row upgraded to pass must be named inside the body's
    "## Unrequested changes" section; the section must exist while any change exists.
    """
    changes = changes_between(base, head)
    if not changes:
        return []
    section = unrequested_section(body)
    if section is None:
        named = ", ".join(row_id for row_id, _ in changes)
        return ["PR body has no '## Unrequested changes' section; name these changes there: " + named]
    return [
        f"{row_id}: {what}: name it in the PR body's '## Unrequested changes' section"
        for row_id, what in changes
        if not named_in_body(section, row_id)
    ]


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
