#!/usr/bin/env python3
"""Merge the router-test export into the golden phrase table (#2647).

Reads the JSON written by `scripts/export_router_test_phrases.py` and appends one `pass` row per (phrase, config) to
`core/skills/src/sharedTest/resources/router/golden.jsonl`. Rows already in the table are kept byte-for-byte; the file
is re-sorted by `id`. Rules (docs/testing/router-golden-table.md, "Sources and seeding"):

- one row per (phrase, config); a phrase asserted with a different clock gets one row per clock;
- two assertions on the same (phrase, config) merge when they agree: slots are unioned, forbidden intents are unioned;
  an assertion that only checks the route (or only the intent) adds nothing it does not assert;
- assertions that contradict each other (different route, intent or missing slot, or a slot with a different value) are
  not merged: the first one in sorted class order is kept and the others are listed as conflicts in the report;
- a phrase already in the table with the same (phrase, config) is not re-added; its existing row stands;
- every new row is `review: seeded`, `status: pass`, `source: router-test:<Class>` (the first class, sorted);
- an `intent_or_slot` assertion (the source accepts RegexMatch or NeedsSlot) merged with an `intent` or `slot` assertion
  for the same intent takes the stricter route;
- hold-out (#2647 H1, L3): `router-test:*` rows are never held out. The router was tuned against them, and their phrases
  are in plain text in the test sources. For every other source prefix, `round(0.2 * new rows)` of that prefix's new
  rows are tagged `holdout`, sampled with a fresh `random.Random(2631)` from the id-sorted list of that prefix (the
  seeded method in the doc). Existing rows are never re-sampled.

    python3 scripts/import_router_test_phrases.py --export build/router-test-export.json --write
    python3 scripts/import_router_test_phrases.py --export build/router-test-export.json          # dry run
"""

import argparse
import collections
import json
import random
import re
import sys

GOLDEN = "core/skills/src/sharedTest/resources/router/golden.jsonl"
HOLDOUT_SEED = 2631
HOLDOUT_RATE = 0.2
DEFAULT_CONFIG = {"classifier": "spy", "clock": "2026-12-14T09:00:00", "input": "typed"}


def canon(obj):
    return json.dumps(obj, sort_keys=True, ensure_ascii=False)


def normal_config(config):
    """The export's config (only the clock) with the router defaults filled in, as a canonical dict."""
    merged = dict(DEFAULT_CONFIG)
    merged.update(config or {})
    return merged


def config_key(config):
    """The config as the table stores it: only the keys that differ from the default."""
    full = normal_config(config)
    return canon({k: v for k, v in full.items() if DEFAULT_CONFIG.get(k) != v})


def load_existing(path):
    rows = {}
    raw = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            row = json.loads(line)
            rows[row["id"]] = row
            raw[row["id"]] = line.rstrip("\n")
    return rows, raw


# The source prefix whose rows are never held out (#2647 H1).
NEVER_HOLDOUT = {"router-test"}


def merge_expect(a, b):
    """Merge two expectations for one (phrase, config). Returns (merged, None) or (None, reason) on a contradiction."""
    # A RegexMatch-only or NeedsSlot-only assertion narrows an intent_or_slot one (#2647 M1): keep the stricter route.
    if a.get("route") == "intent_or_slot" and b.get("route") in ("intent", "slot"):
        a = dict(a, route=b["route"])
    elif b.get("route") == "intent_or_slot" and a.get("route") in ("intent", "slot"):
        b = dict(b, route=a["route"])
    for key in ("route", "intent", "missing"):
        if key in a and key in b and a[key] != b[key]:
            return None, f"{key} {a[key]!r} vs {b[key]!r}"
    if ("route" in a) != ("route" in b):
        return None, "route missing on one side"
    merged = dict(a)
    merged.update({k: v for k, v in b.items() if k not in merged})
    slots = dict(a.get("slots") or {})
    for k, v in (b.get("slots") or {}).items():
        if k in slots and str(slots[k]).strip().lower() != str(v).strip().lower():
            return None, f"slot {k} {slots[k]!r} vs {v!r}"
        slots.setdefault(k, v)
    if slots:
        merged["slots"] = slots
    forbidden = sorted(set(a.get("forbidden") or []) | set(b.get("forbidden") or []))
    if forbidden:
        merged["forbidden"] = forbidden
    return merged, None


def slug(text):
    s = re.sub(r"[^a-z0-9]+", "_", text.lower()).strip("_")
    return s[:60].strip("_") or "phrase"


