#!/usr/bin/env python3
"""Split long owner recordings into utterance clips (#2242, #2361).

Input is a phone recording in any format ffmpeg reads (m4a, mp3, flac, wav, ...). Every output clip is 16 kHz mono
signed 16-bit PCM wav.

Modes
  wake   One "Hey Jandal" per utterance. Writes <out>/wake/<recording>_<n>.wav and <out>/wake/manifest.json. Clips
         shorter than 0.6 s or longer than 2.5 s go to <out>/wake/rejected/ and are left out of the manifest. Lengths are
         the written clip lengths, padding included. Clips that touch the first or last frame of a recording also go to rejected/.
         --expect N (per recording) checks the utterance count; a recording
         that fails is skipped on its own (its timings are printed, nothing is written for it), the others are still
         written, and the script exits 2 naming the skipped files. If one recording fails the count, rerun it without
         --expect. The manifest accumulates: entries for recordings in this run replace their old entries, others stay.
         Double phrases and fragments pass the length filter, so the ASR gate (tiny.en, the #2236 rule) must run on the
         clips before any training.
  tereo  One recording that follows scripts/stt_te_reo_words.json in order, each word said twice: first alone, then in
         the carrier "I said <word>". The recording must hold exactly two utterances per word in the words file (one alone, one in the carrier) after edits. Utterance 2k is
         word k alone, utterance 2k+1 is word k in the carrier. Writes <out>/owner/<id>.wav (alone),
         <out>/owner/<id>_carrier.wav (carrier) and <out>/manifest.json, the #2361 schema that
         `stt_word_capture.py run --voices owner` reads, with `variant` and `spoken` added.
         Hand fixes, applied to the detected utterances (indices are the table printed on a mismatch):
           --merge 17+18   join utterances 17 through 18 into one (repeatable; ranges, not single pairs);
           --drop 12,40    remove utterances (comma list); merges are applied first, then drops, then the count check.
         Pair check: every carrier must be at least 0.2 s longer than its alone clip. Otherwise the table is printed and
         the script exits 2; --force writes anyway.
         If the count is still wrong, the script prints every utterance's timings and exits 2 without writing a clip.

Wake grouping (wake mode only): with --expect N the N-1 largest gaps between runs are the cuts; without it, a gap
  of at least --min-silence is a cut, and a group longer than 2.5 s is cut at its largest internal gap. Tereo keeps
  the 0.5 s silence rule.

Segmentation: energy-based voice activity, standard library only
  Frames are 30 ms. A span starts at a frame above max(floor + 12 dB, -62 dBFS), where floor is the 10th percentile of
  frame levels. It extends backward and forward while frames stay above max(floor + 6 dB, -68 dBFS), so a soft onset or
  tail is kept. Spans separated by less than --min-silence (default 0.5 s) are one utterance; 13 of the te reo items are
  multi-word phrases, so the gap must not split them. A span needs at least 0.15 s of voiced frames (zero-crossing rate
  below 0.25 and above the lower threshold), which drops breaths, TV bursts and other broadband noise. Each utterance is
  padded by 0.1 s on both sides; runs shorter than 0.1 s are dropped.

Usage
  split_owner_recordings.py wake  --out <dir> [--expect 10] <recording> [<recording> ...]
  split_owner_recordings.py tereo --out <dir> [--merge 17+18] [--drop 12,40] [--force] <recording>

--out must be outside the repository, or inside it and git-ignored; the script refuses anything else. Keep <dir> under
~/private-acoustic-fixtures. Clips, manifests and timings hold owner speech: never commit them, and never paste them into
an issue, PR or comment. Tests use synthetic audio only (scripts/tests/test_split_owner_recordings.py).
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
START_MARGIN_DB = 12.0
CONT_MARGIN_DB = 6.0
MIN_START_DB = -62.0
MIN_CONT_DB = -68.0
ZCR_VOICED = 0.25
VOICED_MIN_S = 0.15
PAD_S = 0.1
MIN_SPEECH_S = 0.1
MIN_SILENCE_S = 0.5
WAKE_MIN_S = 0.6
WAKE_MAX_S = 2.5
RUN_RANGE_DB = 30.0
PAIR_MIN_GAP_S = 0.2
WAKE_TEXT = "Hey Jandal"
VOICE = "owner"
ALONE, CARRIER = "alone", "carrier"
SCRIPT_DIR = Path(__file__).resolve().parent
WORDS = SCRIPT_DIR / "stt_te_reo_words.json"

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
    # Absolute path: a relative name containing a colon would be read by ffmpeg as a protocol.
    subprocess.run(
        ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", str(source.resolve()),
         "-ac", "1", "-ar", str(RATE), "-c:a", "pcm_s16le", str(converted)],
        check=True,
    )
    return _read_pcm(converted)


def frame_stats(pcm: array.array, rate: int = RATE) -> tuple[list[float], list[float]]:
    """Per 30 ms frame: level in dBFS and zero-crossing rate (crossings per sample)."""
    n = int(FRAME_S * rate)
    levels: list[float] = []
    zcrs: list[float] = []
    for i in range(0, len(pcm) - n + 1, n):
        seg = pcm[i:i + n]
        ms = sum(x * x for x in seg) / n
        levels.append(10.0 * math.log10(ms / (32768.0 ** 2) + 1e-12))
        crossings = sum(1 for a, b in zip(seg, seg[1:]) if (a < 0) != (b < 0))
        zcrs.append(crossings / n)
    return levels, zcrs


def find_frame_runs(levels: list[float], min_silence: float = MIN_SILENCE_S) -> list[tuple[int, int]]:
    """Merged runs as [first, end) frame indices, before the voiced and length checks.

    A global run is found with the global continuation level. Each global run then gets its own level,
    max(global, run peak - RUN_RANGE_DB), and is split wherever the frames fall below that level. So a reverb tail or a
    noisy pause that is above the global level but well below the phrase cannot bridge two phrases. min_silence 0
    returns the raw runs without bridging."""
    if not levels:
        return []
    n = len(levels)
    floor = sorted(levels)[n // 10]
    start_thr = max(floor + START_MARGIN_DB, MIN_START_DB)
    cont_thr = max(floor + CONT_MARGIN_DB, MIN_CONT_DB)
    above = [db > cont_thr for db in levels]
    global_runs: list[tuple[int, int]] = []
    i = 0
    while i < n:
        if not above[i]:
            i += 1
            continue
        a = i
        while i < n and above[i]:
            i += 1
        global_runs.append((a, i))
    runs: list[list[int]] = []
    for a, b in global_runs:
        local = max(cont_thr, max(levels[a:b]) - RUN_RANGE_DB)
        k = a
        while k < b:
            if levels[k] <= local:
                k += 1
                continue
            s0 = k
            while k < b and levels[k] > local:
                k += 1
            if max(levels[s0:k]) > start_thr:
                runs.append([s0, k])
    runs.sort()
    merged: list[list[int]] = []
    for a, b in runs:
        if merged and (a - merged[-1][1]) * FRAME_S < min_silence:
            merged[-1][1] = max(merged[-1][1], b)
        else:
            merged.append([a, b])
    return [(a, b) for a, b in merged]


def find_utterances(pcm: array.array, rate: int = RATE, min_silence: float = MIN_SILENCE_S,
                    stats: tuple[list[float], list[float]] | None = None) -> list[Span]:
    """Utterance spans in seconds, in order, after hysteresis, merging, the voiced check, padding and noise removal.

    `stats` is frame_stats(pcm), passed in when the caller already has it, so a recording is scanned once."""
    levels, zcrs = stats if stats is not None else frame_stats(pcm, rate)
    if not levels:
        return []
    floor = sorted(levels)[len(levels) // 10]
    cont_thr = max(floor + CONT_MARGIN_DB, MIN_CONT_DB)
    voiced_frames_min = round(VOICED_MIN_S / FRAME_S)
    total = len(pcm) / rate
    spans: list[Span] = []
    for a, b in find_frame_runs(levels, min_silence):
        if (b - a) * FRAME_S < MIN_SPEECH_S:
            continue
        voiced = sum(1 for k in range(a, b) if zcrs[k] < ZCR_VOICED and levels[k] > cont_thr)
        if voiced < voiced_frames_min:
            continue
        spans.append((max(0.0, a * FRAME_S - PAD_S), min(total, b * FRAME_S + PAD_S)))
    return spans


def find_wake_spans(pcm: array.array, expect: int | None, merge_gap: float = MIN_SILENCE_S,
                    stats: tuple[list[float], list[float]] | None = None) -> list[tuple[Span, bool]]:
    """Wake spans as (span, touches_edge). Raw runs are first filtered by the speech checks, then grouped:

    - expect N: cut at the N-1 largest gaps between runs (every gap when there are at most N runs).
    - no expect: a gap of at least merge_gap is a cut, and any group longer than WAKE_MAX_S is cut at its largest
      internal gap, until every group fits. A casual phrase with a 0.35 s pause stays one clip; a run of short pauses
      that is too long splits into its phrases.
    touches_edge is True when the speech starts on the first frame or runs to the last frame of the recording: the
    phrase may be cut off, so the caller flags it."""
    levels, zcrs = stats if stats is not None else frame_stats(pcm)
    if not levels:
        return []
    floor = sorted(levels)[len(levels) // 10]
    cont_thr = max(floor + CONT_MARGIN_DB, MIN_CONT_DB)
    voiced_frames_min = round(VOICED_MIN_S / FRAME_S)
    total = len(pcm) / RATE
    units: list[tuple[int, int]] = []
    for a, b in find_frame_runs(levels, min_silence=0.0):
        if (b - a) * FRAME_S < MIN_SPEECH_S:
            continue
        voiced = sum(1 for k in range(a, b) if zcrs[k] < ZCR_VOICED and levels[k] > cont_thr)
        if voiced < voiced_frames_min:
            continue
        units.append((a, b))
    if not units:
        return []
    gaps = [(units[i + 1][0] - units[i][1]) * FRAME_S for i in range(len(units) - 1)]

    if expect is not None:
        if len(units) > expect:
            keep = sorted(range(len(gaps)), key=lambda i: gaps[i], reverse=True)[:expect - 1]
            cuts = set(keep)
        else:
            cuts = set(range(len(gaps)))
        groups = _group_by_cuts(units, cuts)
    else:
        cuts = {i for i, g in enumerate(gaps) if g >= merge_gap}
        groups = []
        for g in _group_by_cuts(units, cuts):
            groups.extend(_split_long_group(g, units, gaps))

    out: list[tuple[Span, bool]] = []
    last = len(levels)
    for g in groups:
        a, b = g[0][0], g[-1][1]
        span = (max(0.0, a * FRAME_S - PAD_S), min(total, b * FRAME_S + PAD_S))
        out.append((span, a == 0 or b >= last))
    return out


def _group_by_cuts(units: list[tuple[int, int]], cuts: set[int]) -> list[list[tuple[int, int]]]:
    groups: list[list[tuple[int, int]]] = [[units[0]]]
    for i in range(1, len(units)):
        if (i - 1) in cuts:
            groups.append([units[i]])
        else:
            groups[-1].append(units[i])
    return groups


def _split_long_group(group: list[tuple[int, int]], units: list[tuple[int, int]],
                      gaps: list[float]) -> list[list[tuple[int, int]]]:
    length = (group[-1][1] - group[0][0]) * FRAME_S
    if length <= WAKE_MAX_S or len(group) == 1:
        return [group]
    first = units.index(group[0])
    internal = [first + k for k in range(len(group) - 1)]
    cut = max(internal, key=lambda i: gaps[i])
    left, right = group[: cut - first + 1], group[cut - first + 1:]
    return _split_long_group(left, units, gaps) + _split_long_group(right, units, gaps)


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


def check_stems_unique(recordings: list[Path]) -> None:
    seen: dict[str, Path] = {}
    for rec in recordings:
        stem = safe_stem(rec)
        if stem in seen:
            raise SystemExit(f"{rec} and {seen[stem]} both map to the name '{stem}'; rename one of them")
        seen[stem] = rec


def remove_stale(folder: Path, stem: str) -> None:
    """Delete this recording's earlier clips (<stem>_<n>.wav), so a rerun leaves no old utterance behind."""
    if not folder.is_dir():
        return
    pattern = re.compile(re.escape(stem) + r"_\d+\.wav")
    for p in folder.iterdir():
        if p.is_file() and pattern.fullmatch(p.name):
            p.unlink()


