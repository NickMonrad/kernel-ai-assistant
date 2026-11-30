#!/usr/bin/env python3
"""
Hey Jandal Stage 3 retrain with a hard-negative stage (#1669).

This is our implementation of the hard-negative fine-tuning step described in the #1669 issue. The
upstream openWakeWord 0.6.0 package has no such stage; see docs/evidence/wake-retrain-v5/README.md.

Steps:
  1. Positives: each clip is trimmed of trailing silence, left-padded with faint noise (to 3 s, and further so the
     token ends at or after 1.28 s, the first window's end), and
     embedded with openWakeWord's own AudioFeatures (the Stage 1/2 models in the app assets). A window
     is positive only if its end lies within POS_LABEL_TOL_S (0.10 s) of the end of the "Jandal" token.
     That end comes from word timestamps that training/word_timings.py writes beside each clip
     (<clip>.words.json). Other windows of a positive clip are dropped, not labelled negative: the
     audio after the wake token is command speech, and the detector is only asked to fire at the wake
     word's end. Clips with no confident "Jandal" timestamp are excluded and counted in metrics.json.
  2. Negatives: random windows from the ACAV100M feature set (CC BY-NC-SA 4.0, see training/wakeword/README.md). A 10%
     holdout split of the ACAV rows is never trained on.
  3. Base model: openwakeword.train.Model (layer_dim=32, n_blocks=1), the same graph as the bundled
     hey_jandal.onnx. Balanced sampling: 64 positives and 448 negatives per step.
  4. Hard negatives: score every ACAV train row with the base model, keep the top-K windows. Add
     the adversarial near-miss windows from --adversarial_root (all windows are negatives).
  5. Fine-tune from the base weights on the augmented negative pool.
  6. Report false accepts per 1M holdout windows at each threshold, and recall and near-miss false
     accepts on held-out voices (--holdout_voices, a holdout of speakers in both positives and
     near-miss negatives).
  7. Export to ONNX with the bundled I/O ([batch,16,96] -> [batch,1]) and verify against onnxruntime.

Inputs are private and stay outside git (positives and adversarial clips under
~/private-acoustic-fixtures/wake-v5/). Outputs go to training/wakeword/output-v5/ (gitignored).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import time
from collections import Counter
from pathlib import Path

import numpy as np
import soundfile as sf
import torch

from openwakeword.train import Model as OWWModel
from openwakeword.utils import AudioFeatures

from word_timings import MIN_PROB as WAKE_MIN_PROB
from word_timings import find_wake_end, sidecar

SR = 16_000
WINDOW = 16          # embedding frames per classifier window (EMBEDDING_FRAMES)
FEATURE_HOP_S = 0.08  # one openWakeWord feature row per 80 ms of audio (one 1280-sample chunk)
MIN_SAMPLES = 3 * SR
TRAIL_KEEP = int(0.2 * SR)
FRAME_10MS = 160
ACTIVE_DBFS = -45.0
PAD_NOISE = 1e-3
POS_LABEL_TOL_S = 0.10  # a window is positive if its end is within this of the wake token end
THRESHOLDS = [round(t, 2) for t in np.arange(0.50, 0.96, 0.05)]

# Piper speakers used as the eval voices (docs/evidence/wake-verifier/harness/gen_piper.py), held out
# from positives and near-miss negatives by speaker, so every checkpoint of them is out.
EVAL_VOICE_HOLDOUT = [
    "piper/en_GB-cori-*",
    "piper/en_GB-alan-*",
    "piper/en_GB-jenny_dioco-*",
    "piper/en_US-lessac-*",
    "piper/en_US-ryan-*",
]
DEFAULT_HOLDOUT = [*EVAL_VOICE_HOLDOUT, "piper/en_GB-aru-medium", "kokoro-82m/bm_lewis"]
# Voices whose licence could not be traced to a source are excluded from positives and near-miss negatives.
# piper/en_US-amy-medium: mimic3-voices lists no amy entry; the model card points only to that repo.
UNTRACED_VOICES = ["piper/en_US-amy-medium"]


def window_end_s(n_windows: int) -> np.ndarray:
    """End time (clip timeline) of each window: window s ends with feature row s + WINDOW - 1.

    Feature row r is complete at (r + 1) * FEATURE_HOP_S (calibrated with 80 ms chunks,
    training/calibrate_window_end.py), so window s ends at FEATURE_HOP_S * (s + WINDOW).
    """
    return FEATURE_HOP_S * (np.arange(n_windows) + WINDOW)


def wake_window_mask(n_windows: int, wake_end_s: float, tol_s: float = POS_LABEL_TOL_S) -> np.ndarray:
    """True for windows whose end lies within tol_s of the wake token end (padded clip timeline)."""
    return np.abs(window_end_s(n_windows) - wake_end_s) <= tol_s + 1e-9


def load_clip(path: Path) -> np.ndarray:
    x, sr = sf.read(str(path), dtype="float32", always_2d=False)
    if sr != SR:
        raise ValueError(f"{path}: sample rate {sr}, expected {SR}")
    if x.ndim > 1:
        x = x.mean(axis=1)
    return x


def trim_trailing(x: np.ndarray) -> np.ndarray:
    """Cut trailing silence, keeping TRAIL_KEEP seconds after the last active 10 ms frame."""
    n = len(x) // FRAME_10MS * FRAME_10MS
    if n == 0:
        return x
    rms = np.sqrt((x[:n].reshape(-1, FRAME_10MS) ** 2).mean(axis=1) + 1e-12)
    active = np.nonzero(rms > 10 ** (ACTIVE_DBFS / 20))[0]
    if len(active) == 0:
        return x
    end = min(len(x), (int(active[-1]) + 1) * FRAME_10MS + TRAIL_KEEP)
    return x[:end]


def pad_clip(x: np.ndarray, rng: np.random.Generator, lead_s: float = 0.0) -> np.ndarray:
    """Left-pad with faint noise: to at least 3 s, and by lead_s seconds if that is longer."""
    pad = max(MIN_SAMPLES - len(x), int(round(lead_s * SR)))
    if pad <= 0:
        return x
    return np.concatenate([rng.standard_normal(pad).astype(np.float32) * PAD_NOISE, x])


class Embedder:
    """openWakeWord's Stage 1/2 features; one instance, reset between clips."""

    def __init__(self, mel: Path, emb: Path):
        self.af = AudioFeatures(melspec_model_path=str(mel), embedding_model_path=str(emb))

    def windows(self, x: np.ndarray) -> np.ndarray:
        """All sliding windows of x as [n, WINDOW, 96] float16; window s ends with feature row s+WINDOW-1."""
        x = np.clip(x * 32768.0, -32768.0, 32767.0).astype(np.float32)  # openwakeword expects int16-scale samples
        af = self.af
        af.reset()
        af.feature_buffer = np.zeros((0, 96), dtype=np.float32)
        af._streaming_features(x)
        feats = np.array(af.get_features(n_feature_frames=len(af.feature_buffer), start_ndx=0)).squeeze(0)
        n_windows = len(feats) - WINDOW + 1
        if n_windows <= 0:
            return np.zeros((0, WINDOW, 96), dtype=np.float16)
        return np.stack([feats[s : s + WINDOW] for s in range(n_windows)]).astype(np.float16)


