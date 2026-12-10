"""Unit checks for scripts/split_owner_recordings.py on synthetic audio only (tones, silence, seeded noise).

Run: python3 -m unittest scripts.tests.test_split_owner_recordings
"""
import array
import contextlib
import io
import json
import math
import random
import shutil
import subprocess
import sys
import tempfile
import unittest
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import split_owner_recordings as so  # noqa: E402

RATE = 16_000
WORDS = json.loads(so.WORDS.read_text())["words"]


def silence(seconds: float, rate: int = RATE) -> list[int]:
    return [0] * round(seconds * rate)


def tone(seconds: float, amp: int = 8000, freq: float = 220.0, rate: int = RATE) -> list[int]:
    n = round(seconds * rate)
    return [int(amp * math.sin(2 * math.pi * freq * i / rate)) for i in range(n)]


def pcm_of(samples: list[int]) -> array.array:
    return array.array("h", samples)


def write_wav(path: Path, samples: list[int], rate: int = RATE, channels: int = 1) -> Path:
    with wave.open(str(path), "wb") as w:
        w.setnchannels(channels)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(array.array("h", samples).tobytes())
    return path


def run_main(argv: list[str]) -> tuple[int, str]:
    buf = io.StringIO()
    with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
        try:
            code = so.main(argv)
        except SystemExit as e:
            code = e.code if isinstance(e.code, int) else 1
    return code, buf.getvalue()


class SegmentationTest(unittest.TestCase):
    def test_two_tones_split_into_two_utterances_with_padding(self):
        pcm = pcm_of(silence(1.5) + tone(0.6) + silence(1.5) + tone(1.0) + silence(1.5))
        spans = so.find_utterances(pcm)
        self.assertEqual(len(spans), 2)
        self.assertAlmostEqual(so.span_duration(spans[0]), 0.6 + 2 * so.PAD_S, delta=0.05)
        self.assertAlmostEqual(so.span_duration(spans[1]), 1.0 + 2 * so.PAD_S, delta=0.05)

    def test_gap_shorter_than_min_silence_is_one_utterance(self):
        pcm = pcm_of(silence(1.5) + tone(0.5) + silence(0.2) + tone(0.5) + silence(1.5))
        self.assertEqual(len(so.find_utterances(pcm)), 1)

    def test_gap_of_min_silence_or_more_splits(self):
        pcm = pcm_of(silence(1.5) + tone(0.5) + silence(0.6) + tone(0.5) + silence(1.5))
        self.assertEqual(len(so.find_utterances(pcm)), 2)

    def test_blip_below_min_speech_is_dropped_as_noise(self):
        # One 30 ms frame of tone is under the 0.1 s minimum.
        pcm = pcm_of(silence(1.5) + tone(0.03) + silence(1.5))
        self.assertEqual(so.find_utterances(pcm), [])

    def test_low_level_noise_floor_is_not_speech(self):
        rng = random.Random(2361)
        noise = [rng.randint(-40, 40) for _ in range(round(4 * RATE))]
        pcm = pcm_of(noise[:RATE * 2] + tone(0.8, amp=3000) + noise[RATE * 2:])
        spans = so.find_utterances(pcm)
        self.assertEqual(len(spans), 1)
        self.assertAlmostEqual(spans[0][0], 2.0 - so.PAD_S + 0.0, delta=0.1)

    def test_empty_audio_gives_no_utterances(self):
        self.assertEqual(so.find_utterances(pcm_of([])), [])