def check_out_location(out: Path) -> None:
    """Refuse an --out inside the repository unless git ignores it. Outside the repository is always fine."""
    top = subprocess.run(["git", "-C", str(SCRIPT_DIR), "rev-parse", "--show-toplevel"],
                         capture_output=True, text=True)
    if top.returncode != 0:
        return
    repo = Path(top.stdout.strip()).resolve()
    existing = out.absolute()
    while not existing.exists() and existing != existing.parent:
        existing = existing.parent
    target = existing.resolve() / out.absolute().relative_to(existing)
    if not target.is_relative_to(repo):
        return
    ignored = subprocess.run(["git", "-C", str(repo), "check-ignore", "-q", "--", str(target)])
    if ignored.returncode != 0:
        raise SystemExit(f"--out {target} is inside the repository and not git-ignored. Use a path under "
                         f"~/private-acoustic-fixtures, or add the path to .gitignore first.")


def print_timings(spans: list[Span]) -> None:
    print("index  start_s   end_s     length_s")
    for i, span in enumerate(spans, 1):
        print(f"{i:>5}  {span[0]:8.2f}  {span[1]:8.2f}  {span_duration(span):9.2f}")


def split_wake(recordings: list[Path], out: Path, min_silence: float,
               expect: int | None) -> tuple[dict, list[str]]:
    """Write the wake clips. Returns (manifest, skipped recording names).

    A recording whose utterance count differs from `expect`, or that ffmpeg cannot read, is skipped on its own: its
    timings are printed where there are any, nothing is written for it, and the others are still written. The manifest
    accumulates across runs: entries for the recordings in this run are replaced, and every other recording's entries
    are kept. A clip that touches the first or last frame of its recording is written to rejected/ and counted."""
    check_stems_unique(recordings)
    analysed: list[tuple[str, array.array, list[tuple[Span, bool]]]] = []
    skipped: list[str] = []
    for rec in recordings:
        try:
            with tempfile.TemporaryDirectory(dir=out) as work:
                pcm = load_pcm(rec, Path(work))
        except subprocess.CalledProcessError as e:
            print(f"{rec.name}: ffmpeg could not read it (exit {e.returncode}). Skipped; nothing written for it.")
            skipped.append(rec.name)
            continue
        found = find_wake_spans(pcm, expect, merge_gap=min_silence, stats=frame_stats(pcm))
        if expect is not None and len(found) != expect:
            print(f"{rec.name}: found {len(found)} utterances, expected {expect}. Skipped; nothing written for it.")
            print_timings([span for span, _ in found])
            skipped.append(rec.name)
            continue
        analysed.append((safe_stem(rec), pcm, found))

    wake = out / "wake"
    rejected_dir = wake / "rejected"
    wake.mkdir(parents=True, exist_ok=True)
    manifest_path = wake / "manifest.json"
    previous = json.loads(manifest_path.read_text()) if manifest_path.exists() else {}
    processed = {stem for stem, _, _ in analysed}
    recordings_meta: dict[str, dict] = {
        stem: meta for stem, meta in previous.get("recordings", {}).items() if stem not in processed
    }
    clips: list[dict] = [c for c in previous.get("clips", []) if c.get("recording") not in processed]

    for stem, pcm, found in analysed:
        remove_stale(wake, stem)
        remove_stale(rejected_dir, stem)
        counts: Counter = Counter({"utterances": len(found)})
        for n, (span, edge) in enumerate(found, 1):
            name = f"{stem}_{n}.wav"
            length = span_duration(span)
            if edge:
                counts["touches_edge"] += 1
                write_clip(rejected_dir / name, pcm, span)
                continue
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
        recordings_meta[stem] = dict(counts)
        print(f"{stem}: {counts['utterances']} utterances; kept {counts['kept']}, rejected short "
              f"(<{WAKE_MIN_S} s) {counts.get('rejected_short', 0)}, rejected long (>{WAKE_MAX_S} s) "
              f"{counts.get('rejected_long', 0)}, touches an edge {counts.get('touches_edge', 0)}")

    totals: Counter = Counter()
    for meta in recordings_meta.values():
        totals.update(meta)
    manifest = {"schema_version": 1, "mode": "wake", "counts": dict(totals),
                "recordings": recordings_meta, "clips": clips}
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    return manifest, skipped


