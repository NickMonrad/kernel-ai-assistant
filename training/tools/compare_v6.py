"""Compare wake candidates on the #2012 eval (private; prints counts and percentages only).

usage: compare_v6.py NAME=WORKDIR [NAME=WORKDIR ...] --sweep-dir EVAL --phrase-thr 0.75 --decide-thr 0.75

Per candidate:
  * verifier-gated rows (genuine, near-miss, background, non-speech, owner) from eval/sweep-<NAME>.csv
  * detector-only near-miss phrase scores for the owner list (max_score >= phrase-thr), overall and on
    the text-disjoint subset (eval phrases whose normalised text never appears in the v6 training negatives)
Replacement rule (decide-thr): genuine >= bundled AND near_miss <= bundled AND background <= bundled.
"""
import argparse
import os
import csv
import json
import pathlib
import sys

HARNESS = pathlib.Path(__file__).resolve().parents[2] / "docs/evidence/wake-verifier/harness"
TOOLS = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(HARNESS))

OWNER_IDS = {
    "N-handle": "hey handle",
    "N-randall": "hey Randall",
    "N-sandal": "hey sandal",
    "N-daniel": "hey Daniel",
    "N-jan": "hey Jan",
    "N-channel": "hey channel",
    "N-candle": "hey candle",
    "N-vandal": "hey vandal",
    "N-jandal-alone": "jandal (no hey)",
    "N-siri": "hey Siri",
    "N-google": "hey Google",
    "N-okay-jandal": "OK Jandal",
}


def load_phrases():
    from phrases import NEAR_MISS  # eval near-miss texts, keyed by phrase id
    return NEAR_MISS


def train_near_miss_keys():
    import gen_v6
    from common import norm_key
    return {norm_key(p) for p in gen_v6.NEAR_MISS_V6}


def sweep_rows(eval_dir: pathlib.Path, name: str):
    path = eval_dir / f"sweep-{name}.csv"
    with path.open() as fh:
        return {round(float(r["threshold"]), 2): r for r in csv.DictReader(fh)}


def detector_phrase_scores(work: pathlib.Path, text_disjoint: set[str], phrases: dict, thr: float):
    items = json.loads((work / "items.json").read_text())["items"]
    per_id = {}
    overall_n = overall_hit = disj_n = disj_hit = 0
    for it in items:
        if it["class"] != "near_miss":
            continue
        pid = it["phrase_id"]
        score = float(it["max_score"]) if it.get("max_score") not in (None, "None") else 0.0
        hit = score >= thr
        overall_n += 1
        overall_hit += hit
        if pid in phrases and _norm(phrases[pid]) in text_disjoint:
            disj_n += 1
            disj_hit += hit
        if pid in OWNER_IDS:
            agg = per_id.setdefault(pid, [0, 0, 0.0])
            agg[0] += 1
            agg[1] += hit
            agg[2] += score
    return {
        "overall": (overall_hit, overall_n),
        "text_disjoint": (disj_hit, disj_n),
        "owner_ids": {pid: (a[1], a[0], a[2] / a[0]) for pid, a in per_id.items()},
    }


def _norm(text: str) -> str:
    from common import norm_key
    return norm_key(text)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("pairs", nargs="+", help="NAME=WORKDIR; the first pair is the bundled baseline")
    ap.add_argument("--eval-dir", type=pathlib.Path, default=pathlib.Path(os.environ.get("WAKE_V5_ROOT", pathlib.Path.home() / "private-acoustic-fixtures" / "wake-v5")) / "eval")
    ap.add_argument("--phrase-thr", type=float, default=0.75)
    ap.add_argument("--decide-thr", type=float, default=0.75)
    a = ap.parse_args()

    phrases = load_phrases()
    train_keys = train_near_miss_keys()
    text_disjoint = {_norm(t) for pid, t in phrases.items() if _norm(t) not in train_keys}
    names = []
    results = {}
    for pair in a.pairs:
        name, work = pair.split("=", 1)
        names.append(name)
        results[name] = {
            "sweep": sweep_rows(a.eval_dir, name),
            "phrases": detector_phrase_scores(pathlib.Path(work), text_disjoint, phrases, a.phrase_thr),
        }

    base = names[0]
    print(f"eval near-miss phrases: {len(phrases)}; text-disjoint from v6 training negatives: {len(text_disjoint)}")
    print("\n## Sweep (verifier-gated), genuine / near-miss / background in percent or count\n")
    print("| candidate | thr | genuine % | near-miss % | background accepted | non-speech accepted | owner-clone accepted |")
    print("|---|---|---|---|---|---|---|")
    for name in names:
        row = results[name]["sweep"].get(round(a.decide_thr, 2))
        if row is None:
            continue
        print(f"| {name} | {a.decide_thr:.2f} | {row['genuine_pct']} | {row['near_miss_pct']} | "
              f"{row['background_accepted']} | {row['non_speech_accepted']} | {row['owner_clone_accepted']} |")

    print("\n## Owner-list near-miss phrases, detector-only max score (accepted = score >= phrase-thr)\n")
    header = "| phrase | " + " | ".join(names) + " |"
    print(header)
    print("|---" * (len(names) + 1) + "|")
    for pid, label in OWNER_IDS.items():
        cells = []
        for name in names:
            v = results[name]["phrases"]["owner_ids"].get(pid)
            cells.append("—" if v is None else f"{v[0]}/{v[1]} (mean {v[2]:.3f})")
        print(f"| {label} | " + " | ".join(cells) + " |")

    print("\n## Near-miss accepts, detector-only at phrase-thr\n")
    print("| candidate | overall accepted | text-disjoint accepted |")
    print("|---|---|---|")
    for name in names:
        p = results[name]["phrases"]
        o, t = p["overall"], p["text_disjoint"]
        print(f"| {name} | {o[0]}/{o[1]} | {t[0]}/{t[1]} |")

    print("\n## Replacement rule vs bundled at decide-thr\n")
    rb = results[base]["sweep"].get(round(a.decide_thr, 2))
    for name in names[1:]:
        rc = results[name]["sweep"].get(round(a.decide_thr, 2))
        if rb is None or rc is None:
            print(f"- {name}: no sweep row at {a.decide_thr:.2f}")
            continue
        g_ok = float(rc["genuine_pct"]) >= float(rb["genuine_pct"])
        n_ok = float(rc["near_miss_pct"]) <= float(rb["near_miss_pct"])
        b_ok = int(rc["background_accepted"]) <= int(rb["background_accepted"])
        verdict = "REPLACE" if (g_ok and n_ok and b_ok) else "KEEP BUNDLED"
        print(f"- {name}: genuine {'not lower' if g_ok else 'LOWER'}, near-miss {'not higher' if n_ok else 'HIGHER'}, "
              f"background {'not higher' if b_ok else 'HIGHER'} -> {verdict}")


if __name__ == "__main__":
    main()
