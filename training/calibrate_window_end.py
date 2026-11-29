#!/usr/bin/env python3
"""Calibrate the audio time at which each openWakeWord feature row is complete (#1669 labelling).

train_v5.py labels a window positive when its end is near the wake token's end, using
window_end_s() = FEATURE_HOP_S * (s + WINDOW). This script checks that mapping with the app's own
models, streaming 80 ms chunks as the app does:

  1. Stream silence and record which feature row is first changed by a 10 ms burst at time t0.
  2. Sweep t0 in 10 ms steps. The first changed row steps up where the burst crosses a row's end.
  3. Print each step as (burst time, row, row end = 0.08 * (row + 1)).

Observed: the first changed row steps 11 -> 12 for bursts between 0.94 and 0.95 s (row 11 ends at 0.96 s),
12 -> 13 between 1.02 and 1.03 s (row 12 ends at 1.04 s). A row sees a burst that starts up to ~15 ms
before its end, so the row-end estimate is good to about 20 ms, well inside POS_LABEL_TOL_S.

Usage: training/venv/bin/python training/calibrate_window_end.py
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
from openwakeword.utils import AudioFeatures

SR = 16_000
CHUNK = 1280  # 80 ms, the app's streaming chunk
HOP_S = CHUNK / SR
SECONDS = 4
ASSETS = Path(__file__).resolve().parent.parent / "app/src/main/assets/models/wakeword"


def stream_rows(af: AudioFeatures, x: np.ndarray) -> list[np.ndarray]:
    """Feature buffer snapshot after each 80 ms chunk."""
    x = np.clip(x * 32768.0, -32768.0, 32767.0).astype(np.float32)
    af.reset()
    af.feature_buffer = np.zeros((0, 96), dtype=np.float32)
    snaps = []
    for i in range(0, len(x), CHUNK):
        af._streaming_features(x[i : i + CHUNK])
        snaps.append(np.array(af.feature_buffer, copy=True))
    return snaps


def first_changed_row(af: AudioFeatures, base: list[np.ndarray], burst: np.ndarray, t0: float) -> int | None:
    x = np.zeros(SECONDS * SR, dtype=np.float32)
    s0 = int(round(t0 * SR))
    x[s0 : s0 + len(burst)] = burst
    for k, snap in enumerate(stream_rows(af, x)):
        m = min(len(snap), len(base[k]))
        if m == 0:
            continue
        changed = np.nonzero(np.abs(snap[:m] - base[k][:m]).max(axis=1) > 1e-4)[0]
        if len(changed):
            return int(changed[0])
    return None


def main() -> None:
    af = AudioFeatures(melspec_model_path=str(ASSETS / "melspectrogram.onnx"),
                       embedding_model_path=str(ASSETS / "embedding_model.onnx"))
    base = stream_rows(af, np.zeros(SECONDS * SR, dtype=np.float32))
    burst = (np.random.default_rng(0).standard_normal(160) * 0.5).astype(np.float32)
    prev = None
    print("burst_s  first_changed_row  row_end_s")
    for t0 in np.arange(0.90, 1.12, 0.01):
        row = first_changed_row(af, base, burst, float(t0))
        if row != prev:
            print(f"{t0:7.3f}  {row!s:>17}  {HOP_S * (row + 1) if row is not None else float('nan'):9.2f}")
            prev = row


if __name__ == "__main__":
    main()