def area_shape(class_name):
    name = re.sub(r"^QuickIntentRouter", "", class_name)
    name = re.sub(r"Test$", "", name) or class_name
    shape = re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower()
    return "rtest", shape


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--export", required=True, help="JSON from export_router_test_phrases.py")
    ap.add_argument("--golden", default=GOLDEN)
    ap.add_argument("--write", action="store_true", help="write the merged table (default: dry run)")
    ap.add_argument("--exclude-ids", help="file of ids (one per line) to leave out, e.g. rows the gate rejected")
    args = ap.parse_args(argv)
    excluded = set()
    if args.exclude_ids:
        with open(args.exclude_ids, encoding="utf-8") as f:
            excluded = {line.strip() for line in f if line.strip() and not line.startswith("#")}

    with open(args.export, encoding="utf-8") as f:
        records = json.load(f)["records"]
    existing, raw = load_existing(args.golden)

    # Group assertions by (phrase, config).
    groups = collections.OrderedDict()
    for rec in sorted(records, key=lambda r: (r["phrase"], r["source_class"], r["method"])):
        key = (rec["phrase"], config_key(rec.get("config")))
        groups.setdefault(key, []).append(rec)

    # Existing rows with the same (phrase, config) are already in the table.
    existing_keys = {}
    for row in existing.values():
        existing_keys[(row["phrase"], config_key(row.get("config")))] = row
    holdout_ids = {rid for rid, row in existing.items() if "holdout" in row.get("tags", [])}

    new_rows = []
    conflicts = []
    already_in_table = 0
    merged_groups = 0
    for (phrase, ckey), recs in groups.items():
        if (phrase, ckey) in existing_keys:
            already_in_table += 1
            # Check the existing row agrees with the assertions; keep it either way.
            prior = existing_keys[(phrase, ckey)]
            for rec in recs:
                _merged, why = merge_expect(prior["expect"], rec["expect"])
                if why:
                    conflicts.append((phrase, ckey, "kept existing row", rec["source_class"], why, prior["id"]))
                    break
            continue
        expect = None
        kept = None
        for rec in recs:
            if expect is None:
                expect, kept = rec["expect"], rec
                continue
            merged, why = merge_expect(expect, rec["expect"])
            if why:
                conflicts.append((phrase, ckey, f"kept {kept['source_class']}", rec["source_class"], why, None))
                continue
            if merged != expect:
                merged_groups += 1
            expect = merged
        area, shape = area_shape(kept["source_class"])
        row = {
            "phrase": phrase,
            "expect": expect,
            "status": "pass",
            "source": f"router-test:{kept['source_class']}",
            "review": "seeded",
            "tags": [],
        }
        if ckey != canon({}):
            row["config"] = json.loads(ckey)
        row["_area"] = f"{area}.{shape}"
        row["_slug"] = slug(phrase)
        new_rows.append(row)

    # Stable, unique ids: area.shape.slug, with a numeric suffix on a clash (in sorted order).
    used = set(existing)
    new_rows.sort(key=lambda r: (r["_area"], r["_slug"], canon(r.get("config", {}))))
    for row in new_rows:
        base = f"{row.pop('_area')}.{row.pop('_slug')}"
        candidate, n = base, 1
        while candidate in used:
            n += 1
            candidate = f"{base}_{n}"
        used.add(candidate)
        row["id"] = candidate

    # Rows left out by a reviewer (--exclude-ids). Their ids must exist in this run, so a drift is an error.
    missing = excluded - {r["id"] for r in new_rows}
    if missing:
        sys.exit(f"exclude-ids not produced by this export: {sorted(missing)}")
    new_rows = [r for r in new_rows if r["id"] not in excluded]
    print(f"excluded by id: {len(excluded)}")

    # Hold-out: the seeded method from the doc, applied per source prefix to the new rows only (#2647 L3).
    # router-test rows are never held out (H1); a prefix with no new rows contributes nothing.
    new_rows.sort(key=lambda r: r["id"])
    holdout_by_prefix = collections.Counter()
    for prefix in sorted({r["source"].split(":")[0] for r in new_rows}):
        if prefix in NEVER_HOLDOUT:
            continue
        rows = [r for r in new_rows if r["source"].split(":")[0] == prefix]
        k = round(HOLDOUT_RATE * len(rows))
        picked = set(r["id"] for r in random.Random(HOLDOUT_SEED).sample(rows, k))
        for row in rows:
            if row["id"] in picked:
                row["tags"] = ["holdout"] + row["tags"]
                holdout_by_prefix[prefix] += 1
    k = sum(holdout_by_prefix.values())

    print(f"export records: {len(records)}, phrase/config groups: {len(groups)}")
    print(f"already in table (kept): {already_in_table}")
    print(f"groups merged from several assertions: {merged_groups}")
    print(f"new rows: {len(new_rows)}, hold-out tagged: {k} {dict(sorted(holdout_by_prefix.items()))}")
    print(f"conflicts: {len(conflicts)}")
    for phrase, ckey, kept, other, why, existing_id in conflicts:
        if existing_id in holdout_ids:
            # Hold-out rows: no phrase, no values in the output (the hold-out rule).
            print(f"  CONFLICT existing hold-out row {existing_id} | kept existing over {other} | values withheld")
        else:
            print(f"  CONFLICT {canon(phrase)} config={ckey or '{}'} | {kept} over {other} | {why}")

    if args.write:
        lines = dict(raw)
        for row in new_rows:
            lines[row["id"]] = json.dumps(row, ensure_ascii=False, separators=(",", ":"))
        with open(args.golden, "w", encoding="utf-8") as f:
            for rid in sorted(lines):
                f.write(lines[rid] + "\n")
        print(f"wrote {args.golden}: {len(lines)} rows")
    return 0


if __name__ == "__main__":
    sys.exit(main())
