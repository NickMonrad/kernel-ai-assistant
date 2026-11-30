#!/usr/bin/env python3
"""Word timings for positive clips: the wake-phrase end that train_v5.py labels from (#1669).

For every wav under --root, faster-whisper tiny.en writes <clip>.words.json next to the clip:
the word list with start, end and probability, plus the wake-phrase end. The wake phrase is the
same wake-token rule as the ASR verifier (a wake token preceded by hey, hi or a), with a wider token list
than the verifier's WAKE_PHRASE (see WAKE_WORDS); the verifier list is unchanged, so eval gating is not.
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
# Prompted spellings (gen_v6.py SPELL_CANDIDATES, engines.py: "Jan-dull" normalises to jandull), then
# Whisper renderings seen in positives (tiny.en, count >= 2, within two edits of a prompted spelling).
# randall, handel, handal and hando are not listed: they are near-miss names (Randall, Handel) and
# would accept them. Matched only inside positives, which are generated from the wake phrase.
WAKE_WORDS = ("jandal", "jandle", "jandull", "jandel", "jandall", "jandell", "jando", "jondel", "janel")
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


def rewake(root: Path) -> int:
    """Recompute each sidecar's wake field from its stored words (no ASR re-run); returns the count."""
    n = 0
    for side in sorted(root.rglob("*.wav.words.json")):
        d = json.loads(side.read_text())
        d["wake"] = find_wake_end(d["words"])
        side.write_text(json.dumps(d, indent=1))
        n += 1
    return n


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    ap.add_argument("--model", default="tiny.en")
    ap.add_argument("--force", action="store_true", help="rewrite existing sidecars")
    ap.add_argument("--limit", type=int, default=0, help="stop after N clips (testing)")
    ap.add_argument("--rewake", action="store_true",
                    help="recompute wake fields from stored words; no ASR, no model load")
    args = ap.parse_args()
    if args.rewake:
        print(f"rewake: refreshed {rewake(args.root)} sidecars from stored words (no ASR)", flush=True)
        return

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
