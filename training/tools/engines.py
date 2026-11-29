"""TTS engine adapters. Each returns float32 mono audio at the engine's native rate."""
import os
import pathlib
import re

import numpy as np

from common import ROOT, hf_snapshot

PIPER_DIR = pathlib.Path(os.environ.get("WAKE_V5_PIPER_DIR", ROOT / "piper_voices"))
REF_DIR = pathlib.Path(os.environ.get("WAKE_V5_REFERENCE_DIR", ROOT / "reference"))
REF_WAV = REF_DIR / "clone_24k.wav"
REF_TXT = REF_DIR / "clone_24k.txt"

# Piper voices for the v6 generation run, as used then. Per-voice licences: training/wakeword/README.md.
# en_US-amy-medium is not used for training (no traceable licence; see UNTRACED_VOICES in train_v5.py).
PIPER_VOICES = [
    "en_GB-cori-medium",
    "en_GB-jenny_dioco-medium",
    "en_GB-alba-medium",
    "en_GB-aru-medium",
    "en_GB-northern_english_male-medium",
    "en_GB-semaine-medium",
    "en_US-joe-medium",
    "en_US-lessac-medium",
]
KOKORO_VOICES = ["bf_emma", "bf_isabella", "bm_george", "bm_lewis", "af_heart", "af_bella", "am_michael", "am_adam"]


class Qwen:
    name = "qwen3-tts"
    voices = ["owner-clone"]
    batch = 8

    def __init__(self):
        import torch
        from qwen_tts import Qwen3TTSModel
        self.model = Qwen3TTSModel.from_pretrained(
            hf_snapshot("models--Qwen--Qwen3-TTS-12Hz-1.7B-Base"),
            device_map="cuda:0",
            dtype=torch.bfloat16,
        )
        self.prompt = self.model.create_voice_clone_prompt(
            ref_audio=str(REF_WAV),
            ref_text=REF_TXT.read_text().strip(),
            x_vector_only_mode=False,
        )

    def synth(self, voice, texts, takes):
        n = len(texts)
        wavs, sr = self.model.generate_voice_clone(
            text=list(texts),
            language=["English"] * n,
            voice_clone_prompt=[self.prompt[0]] * n,
            do_sample=True,
        )
        return [(np.asarray(w, dtype=np.float32), sr) for w in wavs]


# Kokoro's grapheme-to-phoneme gave "Jamdle"/"Jandles" for every spelling. Force the wake word's
# pronunciation with misaki markup. The same phonemes are used for all three spellings, so the
# spelling column for Kokoro reflects the text label only.
WAKE_PHONEMES = "/ʤˈændəl/"


def mark_wake(text):
    return re.sub(r"\b(Jandal|Jandle|Jan-dull)\b", lambda m: f"[{m.group(1)}]({WAKE_PHONEMES})", text)


class Kokoro:
    name = "kokoro-82m"
    voices = KOKORO_VOICES
    batch = 1

    def __init__(self):
        from kokoro import KPipeline
        self.pipes = {}
        # CPU: the ROCm path for Kokoro hung in probing; 82M params is fast on CPU.
        first = KPipeline(lang_code="a", device="cpu")
        self.pipes["a"] = first
        self.pipes["b"] = KPipeline(lang_code="b", model=first.model, device="cpu")

    def synth(self, voice, texts, takes):
        pipe = self.pipes["b" if voice.startswith("b") else "a"]
        out = []
        for text in texts:
            # Kokoro is deterministic: vary speed per take so repeat takes are not byte-identical.
            speed = 1.0 + 0.04 * ((takes[0] % 5) - 2)
            parts = [r.audio.detach().cpu().numpy() for r in pipe(mark_wake(text), voice=voice, speed=speed) if r.audio is not None]
            out.append((np.concatenate(parts).astype(np.float32), 24000))
        return out


class Piper:
    name = "piper"
    voices = PIPER_VOICES
    batch = 1

    def __init__(self):
        from piper import PiperVoice
        self.voices_loaded = {}
        for v in PIPER_VOICES:
            self.voices_loaded[v] = PiperVoice.load(str(PIPER_DIR / f"{v}.onnx"))

    def synth(self, voice, texts, takes):
        pv = self.voices_loaded[voice]
        out = []
        for text in texts:
            chunks = list(pv.synthesize(text))
            audio = np.concatenate([c.audio_int16_array for c in chunks]).astype(np.float32) / 32768.0
            out.append((audio, chunks[0].sample_rate))
        return out


def load(engine):
    return {"qwen": Qwen, "kokoro": Kokoro, "piper": Piper}[engine]()
