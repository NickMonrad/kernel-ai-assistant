#!/usr/bin/env python3
"""Sweep the wake fast-path threshold over a labelled corpus (#2018).

Policy simulated per item, frame by frame (same order as OnnxWakeWordDetector):
  score >= high          -> fast accept, no verifier call
  low <= score < high    -> verifier call; accept if the verifier's transcript matches
  score < low            -> ignored

Inputs are private and must never be committed. This script reads them from paths
given on the command line and writes counts only:
  --items     JSON with {"items": [{id, class, subset, scores: [float|null, ...]}]}
  --verdicts  JSONL with {"key": "<id>@<frame>", "text": "<verifier transcript>"} rows,
              covering every frame with score >= --low (the verifier band and above).

Thresholds are compared as float32, the type the Kotlin detector uses, so a score equal to
the Kotlin constant is classified the same way here.

The wake-phrase matcher mirrors `String.containsWakePhrase()` in WakeWordUtils.kt. Keep
the two in sync; scripts/tests/test_wake_threshold_sweep.py pins the forms.

Re-sweep after a model change (#1669):
  scripts/wake_threshold_sweep.py --items ITEMS.json --verdicts VERDICTS.jsonl \
      --out-csv docs/evidence/wake-verifier/fast-path-sweep-<tag>.csv \
      --out-md docs/evidence/wake-verifier/fast-path-sweep-<tag>.md
The printed knee is advice, not a setting. The owner picked 0.75 from the sweep table
(docs/evidence/wake-verifier/fast-path-threshold-2018.md), and that is the production
default. Do not copy the knee into WAKE_WORD_DEFAULT_THRESHOLD without an owner decision.
After the #1669 retrain, re-sweep with --start 0.75 to compare the new model against the
shipped default. The knee baseline is --start (default 0.65, the pre-#2018 value).
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import struct
import sys
from dataclasses import dataclass
from pathlib import Path

# Per-call verifier cost (warm p50, ms) from docs/evidence/wake-verifier/README.md.
DEFAULT_VERIFY_MS = {"S21": 507.0, "S23U": 218.0}

OWNER_NATURAL = "owner-natural"
OWNER_CLONE = "cloned-1736"
CLASSES = ("genuine", "near_miss", "background_speech", "non_speech")

WAKE_PHRASE = re.compile(r"\b(?:hey|hi|a)[,.]?\s*(?:jandal|jandel|handel|handal|hando|jando)\b")


def f32(value: float) -> float:
    """Round a Python float to the nearest float32, as Kotlin stores it."""
    return struct.unpack("f", struct.pack("f", value))[0]


def contains_wake_phrase(text: str) -> bool:
    return WAKE_PHRASE.search(text.lower()) is not None


@dataclass(frozen=True)
class Item:
    item_id: str
    cls: str
    subset: str | None
    scores: list[float | None]


@dataclass(frozen=True)
class Outcome:
    accepted: bool
    verifier_calls: int


def run_item(item: Item, verdict, low: float, high: float) -> Outcome:
    """Simulate one item. `verdict(frame) -> bool` is the verifier's wake-phrase decision."""
    lo, hi = f32(low), f32(high)
    calls = 0
    for frame, score in enumerate(item.scores):
        if score is None:
            continue
        s = f32(score)
        if s >= hi:
            return Outcome(True, calls)
        if s >= lo:
            calls += 1
            if verdict(frame):
                return Outcome(True, calls)
    return Outcome(False, calls)


def load_items(path: Path) -> list[Item]:
    raw = json.loads(path.read_text())["items"]
    return [
        Item(
            item_id=str(r["id"]),
            cls=r["class"],
            subset=r.get("subset"),
            scores=[None if s is None else float(s) for s in r["scores"]],
        )
        for r in raw
    ]


def load_verdicts(path: Path) -> dict[str, bool]:
    verdicts: dict[str, bool] = {}
    with path.open() as fh:
        for line in fh:
            if not line.strip():
                continue
            row = json.loads(line)
            verdicts[row["key"]] = contains_wake_phrase(row.get("text") or "")
    return verdicts


def make_verdict(item: Item, verdicts: dict[str, bool]):
    def verdict(frame: int) -> bool:
        key = f"{item.item_id}@{frame}"
        if key not in verdicts:
            raise KeyError(f"missing verifier verdict for {key}; coverage must include every verified frame")
        return verdicts[key]

    return verdict


def sweep_values(start: float, stop: float, step: float) -> list[float]:
    count = round((stop - start) / step) + 1
    return [round(start + i * step, 4) for i in range(count)]


