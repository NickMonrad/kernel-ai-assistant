#!/usr/bin/env python3
"""Word timings for positive clips: the wake-phrase end that train_v5.py labels from (#1669).

For every wav under --root, faster-whisper tiny.en writes <clip>.words.json next to the clip:
the word list with start, end and probability, plus the wake-phrase end. The wake phrase is the
same one the ASR verifier accepts: a wake token preceded by hey, hi or a (WAKE_PHRASE in
tools/wake_threshold_sweep.py). The end of that token is the time train_v5.py labels from.
A clip is "ok" only if the token probability is at least MIN_PROB; otherwise it is excluded
from training and counted.

Usage:
  training/venv/bin/python training/word_timings.py --root ~/private-acoustic-fixtures/wake-v5/positives
Set WAKE_V5_ROOT to change the default root.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import time
from pathlib import Path

import numpy as np
import soundfile as sf

SR = 16_000
WAKE_WORDS = ("jandal", "jandel", "handel", "handal", "hando", "jando")
PREFIXES = ("hey", "hi", "a")
# Whisper's probability for the made-up name sits near 0.48 (5th percentile 0.33) on the 1,633 matched
# positives checked, so 0.5 would drop about 60% of clips. 0.2 drops the tail (8 of 1,633 matched);
# token durations are 0.10-0.66 s, so no duration guard is needed. Changing this does not need a re-run.
MIN_PROB = 0.2
DEFAULT_ROOT = Path(os.environ.get("WAKE_V5_ROOT", "~/private-acoustic-fixtures/wake-v5")).expanduser() / "positives"


def normalise(token: str) -> str:
    return re.sub(r"[^a-z]", "", token.lower())


def find_wake_end(words: list[dict], min_prob: float = MIN_PROB) -> dict:
    """First wake token preceded by a prefix word. words: dicts with word, start, end, probability."""
    for i in range(1, len(words)):
        if normalise(words[i]["word"]) in WAKE_WORDS and normalise(words[i - 1]["word"]) in PREFIXES:
            w = words[i]
            status = "ok" if float(w["probability"]) >= min_prob else "low_confidence"
            return {"status": status, "wake_start": float(w["start"]), "wake_end": float(w["end"]),
                    "word": w["word"], "probability": float(w["probability"])}
    return {"status": "no_match", "wake_start": None, "wake_end": None, "word": None, "probability": None}


def sidecar(path: Path) -> Path:
    return path.with_name(path.name + ".words.json")


def read_audio(path: Path) -> np.ndarray:
    """16 kHz mono float32. Read with soundfile so faster-whisper's PyAV decoder is not used."""
    x, sr = sf.read(str(path), dtype="float32", always_2d=False)
    if sr != SR:
        raise ValueError(f"{path}: sample rate {sr}, expected {SR}")
    return x.mean(axis=1) if x.ndim > 1 else x


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    ap.add_argument("--model", default="tiny.en")
    ap.add_argument("--force", action="store_true", help="rewrite existing sidecars")
    ap.add_argument("--limit", type=int, default=0, help="stop after N clips (testing)")
    args = ap.parse_args()

    from faster_whisper import WhisperModel

    model = WhisperModel(args.model, device="cpu", compute_type="int8")
    paths = sorted(args.root.rglob("*.wav"))
    if args.limit:
        paths = paths[: args.limit]
    done = skipped = 0
    t0 = time.time()
    for path in paths:
        if sidecar(path).exists() and not args.force:
            skipped += 1
            continue
        segments, _ = model.transcribe(read_audio(path), beam_size=1, word_timestamps=True, language="en")
        words = [{"word": w.word, "start": w.start, "end": w.end, "probability": w.probability}
                 for s in segments for w in (s.words or [])]
        wake = find_wake_end(words)
        sidecar(path).write_text(json.dumps({"file": str(path.relative_to(args.root)), "wake": wake,
                                             "words": words}, indent=1))
        done += 1
        if done % 200 == 0:
            print(f"  timed {done} clips (skipped {skipped}) of {len(paths)} in {time.time() - t0:.0f}s", flush=True)
    print(f"done: wrote {done}, skipped existing {skipped}, total {len(paths)} in {time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
