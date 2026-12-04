#!/usr/bin/env python3
"""Synthetic te reo word clips for the #2285 word-level STT measurement.

Each word is spoken by two eSpeak NG voices (`mi` te reo Māori, `en` English) and written as
48 kHz mono PCM_16 WAV with 1.0 s of leading and trailing silence. Clips are SYNTHETIC and go to a
private output directory outside git; the manifest records voice, text and sha256 for each clip.

Usage: generate_te_reo_tts_clips.py <out_dir>
"""
from __future__ import annotations

import hashlib
import json
import math
import struct
import subprocess
import sys
import tempfile
import wave
from pathlib import Path

RATE = 48000
LEAD_S = 1.0
TAIL_S = 1.0
VOICES = {"mi": "espeak-ng -v mi", "en": "espeak-ng -v en-gb"}
WORDS = Path(__file__).with_name("stt_te_reo_words.json")


def read_mono(path: Path) -> tuple[list[float], int]:
    with wave.open(str(path), "rb") as w:
        rate, n, ch, width = w.getframerate(), w.getnframes(), w.getnchannels(), w.getsampwidth()
        raw = w.readframes(n)
    fmt = {1: "b", 2: "h"}[width]
    samples = struct.unpack("<%d%s" % (n * ch, fmt), raw) if width == 2 else [b - 128 for b in raw]
    scale = 32768.0 if width == 2 else 128.0
    mono = [sum(samples[i * ch:(i + 1) * ch]) / ch / scale for i in range(n)]
    return mono, rate


def resample(x: list[float], src: int, dst: int) -> list[float]:
    if src == dst:
        return x
    out_n = int(len(x) * dst / src)
    out = []
    for i in range(out_n):
        pos = i * src / dst
        j = int(pos)
        frac = pos - j
        a = x[j]
        b = x[j + 1] if j + 1 < len(x) else a
        out.append(a + (b - a) * frac)
    return out


def write_wav(path: Path, x: list[float]) -> None:
    pad = [0.0] * int(LEAD_S * RATE)
    tail = [0.0] * int(TAIL_S * RATE)
    frames = pad + x + tail
    peak = max(1e-9, max(abs(v) for v in frames))
    gain = min(1.0, 0.8 / peak)
    data = b"".join(struct.pack("<h", max(-32767, min(32767, int(v * gain * 32767)))) for v in frames)
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(data)


def main() -> int:
    out = Path(sys.argv[1]).resolve()
    words = json.loads(WORDS.read_text())["words"]
    manifest = {"schema_version": 1, "issue": 2285, "synthetic": True, "clips": []}
    with tempfile.TemporaryDirectory() as tmp:
        for voice, cmd in VOICES.items():
            for word in words:
                raw = Path(tmp) / f"{voice}_{word['id']}.wav"
                subprocess.run([*cmd.split(), "-s", "140", "-w", str(raw), word["text"]], check=True)
                mono, rate = read_mono(raw)
                mono = resample(mono, rate, RATE)
                dst = out / voice / f"{word['id']}.wav"
                write_wav(dst, mono)
                manifest["clips"].append({
                    "file": f"{voice}/{word['id']}.wav",
                    "word_id": word["id"],
                    "text": word["text"],
                    "voice": cmd,
                    "sha256": hashlib.sha256(dst.read_bytes()).hexdigest(),
                })
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    print(f"wrote {len(manifest['clips'])} clips to {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
