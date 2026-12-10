#!/usr/bin/env python3
"""Split long owner recordings into utterance clips (#2242, #2361).

Input is a phone recording in any format ffmpeg reads (m4a, mp3, flac, wav, ...). Every output clip is 16 kHz mono
signed 16-bit PCM wav.

Modes
  wake   One "Hey Jandal" per utterance. Writes <out>/wake/<recording>_<n>.wav and <out>/wake/manifest.json. Clips
         shorter than 0.4 s or longer than 2.5 s go to <out>/wake/rejected/ and are left out of the manifest. Lengths
         are the written clip lengths, padding included.
  tereo  One recording that follows scripts/stt_te_reo_words.json in order, each word said twice: first alone, then in
         the carrier "I said <word>". The recording must hold exactly 2 x 34 = 68 utterances. Utterance 2k is word k
         alone, utterance 2k+1 is word k in the carrier. Writes <out>/owner/<id>.wav (alone),
         <out>/owner/<id>_carrier.wav (carrier) and the manifest <out>/manifest.json. The manifest is the #2361 schema
         that `stt_word_capture.py run --voices owner` reads, with `variant` and `spoken` added. If the count is not 68,
         the script prints every utterance's timings and exits 2 without writing a clip, so a person can fix the mapping.

Segmentation: energy-based voice activity, standard library only
  Frames are 30 ms. A frame is speech when its level is 12 dB above the recording's quiet floor (the 10th percentile of
  frame levels, and at least -55 dBFS). Speech runs separated by less than --min-silence (0.3 s) form one utterance.
  Each utterance is padded by 0.1 s on both sides, and runs shorter than 0.1 s are dropped as noise. A recording with
  little silence has a high floor and splits badly: the tereo count check catches that.

Usage
  split_owner_recordings.py wake  --out <dir> <recording> [<recording> ...]
  split_owner_recordings.py tereo --out <dir> <recording>

Keep <dir> under ~/private-acoustic-fixtures. Clips, manifests and timings hold owner speech: never commit them, and never
paste them into an issue, PR or comment. Test with synthetic audio only (scripts/tests/test_split_owner_recordings.py).
"""
from __future__ import annotations

import argparse
import array
import json
import math
import re
import shutil
import subprocess
import sys
import tempfile
import wave
from collections import Counter
from pathlib import Path

RATE = 16_000
FRAME_S = 0.03
FLOOR_MARGIN_DB = 12.0
MIN_LEVEL_DB = -55.0
PAD_S = 0.1
MIN_SPEECH_S = 0.1
MIN_SILENCE_S = 0.3
WAKE_MIN_S = 0.4
WAKE_MAX_S = 2.5
WAKE_TEXT = "Hey Jandal"
VOICE = "owner"
ALONE, CARRIER = "alone", "carrier"
WORDS = Path(__file__).with_name("stt_te_reo_words.json")

Span = tuple[float, float]  # seconds in the source recording: (start, end)


def _is_target_wav(path: Path) -> bool:
    if path.suffix.lower() != ".wav":
        return False
    try:
        with wave.open(str(path), "rb") as w:
            return w.getframerate() == RATE and w.getnchannels() == 1 and w.getsampwidth() == 2
    except (wave.Error, OSError):
        return False


def _read_pcm(path: Path) -> array.array:
    with wave.open(str(path), "rb") as w:
        pcm = array.array("h")
        pcm.frombytes(w.readframes(w.getnframes()))
    if sys.byteorder == "big":
        pcm.byteswap()
    return pcm


def load_pcm(source: Path, work: Path) -> array.array:
    """16 kHz mono int16 samples of `source`. Anything that is not already that wav goes through ffmpeg first."""
    if _is_target_wav(source):
        return _read_pcm(source)
    if shutil.which("ffmpeg") is None:
        raise SystemExit(f"ffmpeg is needed to read {source}")
    converted = work / "converted.wav"
    subprocess.run(
        ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", str(source),
         "-ac", "1", "-ar", str(RATE), "-c:a", "pcm_s16le", str(converted)],
        check=True,
    )
    return _read_pcm(converted)


def _level_db(pcm: array.array, start: int, n: int) -> float:
    ms = sum(x * x for x in pcm[start:start + n]) / n
    return 10.0 * math.log10(ms / (32768.0 ** 2) + 1e-12)