def wake_timing(path: Path, min_prob: float) -> dict:
    """Wake-token timing for a positive clip. Missing timings are a hard error, not a silent exclusion."""
    side = sidecar(path)
    if not side.exists():
        raise SystemExit(f"no word timings for {path}; run training/word_timings.py on the positives root first")
    return find_wake_end(json.loads(side.read_text())["words"], min_prob)


def embed_positives(embedder: Embedder, paths: list[Path], root: Path, rng: np.random.Generator,
                    min_prob: float) -> tuple[np.ndarray, list[str], Counter]:
    """Windows whose end is within POS_LABEL_TOL_S of the wake token end; excluded clips are counted by reason."""
    chunks, names, excluded = [], [], Counter()
    for path in paths:
        timing = wake_timing(path, min_prob)
        if timing["status"] != "ok":
            excluded[timing["status"]] += 1
            continue
        try:
            x_trim = trim_trailing(load_clip(path))
        except Exception as exc:  # noqa: BLE001 - reported below and counted
            print(f"    SKIP {path}: {exc}", flush=True)
            excluded["unreadable"] += 1
            continue
        # The first window ends at WINDOW * FEATURE_HOP_S; a token that ends earlier has no window in tolerance.
        lead_s = max(0.0, FEATURE_HOP_S * WINDOW - timing["wake_end"])
        x = pad_clip(x_trim, rng, lead_s)
        pad_s = (len(x) - len(x_trim)) / SR
        w_all = embedder.windows(x)
        keep = wake_window_mask(len(w_all), timing["wake_end"] + pad_s)
        if not keep.any():
            excluded["no_window"] += 1
            continue
        chunks.append(w_all[keep])
        names.append(str(path.relative_to(root)))
    if not chunks:
        return np.zeros((0, WINDOW, 96), np.float16), names, excluded
    return np.concatenate(chunks), names, excluded