def parse_merge(text: str) -> tuple[int, int]:
    m = re.fullmatch(r"\s*(\d+)\s*\+\s*(\d+)\s*", text)
    if not m or int(m.group(2)) <= int(m.group(1)):
        raise SystemExit(f"--merge {text!r}: use a range such as 17+18 (first+last, last greater than first)")
    return int(m.group(1)), int(m.group(2))


def parse_drop(text: str) -> list[int]:
    try:
        return [int(x) for x in text.split(",") if x.strip()]
    except ValueError:
        raise SystemExit(f"--drop {text!r}: use a comma list of utterance numbers such as 12,40")


def apply_edits(spans: list[Span], merges: list[tuple[int, int]], drops: list[int]) -> list[tuple[Span, tuple[int, ...]]]:
    """Apply merges, then drops, to the detected spans (1-based indices). Returns (span, source indices) per output."""
    n = len(spans)
    head: dict[int, int] = {}
    for a, b in merges:
        if not (1 <= a < b <= n):
            raise SystemExit(f"--merge {a}+{b}: utterances run 1..{n}")
        for k in range(a, b + 1):
            if k in head:
                raise SystemExit(f"--merge ranges overlap at utterance {k}")
            head[k] = a
    for k in drops:
        if not (1 <= k <= n):
            raise SystemExit(f"--drop {k}: utterances run 1..{n}")
        if k in head:
            raise SystemExit(f"utterance {k} is both merged and dropped")
    dropped = set(drops)
    out: list[tuple[Span, tuple[int, ...]]] = []
    k = 1
    while k <= n:
        if k in dropped:
            k += 1
            continue
        if head.get(k) == k:
            end = max(j for j, h in head.items() if h == k)
            out.append(((spans[k - 1][0], spans[end - 1][1]), tuple(range(k, end + 1))))
            k = end + 1
            continue
        out.append((spans[k - 1], (k,)))
        k += 1
    return out