def find_utterances(pcm: array.array, rate: int = RATE, min_silence: float = MIN_SILENCE_S) -> list[Span]:
    """Utterance spans in seconds, in order, after energy-based detection, merging, padding and noise removal."""
    n = int(FRAME_S * rate)
    levels = [_level_db(pcm, i, n) for i in range(0, len(pcm) - n + 1, n)]
    if not levels:
        return []
    floor = sorted(levels)[len(levels) // 10]
    threshold = max(floor + FLOOR_MARGIN_DB, MIN_LEVEL_DB)
    runs: list[tuple[int, int]] = []
    start: int | None = None
    for i, db in enumerate(levels):
        if db > threshold and start is None:
            start = i
        elif db <= threshold and start is not None:
            runs.append((start, i))
            start = None
    if start is not None:
        runs.append((start, len(levels)))
    merged: list[list[float]] = []
    for a, b in runs:
        s, e = a * FRAME_S, b * FRAME_S
        if merged and s - merged[-1][1] < min_silence:
            merged[-1][1] = e
        else:
            merged.append([s, e])
    total = len(pcm) / rate
    return [(max(0.0, s - PAD_S), min(total, e + PAD_S)) for s, e in merged if e - s >= MIN_SPEECH_S]


def _sample_bounds(span: Span, rate: int = RATE) -> tuple[int, int]:
    return round(span[0] * rate), round(span[1] * rate)


def span_duration(span: Span) -> float:
    a, b = _sample_bounds(span)
    return (b - a) / RATE


def write_clip(path: Path, pcm: array.array, span: Span) -> float:
    """Write one utterance as 16 kHz mono s16 wav and return its length in seconds."""
    a, b = _sample_bounds(span)
    chunk = pcm[a:b]
    if sys.byteorder == "big":
        chunk = array.array("h", chunk)
        chunk.byteswap()
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(chunk.tobytes())
    return (b - a) / RATE


def safe_stem(path: Path) -> str:
    return re.sub(r"[^A-Za-z0-9._-]", "-", path.stem)


def _print_timings(spans: list[Span]) -> None:
    print("index  start_s   end_s     length_s")
    for i, span in enumerate(spans, 1):
        print(f"{i:>5}  {span[0]:8.2f}  {span[1]:8.2f}  {span_duration(span):9.2f}")


def split_wake(recordings: list[Path], out: Path, min_silence: float) -> dict:
    wake = out / "wake"
    rejected_dir = wake / "rejected"
    clips: list[dict] = []
    counts: Counter = Counter()
    for recording in recordings:
        stem = safe_stem(recording)
        with tempfile.TemporaryDirectory() as work:
            pcm = load_pcm(recording, Path(work))
        spans = find_utterances(pcm, min_silence=min_silence)
        counts["utterances"] += len(spans)
        for n, span in enumerate(spans, 1):
            name = f"{stem}_{n}.wav"
            length = span_duration(span)
            if length < WAKE_MIN_S:
                counts["rejected_short"] += 1
                write_clip(rejected_dir / name, pcm, span)
                continue
            if length > WAKE_MAX_S:
                counts["rejected_long"] += 1
                write_clip(rejected_dir / name, pcm, span)
                continue
            counts["kept"] += 1
            write_clip(wake / name, pcm, span)
            clips.append({"file": f"wake/{name}", "text": WAKE_TEXT, "voice": VOICE,
                          "recording": stem, "duration_s": round(length, 3)})
    manifest = {"schema_version": 1, "mode": "wake", "counts": dict(counts), "clips": clips}
    wake.mkdir(parents=True, exist_ok=True)
    (wake / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    print(f"wake: {counts['utterances']} utterances; kept {counts['kept']}, rejected short (<{WAKE_MIN_S} s) "
          f"{counts['rejected_short']}, rejected long (>{WAKE_MAX_S} s) {counts['rejected_long']}")
    return manifest


def split_tereo(recording: Path, out: Path, words_path: Path, min_silence: float) -> int:
    words = json.loads(words_path.read_text())["words"]
    expected = 2 * len(words)
    with tempfile.TemporaryDirectory() as work:
        pcm = load_pcm(recording, Path(work))
    spans = find_utterances(pcm, min_silence=min_silence)
    if len(spans) != expected:
        _print_timings(spans)
        print(f"tereo: found {len(spans)} utterances, expected {expected} ({len(words)} words, each alone and in the "
              f"carrier). Nothing written. Fix the recording or the mapping, then rerun.", file=sys.stderr)
        return 2
    clips: list[dict] = []
    for i, span in enumerate(spans):
        word = words[i // 2]
        variant = ALONE if i % 2 == 0 else CARRIER
        file = f"{VOICE}/{word['id']}.wav" if variant == ALONE else f"{VOICE}/{word['id']}_carrier.wav"
        length = write_clip(out / file, pcm, span)
        clips.append({
            "file": file,
            "word_id": word["id"],
            "text": word["text"],
            "voice": VOICE,
            "variant": variant,
            "spoken": word["text"] if variant == ALONE else f"I said {word['text']}",
            "duration_s": round(length, 3),
        })
    manifest = {"schema_version": 1, "source": VOICE, "clips": clips}
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    print(f"tereo: wrote {len(clips)} clips for {len(words)} words to {out}")
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="mode", required=True)
    for name in ("wake", "tereo"):
        p = sub.add_parser(name)
        p.add_argument("--out", required=True, type=Path)
        p.add_argument("recordings", nargs="+", type=Path)
        p.add_argument("--min-silence", type=float, default=MIN_SILENCE_S,
                       help="silence in seconds that ends an utterance (default %(default)s)")
        if name == "tereo":
            p.add_argument("--words", type=Path, default=WORDS)
    args = ap.parse_args(argv)
    for rec in args.recordings:
        if not rec.is_file():
            raise SystemExit(f"no such recording: {rec}")
    if args.mode == "wake":
        split_wake(args.recordings, args.out, args.min_silence)
        return 0
    if len(args.recordings) != 1:
        raise SystemExit("tereo takes exactly one recording: the in-order te reo run")
    return split_tereo(args.recordings[0], args.out, args.words, args.min_silence)


if __name__ == "__main__":
    raise SystemExit(main())
