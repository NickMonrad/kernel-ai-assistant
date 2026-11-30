"""Detector-only threshold sweep: accept an item iff some frame score >= threshold.

Reuses run_item from wake_threshold_sweep with the verifier always rejecting and
low == high == threshold, so the verifier band is empty of acceptances and the
verifier is never credited. Prints one row per threshold.

Usage: detector_only_sweep.py WORKDIR [WORKDIR ...] --start 0.50 --stop 0.97 --step 0.01
"""
import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import wake_threshold_sweep as w  # noqa: E402


def counts(items, thr):
    per_class = {c: [0, 0] for c in w.CLASSES}  # [accepted, total]
    owner = {w.OWNER_NATURAL: [0, 0], w.OWNER_CLONE: [0, 0]}
    for item in items:
        out = w.run_item(item, lambda _f: False, thr, thr)
        per_class[item.cls][1] += 1
        per_class[item.cls][0] += int(out.accepted)
        if item.subset in owner:
            owner[item.subset][1] += 1
            owner[item.subset][0] += int(out.accepted)
    return per_class, owner


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("workdirs", nargs="+", type=Path)
    ap.add_argument("--start", type=float, default=0.50)
    ap.add_argument("--stop", type=float, default=0.97)
    ap.add_argument("--step", type=float, default=0.01)
    args = ap.parse_args()
    thresholds = w.sweep_values(args.start, args.stop, args.step)
    for wd in args.workdirs:
        items = w.load_items(wd / "items.json")
        print(f"## {wd.name} (detector-only)")
        print("thr,genuine_pct,near_miss_pct,background_accepted,owner_natural,owner_clone")
        for thr in thresholds:
            pc, ow = counts(items, thr)
            g, nm, bg = pc["genuine"], pc["near_miss"], pc["background_speech"]
            print(f"{thr:.2f},{100*g[0]/g[1]:.2f},{100*nm[0]/nm[1]:.2f},{bg[0]},"
                  f"{ow[w.OWNER_NATURAL][0]}/{ow[w.OWNER_NATURAL][1]},{ow[w.OWNER_CLONE][0]}/{ow[w.OWNER_CLONE][1]}")


if __name__ == "__main__":
    main()
