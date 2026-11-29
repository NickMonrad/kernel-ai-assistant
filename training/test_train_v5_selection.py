"""Selection rules for the v5/v6 ablation configs in train_v5.py (no audio, no model)."""
from pathlib import Path

from train_v5 import select_positives


def _touch(root: Path, rel: str) -> None:
    p = root / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes(b"")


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
