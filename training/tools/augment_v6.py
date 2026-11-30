"""v6 positive augmentation (private; never committed). Each original positive gets three variants:

  __augR   synthetic room reverb: exponential-decay noise RIR, RT60 0.2-0.7 s (not MIT RIR; not licensed data)
  __augN   background noise mixed at a random SNR from {20, 10, 5} dB. Noise pool: MUSAN noise/music/speech
           and Speech Commands _background_noise_ (both CC BY 4.0).
  __augB   gain +-6 dB plus phone-mic band-limit (4th-order Butterworth 300-3400 Hz)

Every variant goes through the same tiny.en gate as the originals (judge_positive). Holdout voices are skipped.
Output lands next to its source clip. Logs one JSON row per variant to logs/v6-aug.jsonl.
"""
import json
import pathlib
import random
import sys
import time

import numpy as np
import soundfile as sf
from scipy.signal import butter, fftconvolve, sosfilt

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from common import ASR, ROOT, SR, judge_positive, to_16k_mono

LOG = ROOT / "logs" / "v6-aug.jsonl"
PEAK = 0.9
HOLDOUT = {"piper/en_GB-aru-medium", "kokoro-82m/bm_lewis"}


def noise_pool() -> list[pathlib.Path]:
    neg = ROOT / "negatives-clean"
    files = [p for p in sorted((neg / "musan").rglob("*.wav")) if {"noise", "music", "speech"} & set(p.parts)]
    files += sorted((neg / "speech_commands" / "_background_noise_").glob("*.wav"))
    if not files:
        raise SystemExit("no noise pool: MUSAN and Speech Commands background noise missing")
    return files


def load16(path: pathlib.Path) -> np.ndarray:
    x, sr = sf.read(str(path), dtype="float32", always_2d=False)
    return to_16k_mono(x, sr)


def peak_norm(y: np.ndarray) -> np.ndarray:
    m = float(np.max(np.abs(y))) or 1.0
    return (y * (PEAK / m)).astype(np.float32)


def reverb(x: np.ndarray, rng: random.Random, nrng: np.random.Generator) -> np.ndarray:
    rt60 = rng.uniform(0.2, 0.7)
    n = int(0.6 * SR)
    t = np.arange(n) / SR
    rir = nrng.standard_normal(n).astype(np.float32) * np.exp(-6.9 * t / rt60)
    rir[0] = 1.0
    rir /= np.sqrt(np.sum(rir ** 2)) + 1e-9
    y = fftconvolve(x, rir)[: len(x)]
    return peak_norm(y)


def mix_noise(x: np.ndarray, snr_db: float, pool: list[pathlib.Path], rng: random.Random) -> np.ndarray:
    n = np.zeros(0, dtype=np.float32)
    while len(n) < len(x):
        n = np.concatenate([n, load16(rng.choice(pool))])
    start = rng.randrange(0, len(n) - len(x) + 1)
    n = n[start : start + len(x)]
    rx = np.sqrt(np.mean(x ** 2)) + 1e-9
    rn = np.sqrt(np.mean(n ** 2)) + 1e-9
    y = x + n * (rx / (rn * 10 ** (snr_db / 20)))
    return peak_norm(y)


def bandlimit_gain(x: np.ndarray, rng: random.Random) -> np.ndarray:
    sos = butter(4, [300, 3400], btype="bandpass", fs=SR, output="sos")
    y = sosfilt(sos, x) * 10 ** (rng.uniform(-6, 6) / 20)
    return peak_norm(y)


def log_row(row: dict) -> None:
    LOG.parent.mkdir(parents=True, exist_ok=True)
    with LOG.open("a") as fh:
        fh.write(json.dumps(row) + "\n")


def originals() -> list[pathlib.Path]:
    out = []
    for path in sorted((ROOT / "positives").rglob("*.wav")):
        rel = path.relative_to(ROOT / "positives")
        key = "/".join(rel.parts[:2])
        if key in HOLDOUT or "__aug" in path.name:
            continue
        out.append(path)
    return out


def done_keys() -> set[tuple[str, str, str]]:
    """(key, src, kind) already judged in LOG, so a rerun only augments originals not yet covered."""
    if not LOG.exists():
        return set()
    with LOG.open() as fh:
        return {(r["key"], r["src"], r["kind"]) for r in map(json.loads, fh)}


def main() -> None:
    rng = random.Random(6)
    nrng = np.random.default_rng(6)
    pool = noise_pool()
    print(f"noise pool files={len(pool)}", flush=True)
    asr = ASR()
    done = done_keys()
    srcs = originals()
    print(f"originals={len(srcs)}", flush=True)
    kinds = ["R", "N", "B"]
    t0 = time.time()
    for k, src in enumerate(srcs):
        out_stem = src.with_suffix("")
        key = "/".join(src.relative_to(ROOT / "positives").parts[:2])
        todo = [kd for kd in kinds if (key, src.name, kd) not in done]
        if not todo:
            continue
        x = load16(src)
        for kind in todo:
            snr = rng.choice([20, 10, 5]) if kind == "N" else None
            if kind == "R":
                y = reverb(x, rng, nrng)
            elif kind == "N":
                y = mix_noise(x, snr, pool, rng)
            else:
                y = bandlimit_gain(x, rng)
            ok, reason = judge_positive(asr.transcribe(y))
            dst = out_stem.parent / f"{out_stem.name}__aug{kind}{'' if snr is None else snr}.wav"
            if ok:
                sf.write(str(dst), y, SR, subtype="PCM_16")
            log_row({"src": src.name, "kind": kind, "snr": snr, "keep": ok, "reason": reason,
                     "dst_written": ok, "key": "/".join(src.relative_to(ROOT / "positives").parts[:2])})
        if (k + 1) % 25 == 0:
            print(f"  {k + 1}/{len(srcs)} originals augmented ({time.time() - t0:.0f} s)", flush=True)
    print("aug done", flush=True)


if __name__ == "__main__":
    main()