def embed_negatives(embedder: Embedder, paths: list[Path], root: Path, rng: np.random.Generator,
                    stride: int = 1) -> tuple[np.ndarray, list[str]]:
    """Every window of each clip is a negative. stride keeps every Nth window."""
    chunks, names = [], []
    for path in paths:
        try:
            x = pad_clip(trim_trailing(load_clip(path)), rng)
        except Exception as exc:  # noqa: BLE001 - report and skip, count reported below
            print(f"    SKIP {path}: {exc}", flush=True)
            continue
        w = embedder.windows(x)[::stride]
        if len(w):
            chunks.append(w)
            names.append(str(path.relative_to(root)))
    if not chunks:
        return np.zeros((0, WINDOW, 96), np.float16), names
    return np.concatenate(chunks), names


def embed_dir(embedder: Embedder, root: Path, rng: np.random.Generator, stride: int = 1,
              max_files: int = 0) -> tuple[np.ndarray, list[str]]:
    """All wav/flac under root. max_files > 0 takes a random subset (rng-seeded) to bound memory."""
    paths = sorted([*root.rglob("*.wav"), *root.rglob("*.flac")])
    if max_files and len(paths) > max_files:
        idx = np.sort(rng.choice(len(paths), size=max_files, replace=False))
        paths = [paths[i] for i in idx]
    return embed_negatives(embedder, paths, root, rng, stride)


def select_positives(root: Path, includes: list[str], excludes: list[str]) -> dict[str, list[Path]]:
    """Group positive clips by engine/voice. includes are globs under root; excludes are substrings of the relative path."""
    found: dict[str, set[Path]] = {}
    for pattern in includes:
        for path in root.glob(pattern):
            rel = path.relative_to(root)
            if not path.is_file() or any(s in str(rel) for s in excludes):
                continue
            found.setdefault("/".join(rel.parts[:2]), set()).add(path)
    return {k: sorted(v) for k, v in sorted(found.items())}


def select_files(root: Path, includes: list[str], excludes: list[str]) -> list[Path]:
    """Files under root: matching any include glob (all wav/flac if no includes), minus any whose relative path contains an exclude substring."""
    if includes:
        found = {p for pattern in includes for p in root.glob(pattern)}
    else:
        found = {*root.rglob("*.wav"), *root.rglob("*.flac")}
    return sorted(p for p in found
                  if p.is_file() and not any(s in str(p.relative_to(root)) for s in excludes))


def resolve_holdout(patterns: list[str], roots: list[Path]) -> set[str]:
    """Expand engine/voice glob patterns to the dirs under the roots they hold out.

    A pattern that matches no engine/voice dir in any root is an error: a typo must not silently
    leave a voice in training.
    """
    held: set[str] = set()
    for pattern in patterns:
        hits = set()
        for root in roots:
            for d in root.glob(pattern):
                if d.is_dir():
                    hits.add(str(d.relative_to(root)))
        if not hits:
            where = ", ".join(str(r) for r in roots)
            raise SystemExit(f"--holdout_voices {pattern!r} matches no engine/voice dir under {where}")
        held |= hits
    return held


