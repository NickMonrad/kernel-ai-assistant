"""Unit tests for train_v5.py: labelling window, holdout, selection (no openWakeWord model needed).

Run with the training venv (it imports torch and openwakeword):
  training/venv/bin/python training/test_train_v5.py
"""

from __future__ import annotations

import inspect
import json
import tempfile
import traceback
from contextlib import contextmanager
from pathlib import Path

import numpy as np
import soundfile as sf

from train_v5 import (
    FEATURE_HOP_S,
    SR,
    WINDOW,
    cap_negative_pool,
    embed_positives,
    resolve_holdout,
    select_files,
    select_positives,
    wake_window_mask,
    window_end_s,
)
from word_timings import find_wake_end, rewake, sidecar


@contextmanager
def raises(exc: type[BaseException], match: str):
    """Assert the block raises exc with match in its message (pytest is not in the training venv)."""
    try:
        yield
    except exc as err:
        assert match in str(err), f"{match!r} not in {err!r}"
        return
    raise AssertionError(f"{exc.__name__} not raised")


def _touch(root: Path, rel: str) -> None:
    p = root / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes(b"")


def _write_clip(path: Path, seconds: float, amp: float = 0.1) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    x = (np.random.default_rng(0).standard_normal(int(seconds * SR)) * amp).astype(np.float32)
    sf.write(str(path), x, SR, subtype="FLOAT")


def _word(text: str, start: float, end: float, prob: float) -> dict:
    return {"word": text, "start": start, "end": end, "probability": prob}


def _hey() -> dict:
    return _word(" Hey,", 0.0, 0.3, 0.9)


def _write_words(clip: Path, words: list[dict]) -> None:
    sidecar(clip).write_text(json.dumps({"file": clip.name, "words": words}))


class _FakeEmbedder:
    """Stands in for openWakeWord features: n windows per clip, window s has value s in every cell."""

    def __init__(self, n_windows: int):
        self.n = n_windows

    def windows(self, x: np.ndarray) -> np.ndarray:
        return np.ones((self.n, WINDOW, 96), dtype=np.float16) * np.arange(self.n, dtype=np.float16)[:, None, None]


# ---- labelling -------------------------------------------------------------------------------

def test_window_end_follows_feature_row_calibration() -> None:
    ends = window_end_s(3)
    assert np.allclose(ends, [FEATURE_HOP_S * 16, FEATURE_HOP_S * 17, FEATURE_HOP_S * 18])


def test_positive_windows_follow_the_wake_end_with_padding_offset() -> None:
    # 3 s clip, wake token ends at 2.0 s: windows with end within 0.10 s of 2.0 s are positive.
    # Window s ends at 0.08 * (s + 16): s = 8, 9, 10 end at 1.92, 2.00, 2.08 s.
    mask = wake_window_mask(40, wake_end_s=2.0)
    assert np.nonzero(mask)[0].tolist() == [8, 9, 10]


def test_synthetic_offset_from_left_padding_moves_the_positives() -> None:
    # The token ends at 0.53 s in the trimmed clip; the clip was left-padded by 2.0 s, so it ends at 2.53 s on the padded
    # timeline, so the positive windows move. Without the padding offset no window end (earliest 1.28 s) is within 0.10 s of 0.53 s.
    mask = wake_window_mask(40, wake_end_s=0.53 + 2.0)
    assert np.nonzero(mask)[0].tolist() == [15, 16]


def test_trailing_windows_after_the_wake_end_are_not_positive() -> None:
    mask = wake_window_mask(40, wake_end_s=2.0)
    ends = window_end_s(40)
    assert not mask[ends > 2.0 + 0.10 + 1e-6].any()