class WakeTest(unittest.TestCase):
    def test_flags_short_and_long_clips_and_keeps_the_rest_out_of_the_manifest(self):
        # Written lengths: 0.12 s + 0.2 s padding = 0.32 s (short); 1.0 s -> 1.2 s (kept); 2.4 s -> 2.6 s (long).
        # Silences and tones are whole 30 ms frames, so the detected edges are exact.
        samples = silence(1.5) + tone(0.12) + silence(1.5) + tone(1.0) + silence(1.5) + tone(2.4) + silence(1.5)
        with tempfile.TemporaryDirectory() as tmp:
            rec = write_wav(Path(tmp) / "Session 1.wav", samples)
            out = Path(tmp) / "out"
            code, text = run_main(["wake", "--out", str(out), str(rec)])
            self.assertEqual(code, 0, text)
            kept = sorted(p.name for p in (out / "wake").glob("*.wav"))
            self.assertEqual(kept, ["Session-1_2.wav"])
            rejected = sorted(p.name for p in (out / "wake" / "rejected").glob("*.wav"))
            self.assertEqual(rejected, ["Session-1_1.wav", "Session-1_3.wav"])
            manifest = json.loads((out / "wake" / "manifest.json").read_text())
            self.assertEqual(manifest["counts"], {"utterances": 3, "kept": 1, "rejected_short": 1, "rejected_long": 1})
            self.assertEqual([c["file"] for c in manifest["clips"]], ["wake/Session-1_2.wav"])
            self.assertEqual(manifest["clips"][0]["text"], "Hey Jandal")

    def test_written_clip_is_16k_mono_s16(self):
        with tempfile.TemporaryDirectory() as tmp:
            rec = write_wav(Path(tmp) / "r.wav", silence(1.5) + tone(1.0) + silence(1.5))
            out = Path(tmp) / "out"
            run_main(["wake", "--out", str(out), str(rec)])
            with wave.open(str(out / "wake" / "r_1.wav")) as w:
                self.assertEqual((w.getframerate(), w.getnchannels(), w.getsampwidth()), (RATE, 1, 2))

    @unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
    def test_stereo_44k_flac_is_converted_with_ffmpeg(self):
        # Phone recordings arrive as compressed, often stereo 44.1 kHz audio. Build one with ffmpeg from a stereo wav.
        mono_44k = silence(1.5, 44100) + tone(1.0, rate=44100) + silence(1.5, 44100)
        stereo = [v for s in mono_44k for v in (s, s)]
        with tempfile.TemporaryDirectory() as tmp:
            src = write_wav(Path(tmp) / "src.wav", stereo, rate=44100, channels=2)
            flac = Path(tmp) / "phone.flac"
            subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", str(src),
                            str(flac)], check=True)
            out = Path(tmp) / "out"
            code, text = run_main(["wake", "--out", str(out), str(flac)])
            self.assertEqual(code, 0, text)
            clips = list((out / "wake").glob("*.wav"))
            self.assertEqual(len(clips), 1)
            with wave.open(str(clips[0])) as w:
                self.assertEqual((w.getframerate(), w.getnchannels(), w.getsampwidth()), (RATE, 1, 2))
                self.assertAlmostEqual(w.getnframes() / RATE, 1.2, delta=0.1)


class TereoTest(unittest.TestCase):
    def _recording(self, tmp: Path, count: int) -> Path:
        # Each utterance is a 0.5 s tone with a 1.5 s pause after it, so every one is clearly separate.
        samples = silence(1.5)
        for i in range(count):
            samples += tone(0.5, freq=180.0 + 20 * i) + silence(1.5)
        return write_wav(tmp / "owner_tereo.wav", samples)

    def test_sixty_eight_utterances_map_in_order_alone_then_carrier(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = self._recording(tmp, 2 * len(WORDS))
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), str(rec)])
            self.assertEqual(code, 0, text)
            manifest = json.loads((out / "manifest.json").read_text())
            clips = manifest["clips"]
            self.assertEqual(len(clips), 68)
            for k, word in enumerate(WORDS):
                alone, carrier = clips[2 * k], clips[2 * k + 1]
                self.assertEqual((alone["file"], alone["variant"]), (f"owner/{word['id']}.wav", "alone"))
                self.assertEqual((carrier["file"], carrier["variant"]), (f"owner/{word['id']}_carrier.wav", "carrier"))
                for c in (alone, carrier):
                    self.assertEqual((c["word_id"], c["text"], c["voice"]), (word["id"], word["text"], "owner"))
                self.assertEqual(alone["spoken"], word["text"])
                self.assertEqual(carrier["spoken"], f"I said {word['text']}")
                self.assertTrue((out / carrier["file"]).is_file())

    def test_manifest_is_readable_by_the_harness_schema(self):
        # The harness requires schema_version 1, file "<dir>/<name>.wav", word_id, text and voice on each clip.
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = self._recording(tmp, 2 * len(WORDS))
            out = tmp / "out"
            run_main(["tereo", "--out", str(out), str(rec)])
            manifest = json.loads((out / "manifest.json").read_text())
            self.assertEqual(manifest["schema_version"], 1)
            for c in manifest["clips"]:
                for key in ("file", "word_id", "text", "voice", "variant"):
                    self.assertIn(key, c)

    def test_wrong_count_prints_timings_and_writes_nothing(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = self._recording(tmp, 2 * len(WORDS) - 1)
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), str(rec)])
            self.assertEqual(code, 2)
            self.assertIn("found 67 utterances, expected 68", text)
            self.assertIn("index  start_s", text)
            rows = [line for line in text.splitlines() if line.strip()[:1].isdigit()]
            self.assertEqual(len(rows), 67)  # one timing row per utterance found
            self.assertFalse((out / "manifest.json").exists())
            self.assertFalse((out / "owner").exists())

    def test_tereo_takes_one_recording(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            a = write_wav(tmp / "a.wav", silence(1.0))
            b = write_wav(tmp / "b.wav", silence(1.0))
            with self.assertRaises(SystemExit):
                so.main(["tereo", "--out", str(tmp / "out"), str(a), str(b)])


if __name__ == "__main__":
    unittest.main()