def _source(indices: tuple[int, ...]) -> str:
    return f"{indices[0]}-{indices[-1]}" if len(indices) > 1 else str(indices[0])


def split_tereo(recording: Path, out: Path, words_path: Path, min_silence: float,
                merges: list[tuple[int, int]], drops: list[int], force: bool) -> int:
    words = json.loads(words_path.read_text())["words"]
    expected = 2 * len(words)
    with tempfile.TemporaryDirectory(dir=out) as work:
        pcm = load_pcm(recording, Path(work))
    detected = find_utterances(pcm, min_silence=min_silence)
    edited = apply_edits(detected, merges, drops)
    if len(edited) != expected:
        print("Detected utterances (the numbers --merge and --drop use):")
        print_timings(detected)
        print(f"tereo: {len(edited)} utterances after --merge/--drop, expected {expected} "
              f"({len(words)} words, each alone and in the carrier). Nothing written.", file=sys.stderr)
        return 2
    short_pairs = []
    for k in range(len(words)):
        alone, carrier = edited[2 * k], edited[2 * k + 1]
        if span_duration(carrier[0]) < span_duration(alone[0]) + PAIR_MIN_GAP_S:
            short_pairs.append(k)
    if short_pairs:
        print("Pair check failed: the carrier is not at least 0.2 s longer than its alone clip for these words:")
        print("word  alone(src)  alone_s  carrier(src)  carrier_s")
        for k in short_pairs:
            a, c = edited[2 * k], edited[2 * k + 1]
            print(f"{words[k]['id']}    {_source(a[1]):>10}  {span_duration(a[0]):7.2f}  "
                  f"{_source(c[1]):>12}  {span_duration(c[0]):9.2f}")
        if not force:
            print("Nothing written. Fix the edits (--merge, --drop) or pass --force to keep these pairs.", file=sys.stderr)
            return 2
        print("--force: writing anyway.", file=sys.stderr)
    clips: list[dict] = []
    for i, (span, _) in enumerate(edited):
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
        if name == "wake":
            p.add_argument("--expect", type=int, default=None,
                           help="utterances expected in each recording; a mismatch prints timings and exits 2")
        else:
            p.add_argument("--words", type=Path, default=WORDS)
            p.add_argument("--merge", action="append", default=[], metavar="A+B",
                           help="join detected utterances A through B (repeatable)")
            p.add_argument("--drop", default="", metavar="N,N", help="remove detected utterances by number")
            p.add_argument("--force", action="store_true", help="write even when a carrier is not 0.2 s longer")
    args = ap.parse_args(argv)
    for rec in args.recordings:
        if not rec.is_file():
            raise SystemExit(f"no such recording: {rec}")
    check_out_location(args.out)
    args.out.mkdir(parents=True, exist_ok=True)
    if args.mode == "wake":
        _, skipped = split_wake(args.recordings, args.out, args.min_silence, args.expect)
        if skipped:
            print(f"wake: skipped {len(skipped)} recording(s) that failed --expect: {', '.join(skipped)}. "
                  "Rerun them without --expect to inspect them.")
            return 2
        return 0
    if len(args.recordings) != 1:
        raise SystemExit("tereo takes exactly one recording: the in-order te reo run")
    merges = [parse_merge(m) for m in args.merge]
    drops = parse_drop(args.drop)
    return split_tereo(args.recordings[0], args.out, args.words, args.min_silence, merges, drops, args.force)


if __name__ == "__main__":
    raise SystemExit(main())
