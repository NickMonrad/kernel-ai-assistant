"""Shared helpers for the wake-v5 positive/negative clip generation. Clips live under WAKE_V5_ROOT (private, not in git); this code is in git."""
import glob
import os
import importlib.util
import json
import pathlib
import re
from fractions import Fraction

import numpy as np
import soundfile as sf
from scipy.signal import resample_poly

ROOT = pathlib.Path(os.environ.get("WAKE_V5_ROOT", pathlib.Path.home() / "private-acoustic-fixtures" / "wake-v5"))
REPO = pathlib.Path(__file__).resolve().parents[2]
PHRASES_PATH = REPO / "docs/evidence/wake-verifier/harness/phrases.py"
MANIFEST = ROOT / "manifest.jsonl"
SR = 16000
PEAK_DBFS = -3.0
SILENCE_DB = -50.0  # relative to clip peak; anything quieter is silence
PAD_S = 0.100  # max silence kept on each side

WAKE_RE = re.compile(r"\b(?:hey|hi|a)?[,.]?\s*(?:jandal|jandle|jandel)\b")
HANDLE_RE = re.compile(r"\bhand(?:le|el|al)\b")

# (slug for file names, text rendering of the wake word)
SPELLINGS = [("jandal", "Jandal"), ("jandle", "Jandle"), ("jan-dull", "Jan-dull")]

# Positive templates. {W} is replaced by the spelling variant. 36 distinct carrier phrases.
TEMPLATES = [
    "Hey {W}, hello there.",
    "hey {W}, hi again",
    "Hey, {W}, over here!",
    "Hey {W}, are you there?",
    "Hey {W}, you there?",
    "Hey {W}, what time is it in Auckland?",
    "Hey {W}, set a timer for five minutes.",
    "Hey {W}, set an alarm for seven tomorrow.",
    "Hey {W}, play some jazz in the kitchen.",
    "Hey {W}, turn the lights off.",
    "Hey {W}, is it going to rain today?",
    "Hey {W}, remind me to ring the bank at nine.",
    "Hey {W}, what's on my calendar this afternoon?",
    "Hey {W}, how many cups are in a litre?",
    "Hey {W}, tell me a joke.",
    "Hey {W}, read my messages.",
    "Hey {W}, open the garage door.",
    "Hey {W}, add eggs to the list.",
    "Hey {W}, I need a hand with something.",
    "Hey {W}, can you hear me?",
    "Okay, hey {W}, good morning.",
    "So, hey {W}, what's the news?",
    "Hey {W}! Are you awake?",
    "Hey {W}... are you listening?",
    "Hey {W}, quick question: what's the date?",
    "Hey {W}, stop the timer please.",
    "Hey {W}, what's the capital of New Zealand?",
    "Hey {W}, when does the bus leave?",
    "Hey {W}, do I need a jacket today?",
    "Hey {W}, text Sam that I'm running late.",
    "Hey {W}, dim the living room lights to half.",
    "Hey {W}. Good evening.",
    "Good morning. Hey {W}, what's for dinner?",
    "Hey {W}, what's my next meeting?",
    "Hey {W}, pause the podcast.",
    "Hey {W}? Did you hear that?",
]

# Adversarial near-miss phrases. Filtered at import against phrases.py (held-out evaluation set).
NEG_PHRASES_CANDIDATES = [
    "Hey Gandalf", "Hey Jamal", "Hey Jarvis", "Hey Jordan", "Hey Janine", "Hey Pandal",
    "Hey Kendal", "Hey Handel", "Hey Hendrix", "Hey Dental", "Hey Jackal", "Hey Janice",
    "Hey Jenkins", "Hey Ian", "Hey Jamie", "Hey Dan", "Hey Mandy", "Hey Chantal",
    "Hey Jandy", "Hey Sandra", "Hey Jasmine", "Hey Ganda", "Hey Jargon", "Hey Janta",
    "Hey Dandy", "Grab your jandals.", "Put your jandals on.", "The jandals are by the door.",
    "My jandals are wet.", "Hey Hannibal", "Hey Ganesh", "Hey Dandelion", "Hey Mandela",
]


def norm_key(text):
    return re.sub(r"[^a-z0-9]+", " ", text.lower()).strip()


def _load_held_out():
    spec = importlib.util.spec_from_file_location("phrases", PHRASES_PATH)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    held = set()
    for d in (mod.GENUINE, mod.NEAR_MISS):
        held.update(norm_key(v) for v in d.values())
    return held


HELD_OUT = _load_held_out()
NEG_PHRASES = [p for p in NEG_PHRASES_CANDIDATES if norm_key(p) not in HELD_OUT]
NEG_EXCLUDED_HELD_OUT = [p for p in NEG_PHRASES_CANDIDATES if norm_key(p) in HELD_OUT]

# Positives must not be held-out phrases (templates are rendered with 'jandal' too).
for _t in TEMPLATES:
    for _slug, _w in SPELLINGS:
        assert norm_key(_t.format(W=_w)) not in HELD_OUT, _t
    assert "{W}" in _t


def render_positive(template_idx, spelling_idx):
    return TEMPLATES[template_idx].format(W=SPELLINGS[spelling_idx][1])


def to_16k_mono(x, sr):
    x = np.asarray(x, dtype=np.float32)
    if x.ndim > 1:
        x = x.mean(axis=-1)
    if sr != SR:
        f = Fraction(SR, sr).limit_denominator(1000)
        x = resample_poly(x, f.numerator, f.denominator).astype(np.float32)
    return x


def trim_and_normalize(x):
    """Trim silence beyond 100 ms each side, peak-normalise to -3 dBFS. Returns None if silent."""
    peak = float(np.max(np.abs(x))) if x.size else 0.0
    if peak == 0.0:
        return None
    idx = np.flatnonzero(np.abs(x) > peak * 10 ** (SILENCE_DB / 20))
    if idx.size == 0:
        return None
    pad = int(PAD_S * SR)
    x = x[max(0, idx[0] - pad): min(len(x), idx[-1] + pad + 1)]
    x = x * (10 ** (PEAK_DBFS / 20) / np.max(np.abs(x)))
    return x.astype(np.float32)


def write_clip(path, x):
    path.parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(path), x, SR, subtype="PCM_16")


def hf_snapshot(repo_dir_name):
    hits = sorted(glob.glob(str(pathlib.Path.home() / ".cache/huggingface/hub" / repo_dir_name / "snapshots" / "*")))
    if not hits:
        raise FileNotFoundError(repo_dir_name)
    return hits[-1]


class ASR:
    def __init__(self):
        from faster_whisper import WhisperModel
        self.model = WhisperModel(hf_snapshot("models--Systran--faster-whisper-tiny.en"), device="cpu")

    def transcribe(self, x):
        segs, _ = self.model.transcribe(x, beam_size=1, language="en")
        return " ".join(s.text.strip() for s in segs).strip()


def judge_positive(asr_text):
    t = asr_text.lower()
    if HANDLE_RE.search(t):
        return False, "handle-like"
    if WAKE_RE.search(t):
        return True, "kept"
    return False, "asr-mismatch"


def judge_negative(asr_text):
    if WAKE_RE.search(asr_text.lower()):
        return False, "asr-matches-wake"
    return True, "kept"


def load_manifest():
    if not MANIFEST.exists():
        return []
    return [json.loads(line) for line in MANIFEST.read_text().splitlines() if line.strip()]


def append_manifest(row):
    MANIFEST.parent.mkdir(parents=True, exist_ok=True)
    with open(MANIFEST, "a") as f:
        f.write(json.dumps(row, ensure_ascii=False) + "\n")