def evaluate(items: list[Item], verdicts: dict[str, bool], low: float, high: float,
             verify_ms: dict[str, float]) -> dict[str, float]:
    per_class: dict[str, dict[str, int]] = {c: {"n": 0, "acc": 0} for c in CLASSES}
    owner = {OWNER_NATURAL: {"n": 0, "acc": 0}, OWNER_CLONE: {"n": 0, "acc": 0}}
    genuine_calls = 0

    for item in items:
        outcome = run_item(item, make_verdict(item, verdicts), low, high)
        bucket = per_class[item.cls]
        bucket["n"] += 1
        bucket["acc"] += int(outcome.accepted)
        if item.cls == "genuine":
            genuine_calls += outcome.verifier_calls
        if item.subset in owner:
            owner[item.subset]["n"] += 1
            owner[item.subset]["acc"] += int(outcome.accepted)

    genuine = per_class["genuine"]
    near_miss = per_class["near_miss"]
    row: dict[str, float] = {
        "threshold": high,
        "genuine_accepted": genuine["acc"],
        "genuine_total": genuine["n"],
        "genuine_pct": round(100.0 * genuine["acc"] / genuine["n"], 2),
        "owner_natural_accepted": owner[OWNER_NATURAL]["acc"],
        "owner_natural_total": owner[OWNER_NATURAL]["n"],
        "owner_clone_accepted": owner[OWNER_CLONE]["acc"],
        "owner_clone_total": owner[OWNER_CLONE]["n"],
        "near_miss_accepted": near_miss["acc"],
        "near_miss_total": near_miss["n"],
        "near_miss_pct": round(100.0 * near_miss["acc"] / near_miss["n"], 2),
        "background_accepted": per_class["background_speech"]["acc"],
        "background_total": per_class["background_speech"]["n"],
        "non_speech_accepted": per_class["non_speech"]["acc"],
        "non_speech_total": per_class["non_speech"]["n"],
        "genuine_verifier_calls_mean": round(genuine_calls / genuine["n"], 4),
    }
    for device, ms in verify_ms.items():
        row[f"genuine_verify_ms_mean_{device}"] = round(genuine_calls / genuine["n"] * ms, 1)
    return row


def select_knee(rows: list[dict[str, float]]) -> dict[str, float]:
    """Knee rule (#2018). Baseline = first row (lowest threshold). Candidates are rows that
    lose no owner-voice acceptance (natural or clone), remove at least one near-miss, and
    lose at least some genuine recall. The score is near-miss items removed per percentage
    point of genuine recall lost; the maximum wins, ties go to the lower threshold.
    Raises ValueError when no row qualifies."""
    base = rows[0]
    best: dict[str, float] | None = None
    best_score = -1.0
    for row in rows[1:]:
        if row["owner_natural_accepted"] < base["owner_natural_accepted"]:
            continue
        if row["owner_clone_accepted"] < base["owner_clone_accepted"]:
            continue
        near_miss_cut = base["near_miss_accepted"] - row["near_miss_accepted"]
        genuine_lost_pp = 100.0 * (base["genuine_accepted"] - row["genuine_accepted"]) / base["genuine_total"]
        if near_miss_cut <= 0 or genuine_lost_pp <= 0:
            continue
        score = near_miss_cut / genuine_lost_pp
        if score > best_score:
            best, best_score = row, score
    if best is None:
        raise ValueError("no threshold removes near-miss acceptance without owner loss")
    return {**best, "knee_score_nm_per_genuine_pp": round(best_score, 3)}


def write_markdown(rows: list[dict[str, float]], knee: dict[str, float] | None, path: Path) -> None:
    cols = ["threshold", "genuine_pct", "owner_natural_accepted", "owner_clone_accepted",
            "near_miss_pct", "background_accepted", "non_speech_accepted",
            "genuine_verify_ms_mean_S21", "genuine_verify_ms_mean_S23U"]
    lines = ["| " + " | ".join(cols) + " |", "|" + "---|" * len(cols)]
    for r in rows:
        lines.append("| " + " | ".join(str(r[c]) for c in cols) + " |")
    if knee is None:
        lines += ["", "Knee (select_knee): none qualifies."]
    else:
        lines += [
            "",
            f"Knee (select_knee): threshold {knee['threshold']:.2f}; "
            f"near-miss {knee['near_miss_accepted']}/{knee['near_miss_total']}; "
            f"genuine {knee['genuine_accepted']}/{knee['genuine_total']}; "
            f"score {knee['knee_score_nm_per_genuine_pp']} near-miss items per genuine percentage point.",
        ]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines) + "\n")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--items", type=Path, required=True)
    parser.add_argument("--verdicts", type=Path, required=True)
    parser.add_argument("--low", type=float, default=0.50, help="verifier band floor (WAKE_WORD_DEFAULT_LOW_THRESHOLD)")
    parser.add_argument("--start", type=float, default=0.65)
    parser.add_argument("--stop", type=float, default=0.95)
    parser.add_argument("--step", type=float, default=0.01)
    parser.add_argument("--out-csv", type=Path, required=True)
    parser.add_argument("--out-md", type=Path, default=None)
    args = parser.parse_args(argv)

    items = load_items(args.items)
    verdicts = load_verdicts(args.verdicts)
    rows = [evaluate(items, verdicts, args.low, h, DEFAULT_VERIFY_MS)
            for h in sweep_values(args.start, args.stop, args.step)]
    try:
        knee: dict[str, float] | None = select_knee(rows)
    except ValueError as err:
        print(f"warning: {err}", file=sys.stderr)
        knee = None

    args.out_csv.parent.mkdir(parents=True, exist_ok=True)
    with args.out_csv.open("w", newline="") as fh:
        writer = csv.DictWriter(fh, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)
    if args.out_md is not None:
        write_markdown(rows, knee, args.out_md)
    print(f"rows={len(rows)} knee={knee['threshold'] if knee else 'none'}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
