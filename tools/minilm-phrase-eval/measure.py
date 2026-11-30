"""Leave-one-out measurement of MiniLM fast-path classifier labels (#2256, method from #2253).

Every production phrase in app/src/main/assets/intent_phrases.json is embedded on the host with the shipped
int8 model. Each phrase is classified against all other phrases (its own vector is excluded), so the score is
a paraphrase proxy, not real speech. Only the classifier decision is measured; Stage 1 regex in
QuickIntentRouter runs before the classifier in production and is not modelled here.

Reported sets:
- hits:  classifier top-1 in FAST_PATH_INTENTS with confidence >= the router similarity gate (0.85).
         A hit is wrong when the phrase's own label differs from the top-1 intent.
- band:  the same fast-path top-1 with 0.75 <= confidence < 0.85, kept for reference (#2253).
- probe: tools/minilm-phrase-eval/probe_fast_path*.json and probe_fast_path_review.json, each text scored against the full
         corpus with no exclusion. Probe 1 was used for diagnosis, probe 2 as a regression check, probe 3 and probe 4 are held
         out, and the review set was seen by the reviewer during the #2256 review, so it is not held out.
- non-calendar corpus: unlabelled, so only hit and band counts are reported; hand review is required.

Usage (from the repository root):
    uv run --project tools/minilm-phrase-eval python tools/minilm-phrase-eval/measure.py \
        --out build/minilm-phrase-eval/report.json
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import asdict, dataclass
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))

from minilm_host import (  # noqa: E402
    BAND_FLOOR,
    NON_CALENDAR_CORPUS,
    PHRASES,
    Encoder,
    Gates,
    classify,
    load_gates,
    load_phrase_intents,
)

PROBES = (
    Path(__file__).resolve().parent / "probe_fast_path.json",
    Path(__file__).resolve().parent / "probe_fast_path_2.json",
    Path(__file__).resolve().parent / "probe_fast_path_3.json",
    Path(__file__).resolve().parent / "probe_fast_path_4.json",
    Path(__file__).resolve().parent / "probe_fast_path_review.json",
)


@dataclass(frozen=True)
class Row:
    source: str  # "phrase", "probe" or "non_calendar"
    text: str
    label: str | None
    top1: str | None
    confidence: float
    margin: float
    category: str | None = None


def embed_reference(encoder: Encoder, intents: dict[str, list[str]]) -> dict[str, np.ndarray]:
    return {
        name: np.stack([encoder.embed(phrase.lower().strip()) for phrase in phrases])
        for name, phrases in intents.items()
    }


def measure_rows(encoder: Encoder, gates: Gates, intents: dict[str, list[str]],
                 non_calendar: list[dict], probe: list[dict]) -> list[Row]:
    reference = embed_reference(encoder, intents)
    rows: list[Row] = []
    for name, phrases in intents.items():
        for index, phrase in enumerate(phrases):
            top1, confidence, margin = classify(reference[name][index], reference, gates, exclude=(name, index))
            rows.append(Row("phrase", phrase, name, top1, confidence, margin))
    for entry in probe:
        top1, confidence, margin = classify(encoder.embed(entry["text"]), reference, gates)
        rows.append(Row("probe", entry["text"], entry["label"], top1, confidence, margin))
    for entry in non_calendar:
        top1, confidence, margin = classify(encoder.embed(entry["input"]), reference, gates)
        rows.append(Row("non_calendar", entry["input"], None, top1, confidence, margin, entry.get("category")))
    return rows


def _is_fast(row: Row, gates: Gates) -> bool:
    return row.top1 is not None and row.top1 in gates.fast_path


def _is_hit(row: Row, gates: Gates) -> bool:
    return _is_fast(row, gates) and row.confidence >= gates.similarity


def _is_band(row: Row, gates: Gates) -> bool:
    return _is_fast(row, gates) and BAND_FLOOR <= row.confidence < gates.similarity


def summarise(rows: list[Row], gates: Gates) -> dict:
    phrase_rows = [r for r in rows if r.source == "phrase"]
    probe_rows = [r for r in rows if r.source == "probe"]
    noncal_rows = [r for r in rows if r.source == "non_calendar"]
    hits = [r for r in phrase_rows if _is_hit(r, gates)]
    band = [r for r in phrase_rows if _is_band(r, gates)]
    wrong_hits = [r for r in hits if r.label != r.top1]
    wrong_band = [r for r in band if r.label != r.top1]
    probe_hits = [r for r in probe_rows if _is_hit(r, gates)]
    probe_wrong = [r for r in probe_hits if r.label != r.top1]
    probe_band = [r for r in probe_rows if _is_band(r, gates)]
    noncal_hits = [r for r in noncal_rows if _is_hit(r, gates)]
    noncal_band = [r for r in noncal_rows if _is_band(r, gates)]
    accuracy = sum(r.label == r.top1 for r in phrase_rows) / len(phrase_rows)
    return {
        "gates": {"similarity": gates.similarity, "confidence": gates.confidence,
                  "margin": gates.margin, "band_floor": BAND_FLOOR},
        "phrase_count": len(phrase_rows),
        "loo_top1_accuracy": round(accuracy, 4),
        "fast_hits_ge_gate": len(hits),
        "fast_hits_wrong_label": len(wrong_hits),
        "fast_band": len(band),
        "fast_band_wrong_label": len(wrong_band),
        "probe_count": len(probe_rows),
        "probe_fast_hits_ge_gate": len(probe_hits),
        "probe_fast_hits_wrong_label": len(probe_wrong),
        "probe_fast_band": len(probe_band),
        "non_calendar_count": len(noncal_rows),
        "non_calendar_fast_hits_ge_gate": len(noncal_hits),
        "non_calendar_fast_band": len(noncal_band),
        "wrong_label_hits": [_row_dict(r) for r in sorted(wrong_hits, key=lambda r: -r.confidence)],
        "band_hits": [_row_dict(r) for r in sorted(band, key=lambda r: -r.confidence)],
        "probe_wrong_label_hits": [_row_dict(r) for r in sorted(probe_wrong, key=lambda r: -r.confidence)],
        "probe_band": [_row_dict(r) for r in sorted(probe_band, key=lambda r: -r.confidence)],
        "non_calendar_hits": [_row_dict(r) for r in sorted(noncal_hits, key=lambda r: -r.confidence)],
        "non_calendar_band": [_row_dict(r) for r in sorted(noncal_band, key=lambda r: -r.confidence)],
    }


def _row_dict(row: Row) -> dict:
    data = asdict(row)
    data["confidence"] = round(row.confidence, 4)
    data["margin"] = round(row.margin, 4)
    return data


def print_summary(report: dict) -> None:
    print(f"gates: similarity>={report['gates']['similarity']}  confidence>={report['gates']['confidence']}  "
          f"margin>={report['gates']['margin']}  band=[{report['gates']['band_floor']}, similarity)")
    print(f"phrases: {report['phrase_count']}  LOO top-1 accuracy: {report['loo_top1_accuracy']}")
    print(f"fast-path hits >= gate: {report['fast_hits_ge_gate']}  "
          f"wrong label: {report['fast_hits_wrong_label']}")
    print(f"fast-path band [0.75, gate): {report['fast_band']}  wrong label: {report['fast_band_wrong_label']}")
    print(f"probe: {report['probe_count']}  fast-path hits >= gate: {report['probe_fast_hits_ge_gate']}  "
          f"wrong label: {report['probe_fast_hits_wrong_label']}  band: {report['probe_fast_band']}")
    print(f"non-calendar corpus: {report['non_calendar_count']}  fast-path hits >= gate: "
          f"{report['non_calendar_fast_hits_ge_gate']}  fast-path band: {report['non_calendar_fast_band']}")
    print("\nwrong-label hits >= gate (LOO):")
    for row in report["wrong_label_hits"]:
        print(f"  {row['confidence']:.3f}  {row['label']} -> {row['top1']}  |  {row['text']}")
    print("\nprobe wrong-label hits >= gate:")
    for row in report["probe_wrong_label_hits"]:
        print(f"  {row['confidence']:.3f}  {row['label']} -> {row['top1']}  |  {row['text']}")
    print("\nband hits [0.75, gate) (LOO):")
    for row in report["band_hits"]:
        mark = "WRONG" if row["label"] != row["top1"] else "ok   "
        print(f"  {mark} {row['confidence']:.3f}  {row['label']} -> {row['top1']}  |  {row['text']}")
    print("\nnon-calendar fast-path hits >= gate (unlabelled, review by hand):")
    for row in report["non_calendar_hits"]:
        print(f"  {row['confidence']:.3f}  {row['top1']}  |  {row['text']}  [{row['category']}]")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", type=Path, help="write the full JSON report here (build/ is gitignored)")
    parser.add_argument("--phrases", type=Path, default=PHRASES, help="phrase corpus to measure")
    parser.add_argument("--probe", type=Path, action="append", default=None,
                        help="probe file(s) to score; repeatable; default: all probe files")
    args = parser.parse_args()

    gates = load_gates()
    intents = load_phrase_intents(args.phrases)
    non_calendar = json.loads(NON_CALENDAR_CORPUS.read_text(encoding="utf-8"))
    probe = []
    for probe_file in args.probe or PROBES:
        probe.extend(json.loads(probe_file.read_text(encoding="utf-8"))["items"])
    rows = measure_rows(Encoder(), gates, intents, non_calendar, probe)
    report = summarise(rows, gates)
    report["phrases_file"] = str(args.phrases)
    print_summary(report)
    if args.out is not None:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(f"\nreport written: {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