def test_embed_positives_labels_and_counts_excluded_clips(tmp_path: Path) -> None:
    root = tmp_path / "positives"
    ok = root / "piper/en_GB-cori-medium/ok.wav"
    _write_clip(ok, 3.0)
    _write_words(ok, [_hey(), _word(" Jandal,", 1.8, 2.0, 0.4)])
    low = root / "piper/en_GB-cori-medium/low.wav"
    _write_clip(low, 3.0)
    _write_words(low, [_hey(), _word(" Jandal", 1.8, 2.0, 0.1)])
    nomatch = root / "piper/en_GB-cori-medium/none.wav"
    _write_clip(nomatch, 3.0)
    _write_words(nomatch, [_word(" Hello", 1.8, 2.0, 0.9)])

    rng = np.random.default_rng(0)
    w, names, excluded = embed_positives(_FakeEmbedder(40), [ok, low, nomatch], root, rng, min_prob=0.2)
    assert names == ["piper/en_GB-cori-medium/ok.wav"]
    assert w[:, 0, 0].astype(int).tolist() == [8, 9, 10]
    assert dict(excluded) == {"low_confidence": 1, "no_match": 1}


def test_early_wake_end_keeps_its_window(tmp_path: Path) -> None:
    # Token ends at 0.5 s in a 2.5 s clip. Windows end no earlier than 1.28 s, so the clip must be left-padded
    # until the token ends at or after 1.28 s; otherwise it is dropped as no_window although window 0 is its wake.
    root = tmp_path / "positives"
    clip = root / "piper/en_GB-cori-medium/early.wav"
    _write_clip(clip, 2.5)
    _write_words(clip, [_hey(), _word(" Jandal", 0.3, 0.5, 0.9)])
    w, names, excluded = embed_positives(_FakeEmbedder(40), [clip], root, np.random.default_rng(0), min_prob=0.2)
    assert names == ["piper/en_GB-cori-medium/early.wav"]
    assert dict(excluded) == {}
    assert w[:, 0, 0].astype(int).tolist() == [0, 1]


def test_embed_positives_without_word_timings_is_a_hard_error(tmp_path: Path) -> None:
    clip = tmp_path / "piper/en_GB-cori-medium/x.wav"
    _write_clip(clip, 3.0)
    with raises(SystemExit, "word_timings"):
        embed_positives(_FakeEmbedder(40), [clip], tmp_path, np.random.default_rng(0), min_prob=0.2)


# ---- holdout ---------------------------------------------------------------------------------

def test_holdout_patterns_expand_to_engine_voice_dirs(tmp_path: Path) -> None:
    for rel in ["piper/en_GB-cori-medium/a.wav", "piper/en_GB-cori-high/a.wav", "kokoro-82m/bm_lewis/a.wav"]:
        _touch(tmp_path, rel)
    held = resolve_holdout(["piper/en_GB-cori-*", "kokoro-82m/bm_lewis"], [tmp_path])
    assert held == {"piper/en_GB-cori-medium", "piper/en_GB-cori-high", "kokoro-82m/bm_lewis"}


def test_holdout_unknown_key_fails(tmp_path: Path) -> None:
    _touch(tmp_path, "kokoro-82m/bm_lewis/a.wav")
    with raises(SystemExit, "bm_lewsi"):
        resolve_holdout(["kokoro-82m/bm_lewsi"], [tmp_path])


def test_holdout_matches_in_any_root(tmp_path: Path) -> None:
    pos, adv = tmp_path / "pos", tmp_path / "adv"
    _touch(pos, "piper/en_GB-alan-medium/a.wav")
    _touch(adv, "qwen3-06b/owner-clone/q.wav")
    assert resolve_holdout(["qwen3-06b/owner-clone"], [pos, adv]) == {"qwen3-06b/owner-clone"}


# ---- selection -------------------------------------------------------------------------------

def test_include_and_exclude_select_engine_voice_groups(tmp_path: Path) -> None:
    for rel in [
        "piper/en_GB-cori-medium/a.wav",
        "piper/en_GB-cori-medium/v6_b.wav",
        "piper/en_GB-cori-medium/v6_c__aug1.wav",
        "kokoro-82m/bm_lewis/a.wav",
        "qwen3-06b/owner-clone/q_a.wav",
        "qwen3-06b/owner-clone/v6_q_b.wav",
    ]:
        _touch(tmp_path, rel)

    base = select_positives(tmp_path, ["piper/*/*.wav", "kokoro-82m/*/*.wav"], ["v6_", "__aug"])
    assert {k: [p.name for p in v] for k, v in base.items()} == {
        "kokoro-82m/bm_lewis": ["a.wav"],
        "piper/en_GB-cori-medium": ["a.wav"],
    }

    clone = select_positives(tmp_path, ["qwen3-06b/*/*.wav"], ["__aug"])
    assert {k: sorted(p.name for p in v) for k, v in clone.items()} == {
        "qwen3-06b/owner-clone": ["q_a.wav", "v6_q_b.wav"],
    }