def make_model(device: torch.device) -> OWWModel:
    m = OWWModel(n_classes=1, input_shape=(WINDOW, 96), model_type="dnn", layer_dim=32, n_blocks=1)
    m.model.to(device)
    return m


def predict(net: torch.nn.Module, X: np.ndarray, device: torch.device, batch: int = 65536) -> np.ndarray:
    net.eval()
    out = np.empty(len(X), dtype=np.float32)
    with torch.no_grad():
        for i in range(0, len(X), batch):
            xb = torch.from_numpy(X[i : i + batch].astype(np.float32)).to(device)
            out[i : i + batch] = net(xb).squeeze(1).cpu().numpy()
    return out


def train_balanced(net, pos: np.ndarray, neg_pools: list[tuple[np.ndarray, float]], steps: int,
                   lr: float, device: torch.device, rng: np.random.Generator, log: list[str]) -> None:
    """Each step: 64 positives plus 448 negatives drawn from the pools with the given shares."""
    net.train()
    opt = torch.optim.Adam(net.parameters(), lr=lr)
    loss_fn = torch.nn.BCELoss()
    shares = np.array([s for _, s in neg_pools], dtype=np.float64)
    shares = shares / shares.sum()
    n_pos, n_neg = 64, 448
    for step in range(steps):
        pi = rng.integers(0, len(pos), size=n_pos)
        counts = rng.multinomial(n_neg, shares)
        parts = [pos[pi]]
        labels = [np.ones(n_pos, dtype=np.float32)]
        for (pool, _), k in zip(neg_pools, counts):
            if k:
                parts.append(pool[rng.integers(0, len(pool), size=k)])
                labels.append(np.zeros(k, dtype=np.float32))
        xb = torch.from_numpy(np.concatenate(parts).astype(np.float32)).to(device)
        yb = torch.from_numpy(np.concatenate(labels)).to(device).unsqueeze(1)
        opt.zero_grad()
        loss = loss_fn(net(xb), yb)
        loss.backward()
        opt.step()
        if (step + 1) % max(1, steps // 10) == 0:
            msg = f"    step {step + 1}/{steps} loss={loss.item():.4f}"
            print(msg, flush=True)
            log.append(msg)


def cap_negative_pool(pool: np.ndarray, n_pos: int, ratio: float, seed: int) -> np.ndarray:
    """Subsample a negative pool to at most ratio * n_pos windows; ratio <= 0 disables the cap."""
    limit = int(ratio * n_pos)
    if ratio <= 0 or len(pool) <= limit:
        return pool
    keep = np.sort(np.random.default_rng(seed).choice(len(pool), size=limit, replace=False))
    return pool[keep]


def fp_table(scores: np.ndarray) -> dict[str, float]:
    return {f"{t:.2f}": float((scores >= t).sum()) * 1e6 / len(scores) for t in THRESHOLDS}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--positives_root", type=Path, required=True,
                    help="positives/<engine>/<voice>/*.wav (private); each clip needs <clip>.words.json (training/word_timings.py)")
    ap.add_argument("--positive_include", nargs="+", default=["*/*/*.wav"],
                    help="glob(s) under positives_root selecting clips (used by ablation configs)")
    ap.add_argument("--positive_exclude", nargs="*", default=[],
                    help="substrings of the path relative to positives_root; matching clips are dropped")
    ap.add_argument("--wake_min_prob", type=float, default=WAKE_MIN_PROB,
                    help="minimum probability of the wake token (word timings); below it the clip is excluded and counted")
    ap.add_argument("--holdout_voices", nargs="*", default=DEFAULT_HOLDOUT,
                    help="engine/voice glob patterns held out of training (positives and near-miss negatives); "
                         "each must match a dir under positives_root or adversarial_root, or the run fails. "
                         "Example: kokoro-82m/bm_lewis piper/en_GB-cori-*")
    ap.add_argument("--adversarial_root", type=Path, default=None,
                    help="optional negatives_adversarial/<engine>/<voice>/*.wav (private); absent = no near-miss pool")
    ap.add_argument("--adversarial_include", nargs="*", default=[],
                    help="glob(s) under adversarial_root selecting near-miss clips (default: all)")
    ap.add_argument("--adversarial_exclude", nargs="*", default=[],
                    help="substrings of the path relative to adversarial_root; matching clips are dropped")
    ap.add_argument("--adv_max_ratio", type=float, default=10.0,
                    help="cap adversarial windows at this multiple of the positive windows (0 = no cap)")
    ap.add_argument("--acav", type=Path, required=True,
                    help="openwakeword_features_ACAV100M_2000_hrs_16bit.npy (float16, (N,16,96))")
    ap.add_argument("--assets", type=Path, default=Path("app/src/main/assets/models/wakeword"))
    ap.add_argument("--out", type=Path, default=Path("training/wakeword/output-v5"))
    ap.add_argument("--neg_train", type=int, default=500_000, help="ACAV windows sampled for training")
    ap.add_argument("--hard_k", type=int, default=20_000, help="hard-negative windows kept from mining")
    ap.add_argument("--clean_root", type=Path, nargs="*", default=[],
                    help="optional dirs of 16 kHz WAV/FLAC negatives (e.g. LibriSpeech, Speech Commands, MUSAN); every window is a negative")
    ap.add_argument("--clean_stride", type=int, default=4, help="keep every Nth window of clean negatives")
    ap.add_argument("--clean_max_files", type=int, default=0, help="per clean root, random subset of files (0 = all)")
    ap.add_argument("--base_steps", type=int, default=6000)
    ap.add_argument("--ft_steps", type=int, default=4000)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--device", default="cpu", help="cpu by default: ROCm kernels stalled on this box (see training README)")
    args = ap.parse_args()

    t0 = time.time()
    rng = np.random.default_rng(args.seed)
    torch.manual_seed(args.seed)
    device = torch.device(args.device)
    args.out.mkdir(parents=True, exist_ok=True)
    log: list[str] = [f"device={device}"]
    print(f"device={device}", flush=True)

    # Resolve the holdout first: an unknown key fails before any audio is read.
    roots = [args.positives_root] + ([args.adversarial_root] if args.adversarial_root else [])
    held = resolve_holdout(args.holdout_voices, roots)
    print(f"holdout dirs ({len(held)}): {sorted(held)}", flush=True)

    mel, emb = args.assets / "melspectrogram.onnx", args.assets / "embedding_model.onnx"
    embedder = Embedder(mel, emb)

    # 1. Positives, with held-out voices split out.
    print("== positives", flush=True)
    pos_all, pos_names, pos_hold, hold_names = [], [], [], []
    excluded_pos: Counter = Counter()
    for key, paths in select_positives(args.positives_root, args.positive_include, args.positive_exclude + UNTRACED_VOICES).items():
        w, names, excl = embed_positives(embedder, paths, args.positives_root, rng, args.wake_min_prob)
        excluded_pos.update(excl)
        if key in held:
            pos_hold.append(w)
            hold_names.append(key)
        else:
            pos_all.append(w)
            pos_names.extend(names)
    if not pos_all:
        raise SystemExit("no training positives")
    pos = np.concatenate(pos_all)
    pos_hold_w = np.concatenate(pos_hold) if pos_hold else np.zeros((0, WINDOW, 96), np.float16)
    print(f"  train positive windows={len(pos)} from {len(pos_names)} clips; "
          f"held-out windows={len(pos_hold_w)} voices={hold_names}; excluded clips={dict(excluded_pos)}", flush=True)

    # 2. Adversarial negatives: every window is a negative. Held-out voices are kept for evaluation.
    print("== adversarial negatives", flush=True)
    adv_held_w = np.zeros((0, WINDOW, 96), np.float16)
    if args.adversarial_root is not None:
        adv_paths = select_files(args.adversarial_root, args.adversarial_include, args.adversarial_exclude + UNTRACED_VOICES)
        is_held = {p: "/".join(p.relative_to(args.adversarial_root).parts[:2]) in held for p in adv_paths}
        adv_train_paths = [p for p in adv_paths if not is_held[p]]
        adv_held_paths = [p for p in adv_paths if is_held[p]]
        adv, adv_names = embed_negatives(embedder, adv_train_paths, args.adversarial_root, rng)
        if adv_held_paths:
            adv_held_w, _ = embed_negatives(embedder, adv_held_paths, args.adversarial_root, rng)
    else:
        adv, adv_names = np.zeros((0, WINDOW, 96), np.float16), []
        adv_held_paths = []
    adv_before_cap = len(adv)
    adv = cap_negative_pool(adv, len(pos), args.adv_max_ratio, args.seed + 1)
    print(f"  adversarial windows={len(adv)} from {len(adv_names)} clips; "
          f"held-out near-miss clips={len(adv_held_paths)} windows={len(adv_held_w)}", flush=True)

    # 2b. Clean negatives: every window is a negative; every Nth kept, optional per-root file cap.
    clean_parts, clean_names = [], []
    for root in args.clean_root:
        print(f"== clean negatives: {root}", flush=True)
        w, names = embed_dir(embedder, root, rng, args.clean_stride, args.clean_max_files)
        clean_parts.append(w)
        clean_names.extend(names)
    clean = np.concatenate(clean_parts) if clean_parts else np.zeros((0, WINDOW, 96), np.float16)
    print(f"  clean windows={len(clean)} from {len(clean_names)} files", flush=True)

    # 3. ACAV rows: 10% holdout, the rest train.
    print("== ACAV negatives", flush=True)
    acav = np.load(str(args.acav), mmap_mode="r")
    perm = rng.permutation(len(acav))
    n_hold = len(acav) // 10
    hold_idx = np.sort(perm[:n_hold])
    train_idx = np.sort(perm[n_hold:])
    neg_sample_idx = np.sort(rng.choice(train_idx, size=min(args.neg_train, len(train_idx)), replace=False))
    neg = np.asarray(acav[neg_sample_idx])
    print(f"  holdout rows={len(hold_idx)} train rows={len(train_idx)} sampled negatives={len(neg)}", flush=True)

    # 4. Base model.
    print("== base model", flush=True)
    model = make_model(device)
    base_log: list[str] = []
    train_balanced(model.model, pos, [(neg, 1.0)], args.base_steps, 1e-3, device, rng, base_log)
    base_state = {k: v.clone() for k, v in model.model.state_dict().items()}

    # 5. Hard-negative mining over the full ACAV train split.
    print("== hard-negative mining over ACAV train split", flush=True)
    scores = np.empty(len(train_idx), dtype=np.float32)
    chunk = 200_000
    for i in range(0, len(train_idx), chunk):
        rows = train_idx[i : i + chunk]
        scores[i : i + len(rows)] = predict(model.model, np.asarray(acav[rows[0] : rows[-1] + 1])[rows - rows[0]], device)
        if (i // chunk) % 5 == 0:
            print(f"    mined {i + len(rows)}/{len(train_idx)}", flush=True)
    top = np.argpartition(-scores, min(args.hard_k, len(scores) - 1))[: args.hard_k]
    top_rows = np.sort(train_idx[top])
    hard = np.asarray(acav[top_rows])
    print(f"  hard negatives k={len(hard)} score range [{scores[top].min():.4f}, {scores[top].max():.4f}]",
          flush=True)
    if len(clean):
        clean_scores = predict(model.model, clean, device)
        k = min(args.hard_k // 4, len(clean))
        top_clean = np.argpartition(-clean_scores, k - 1)[:k]
        hard = np.concatenate([hard, clean[top_clean]])
        print(f"  hard clean negatives k={k} score range [{clean_scores[top_clean].min():.4f}, {clean_scores[top_clean].max():.4f}]",
              flush=True)

    # 6. Fine-tune from base weights on the augmented pool.
    print("== fine-tune with hard and adversarial negatives", flush=True)
    model.model.load_state_dict(base_state)
    ft_log: list[str] = []
    if len(clean):
        pools = [(neg, 0.45), (hard, 0.25), (clean, 0.15)] + ([(adv, 0.15)] if len(adv) else [])
    else:
        pools = [(neg, 0.60), (hard, 0.25)] + ([(adv, 0.15)] if len(adv) else [])
    train_balanced(model.model, pos, pools, args.ft_steps, 3e-4, device, rng, ft_log)

    # 7. Evaluate on holdout ACAV rows and held-out voices (positives and near-miss negatives).
    print("== evaluate", flush=True)
    hold = np.asarray(acav[hold_idx])
    hold_scores_ft = predict(model.model, hold, device)
    report = {
        "holdout_fp_per_1M_windows_finetuned": fp_table(hold_scores_ft),
        "holdout_windows": int(len(hold)),
    }
    base_model = make_model(device)
    base_model.model.load_state_dict(base_state)
    report["holdout_fp_per_1M_windows_base"] = fp_table(predict(base_model.model, hold, device))
    if len(pos_hold_w):
        report["heldout_voice_recall_finetuned"] = {
            f"{t:.2f}": float((predict(model.model, pos_hold_w, device) >= t).mean()) for t in THRESHOLDS
        }
        report["heldout_voice_recall_base"] = {
            f"{t:.2f}": float((predict(base_model.model, pos_hold_w, device) >= t).mean()) for t in THRESHOLDS
        }
    if len(adv_held_w):
        report["heldout_near_miss_fp_per_1M_windows_finetuned"] = fp_table(predict(model.model, adv_held_w, device))
        report["heldout_near_miss_fp_per_1M_windows_base"] = fp_table(predict(base_model.model, adv_held_w, device))

    # 8. Export with the bundled I/O.
    print("== export", flush=True)
    net = model.model.cpu().eval()
    onnx_path = args.out / "hey_jandal_v5.onnx"
    dummy = torch.zeros(1, WINDOW, 96)
    torch.onnx.export(
        net, dummy, str(onnx_path), input_names=["input"], output_names=["output"],
        dynamic_axes={"input": {0: "batch"}, "output": {0: "batch"}}, opset_version=13, dynamo=False,
    )
    import onnxruntime as ort

    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    probe = np.asarray(acav[:64]).astype(np.float32)
    ort_out = sess.run(None, {"input": probe})[0]
    torch_out = net(torch.from_numpy(probe)).detach().numpy()
    max_diff = float(np.abs(ort_out - torch_out).max())
    if max_diff > 1e-4:
        raise SystemExit(f"ONNX output differs from torch by {max_diff}")

    meta = {
        "onnx": str(onnx_path),
        "sha256": sha256(onnx_path),
        "bytes": onnx_path.stat().st_size,
        "ort_vs_torch_max_abs_diff": max_diff,
        "architecture": "openwakeword.train.Model layer_dim=32 n_blocks=1 (matches bundled graph)",
        "args": {k: str(v) for k, v in vars(args).items()},
        "labelling": {
            "rule": "window end within tol_s of the wake token end; other windows of positive clips dropped",
            "tol_s": POS_LABEL_TOL_S,
            "feature_hop_s": FEATURE_HOP_S,
            "wake_min_prob": args.wake_min_prob,
            "excluded_positive_clips": dict(excluded_pos),
        },
        "holdout": {
            "patterns": args.holdout_voices,
            "licence_excluded": UNTRACED_VOICES,
            "matched_dirs": sorted(held),
            "positive_clips_held_out": len(hold_names),
            "near_miss_clips_held_out": len(adv_held_paths),
        },
        "positive_clips": len(pos_names),
        "positive_windows": int(len(pos)),
        "heldout_positive_voices": hold_names,
        "adversarial_clips": len(adv_names),
        "adversarial_windows": int(len(adv)),
        "adversarial_windows_before_cap": adv_before_cap,
        "clean_clips": len(clean_names),
        "hard_negatives": int(len(hard)),
        "acav_rows": int(len(acav)),
        "acav_train_rows": int(len(train_idx)),
        "acav_holdout_rows": int(len(hold_idx)),
        "report": report,
        "base_log": base_log,
        "ft_log": ft_log,
        "seconds": round(time.time() - t0, 1),
    }
    (args.out / "metrics.json").write_text(json.dumps(meta, indent=2))
    print(json.dumps({k: meta[k] for k in ("sha256", "bytes", "ort_vs_torch_max_abs_diff", "seconds")}, indent=2))
    print(f"wrote {onnx_path} and metrics.json")


if __name__ == "__main__":
    main()