def test_default_include_takes_every_wav_and_no_excludes(tmp_path: Path) -> None:
    _touch(tmp_path, "piper/en_GB-cori-medium/a.wav")
    _touch(tmp_path, "piper/en_GB-cori-medium/v6_b.wav")
    got = select_positives(tmp_path, ["*/*/*.wav"], [])
    assert [p.name for p in got["piper/en_GB-cori-medium"]] == ["a.wav", "v6_b.wav"]


def test_adversarial_include_and_exclude(tmp_path: Path) -> None:
    for rel in ["piper/en_GB-cori-medium/a.wav", "kokoro-82m/bm_lewis/b.wav",
                "qwen3-06b/owner-clone/q.wav", "qwen3-06b/owner-clone/v6_q.wav"]:
        _touch(tmp_path, rel)
    got = select_files(tmp_path, ["piper/*/*.wav", "kokoro-82m/*/*.wav"], [])
    assert sorted(p.name for p in got) == ["a.wav", "b.wav"]
    got = select_files(tmp_path, [], ["v6_", "qwen3-06b"])
    assert sorted(p.name for p in got) == ["a.wav", "b.wav"]


def test_negative_pool_under_cap_is_unchanged() -> None:
    pool = np.arange(5 * 2, dtype=np.float32).reshape(5, 2)
    got = cap_negative_pool(pool, n_pos=1, ratio=10.0, seed=1)
    assert np.array_equal(got, pool)


def test_negative_pool_over_cap_keeps_ratio_and_unique_rows() -> None:
    pool = np.arange(100 * 2, dtype=np.float32).reshape(100, 2)
    got = cap_negative_pool(pool, n_pos=5, ratio=10.0, seed=1)
    assert len(got) == 50
    assert len({tuple(r) for r in got}) == 50
    assert np.isin(got[:, 0], pool[:, 0]).all()
    assert np.array_equal(got, cap_negative_pool(pool, n_pos=5, ratio=10.0, seed=1))


def test_negative_pool_ratio_zero_disables_cap() -> None:
    pool = np.arange(100 * 2, dtype=np.float32).reshape(100, 2)
    assert len(cap_negative_pool(pool, n_pos=5, ratio=0.0, seed=1)) == 100


def test_wake_matcher_accepts_prompted_spellings() -> None:
    for spelling in ["Jandle", "Jandull", "Jan-dull"]:
        got = find_wake_end([_hey(), _word(spelling, 1.0, 1.4, 0.6)])
        assert got["status"] == "ok", spelling


def test_wake_matcher_rejects_unrelated_names() -> None:
    for name in ["Handle", "Randall", "Handel", "Handal", "Hando"]:
        got = find_wake_end([_hey(), _word(name, 1.0, 1.4, 0.9)])
        assert got["status"] == "no_match", name


def test_rewake_refreshes_stale_wake_fields(tmp_path: Path) -> None:
    clip = tmp_path / "piper" / "voice" / "a.wav"
    clip.parent.mkdir(parents=True)
    clip.write_bytes(b"")
    sidecar(clip).write_text(json.dumps({"file": "a.wav", "wake": {"status": "no_match"},
                                         "words": [_hey(), _word("Jandle", 1.0, 1.4, 0.6)]}))
    rewake(tmp_path)
    assert json.loads(sidecar(clip).read_text())["wake"]["status"] == "ok"


if __name__ == "__main__":
    failed = 0
    for name, fn in sorted(globals().items()):
        if not (name.startswith("test_") and callable(fn)):
            continue
        with tempfile.TemporaryDirectory() as tmp:
            try:
                fn(Path(tmp)) if inspect.signature(fn).parameters else fn()
                print("ok    ", name, flush=True)
            except Exception:  # noqa: BLE001
                failed += 1
                print("FAIL  ", name, flush=True)
                traceback.print_exc()
    print(f"{failed} failed", flush=True)
    raise SystemExit(1 if failed else 0)
