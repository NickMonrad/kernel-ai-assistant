"""Unit checks for scripts/split_owner_recordings.py on synthetic audio only (tones, noise, silence, seeded).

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
REPO = so.SCRIPT_DIR.parent


def db_peak(db: float) -> float:
    """Sine peak amplitude whose level is `db` dBFS (sine rms = peak / sqrt 2)."""
    return 10 ** (db / 20) * 32768 * math.sqrt(2)


def silence(seconds: float, rate: int = RATE) -> list[int]:
    return [0] * round(seconds * rate)


def tone(seconds: float, db: float = -25, freq: float = 220.0, rate: int = RATE, envelope=None) -> list[int]:
    n = round(seconds * rate)
    amp = min(32767.0, db_peak(db))
    out = []
    for i in range(n):
        env = envelope(i / rate) if envelope else 1.0
        out.append(int(amp * env * math.sin(2 * math.pi * freq * i / rate)))
    return out


def noise(seconds: float, db: float, seed: int, rate: int = RATE) -> list[int]:
    """Gaussian noise at an rms level of `db` dBFS. Broadband, so its zero-crossing rate is high (not voiced)."""
    rng = random.Random(seed)
    sigma = 10 ** (db / 20) * 32768
    return [max(-32767, min(32767, int(round(rng.gauss(0, sigma))))) for _ in range(round(seconds * rate))]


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


def phrase_recording(phrases: list[list[int]], floor_db: float = -72, seed: int = 1) -> list[int]:
    """Each item is followed by 1.5 s of room noise at `floor_db` (or digital silence when floor_db is None)."""
    def gap(s: float, k: int) -> list[int]:
        return noise(s, floor_db, seed + k) if floor_db is not None else silence(s)
    out = gap(1.5, 0)
    for k, p in enumerate(phrases, 1):
        out += p + gap(1.5, k)
    return out


def hey_jandal(db: float = -25) -> list[int]:
    return tone(1.2, db=db)


def casual_hey_jandal(db: float = -30) -> list[int]:
    # "Hey" 0.4 s, a 0.35 s gap, "Jandal" 0.5 s: one utterance under the 0.5 s silence rule.
    return tone(0.4, db=db) + silence(0.35) + tone(0.5, db=db, freq=260.0)


class SegmentationTest(unittest.TestCase):
    def test_two_tones_split_into_two_utterances_with_padding(self):
        pcm = pcm_of(silence(1.5) + tone(0.6) + silence(1.5) + tone(1.0) + silence(1.5))
        spans = so.find_utterances(pcm)
        self.assertEqual(len(spans), 2)
        self.assertAlmostEqual(so.span_duration(spans[0]), 0.6 + 2 * so.PAD_S, delta=0.05)
        self.assertAlmostEqual(so.span_duration(spans[1]), 1.0 + 2 * so.PAD_S, delta=0.05)

    def test_gap_under_the_default_silence_merges(self):
        pcm = pcm_of(silence(1.5) + tone(0.5) + silence(0.4) + tone(0.5) + silence(1.5))
        self.assertEqual(len(so.find_utterances(pcm)), 1)

    def test_gap_of_half_a_second_or_more_splits(self):
        pcm = pcm_of(silence(1.5) + tone(0.5) + silence(0.6) + tone(0.5) + silence(1.5))
        self.assertEqual(len(so.find_utterances(pcm)), 2)

    def test_blip_below_min_speech_is_dropped(self):
        self.assertEqual(so.find_utterances(pcm_of(silence(1.5) + tone(0.03) + silence(1.5))), [])

    def test_empty_audio_gives_no_utterances(self):
        self.assertEqual(so.find_utterances(pcm_of([])), [])


class LevelAndNoiseTest(unittest.TestCase):
    def test_breath_before_the_phrase_is_not_kept(self):
        # Broadband breath at -35 dBFS, 0.6 s before the phrase. It is above the start threshold but has no voiced frames.
        pcm = pcm_of(phrase_recording([noise(0.4, -35, 7) + silence(0.6) + hey_jandal()], floor_db=-72))
        spans = so.find_utterances(pcm)
        self.assertEqual(len(spans), 1)
        self.assertAlmostEqual(so.span_duration(spans[0]), 1.2 + 2 * so.PAD_S, delta=0.08)

    def test_tv_burst_is_not_kept(self):
        pcm = pcm_of(phrase_recording([hey_jandal(), noise(0.8, -25, 9)], floor_db=-72))
        self.assertEqual(len(so.find_utterances(pcm)), 1)

    def test_quiet_far_phrase_at_minus_55_over_a_minus_72_floor_is_kept(self):
        pcm = pcm_of(phrase_recording([hey_jandal(db=-55)], floor_db=-72))
        self.assertEqual(len(so.find_utterances(pcm)), 1)

    def test_agc_pumping_does_not_split_the_phrase(self):
        # Gain swells and dips about every 0.6 s, down to about -35 dBFS in the troughs.
        pump = lambda t: 0.3 + 0.7 * abs(math.sin(math.pi * t / 0.6))  # noqa: E731
        pcm = pcm_of(phrase_recording([tone(1.2, db=-25, envelope=pump)], floor_db=-72))
        spans = so.find_utterances(pcm)
        self.assertEqual(len(spans), 1)

    def test_soft_hey_with_a_gap_stays_one_utterance(self):
        pcm = pcm_of(phrase_recording([casual_hey_jandal()], floor_db=-72))
        self.assertEqual(len(so.find_utterances(pcm)), 1)


class WakeRecoveryTest(unittest.TestCase):
    """10 utterances per recording: every kept clip must be the full phrase, and each recording must recover 10 of 10."""

    def _kept_and_rejected(self, samples: list[int]) -> tuple[int, int, int]:
        spans = so.find_utterances(pcm_of(samples))
        kept = [s for s in spans if so.WAKE_MIN_S <= so.span_duration(s) <= so.WAKE_MAX_S]
        return len(spans), len(kept), len(spans) - len(kept)

    def test_quiet_far_recovers_ten_of_ten(self):
        samples = phrase_recording([hey_jandal(db=-55) for _ in range(10)], floor_db=-72)
        self.assertEqual(self._kept_and_rejected(samples), (10, 10, 0))

    def test_casual_recovers_ten_of_ten(self):
        samples = phrase_recording([casual_hey_jandal() for _ in range(10)], floor_db=-72)
        self.assertEqual(self._kept_and_rejected(samples), (10, 10, 0))

    def test_junk_around_phrases_is_not_kept(self):
        # Each phrase has a breath before it and a TV burst after it. Junk is dropped, so only the 10 phrases remain.
        items = []
        for _ in range(10):
            items.append(noise(0.4, -35, 3) + silence(0.6) + hey_jandal() + silence(0.6) + noise(0.8, -25, 5))
        samples = phrase_recording(items, floor_db=-72)
        self.assertEqual(self._kept_and_rejected(samples), (10, 10, 0))

    def test_every_kept_clip_is_a_full_phrase_not_a_fragment(self):
        items = [casual_hey_jandal() for _ in range(10)]
        spans = so.find_utterances(pcm_of(phrase_recording(items, floor_db=-72)))
        self.assertEqual(len(spans), 10)
        for span in spans:
            self.assertGreater(so.span_duration(span), 1.2)  # 0.4 + 0.35 + 0.5 plus padding


class WakeMainTest(unittest.TestCase):
    def test_flags_short_and_long_clips_and_keeps_the_rest_out_of_the_manifest(self):
        # Written lengths: 0.2 s + 0.2 s padding = 0.4 s (short); 1.0 s -> 1.2 s (kept); 2.4 s -> 2.6 s (long).
        samples = silence(1.5) + tone(0.2) + silence(1.5) + tone(1.0) + silence(1.5) + tone(2.4) + silence(1.5)
        with tempfile.TemporaryDirectory() as tmp:
            rec = write_wav(Path(tmp) / "Session 1.wav", samples)
            out = Path(tmp) / "out"
            code, text = run_main(["wake", "--out", str(out), str(rec)])
            self.assertEqual(code, 0, text)
            self.assertEqual(sorted(p.name for p in (out / "wake").glob("*.wav")), ["Session-1_2.wav"])
            self.assertEqual(sorted(p.name for p in (out / "wake" / "rejected").glob("*.wav")),
                             ["Session-1_1.wav", "Session-1_3.wav"])
            manifest = json.loads((out / "wake" / "manifest.json").read_text())
            self.assertEqual(manifest["counts"], {"utterances": 3, "kept": 1, "rejected_short": 1, "rejected_long": 1})
            self.assertEqual([c["file"] for c in manifest["clips"]], ["wake/Session-1_2.wav"])

    def test_expect_mismatch_skips_only_that_recording_and_writes_the_rest(self):
        a = phrase_recording([hey_jandal() for _ in range(9)], floor_db=-72)
        b = phrase_recording([hey_jandal() for _ in range(10)], floor_db=-72, seed=2)
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec_a = write_wav(tmp / "A.wav", a)
            rec_b = write_wav(tmp / "B.wav", b)
            out = tmp / "out"
            code, text = run_main(["wake", "--out", str(out), "--expect", "10", str(rec_a), str(rec_b)])
            self.assertEqual(code, 2)
            self.assertIn("A.wav: found 9 utterances, expected 10", text)
            self.assertIn("index  start_s", text)
            self.assertIn("skipped 1 recording(s)", text)
            self.assertIn("A.wav", text.split("skipped 1 recording(s)")[1])
            self.assertEqual(sorted(p.name for p in (out / "wake").glob("*.wav")),
                             sorted(f"B_{n}.wav" for n in range(1, 11)))
            manifest = json.loads((out / "wake" / "manifest.json").read_text())
            self.assertEqual(sorted(manifest["recordings"]), ["B"])
            self.assertEqual(manifest["counts"]["kept"], 10)
            self.assertFalse(any(c["recording"] == "A" for c in manifest["clips"]))

    def test_two_runs_keep_each_others_manifest_entries(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            out = tmp / "out"
            first = write_wav(tmp / "A.wav", phrase_recording([hey_jandal() for _ in range(3)], floor_db=-72))
            second = write_wav(tmp / "B.wav", phrase_recording([hey_jandal() for _ in range(2)], floor_db=-72, seed=2))
            self.assertEqual(run_main(["wake", "--out", str(out), str(first)])[0], 0)
            code, text = run_main(["wake", "--out", str(out), str(second)])
            self.assertEqual(code, 0, text)
            manifest = json.loads((out / "wake" / "manifest.json").read_text())
            self.assertEqual(sorted(manifest["recordings"]), ["A", "B"])
            self.assertEqual(manifest["recordings"]["A"]["utterances"], 3)
            self.assertEqual(manifest["recordings"]["B"]["utterances"], 2)
            self.assertEqual(manifest["counts"]["utterances"], 5)
            self.assertEqual(sorted({c["recording"] for c in manifest["clips"]}), ["A", "B"])
            self.assertEqual(len(manifest["clips"]), 5)

    def test_rerun_replaces_only_the_rerun_recordings_manifest_entries(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            out = tmp / "out"
            a = write_wav(tmp / "A.wav", phrase_recording([hey_jandal() for _ in range(3)], floor_db=-72))
            b = write_wav(tmp / "B.wav", phrase_recording([hey_jandal() for _ in range(2)], floor_db=-72, seed=2))
            run_main(["wake", "--out", str(out), str(a), str(b)])
            a2 = write_wav(tmp / "A.wav", phrase_recording([hey_jandal() for _ in range(1)], floor_db=-72, seed=3))
            self.assertEqual(run_main(["wake", "--out", str(out), str(a2)])[0], 0)
            manifest = json.loads((out / "wake" / "manifest.json").read_text())
            self.assertEqual(manifest["recordings"]["A"]["utterances"], 1)
            self.assertEqual(manifest["recordings"]["B"]["utterances"], 2)
            self.assertEqual(sum(1 for c in manifest["clips"] if c["recording"] == "A"), 1)
            self.assertEqual(sum(1 for c in manifest["clips"] if c["recording"] == "B"), 2)

    def test_expect_match_writes(self):
        samples = phrase_recording([hey_jandal() for _ in range(10)], floor_db=-72)
        with tempfile.TemporaryDirectory() as tmp:
            rec = write_wav(Path(tmp) / "r.wav", samples)
            code, text = run_main(["wake", "--out", str(Path(tmp) / "out"), "--expect", "10", str(rec)])
            self.assertEqual(code, 0, text)

    def test_written_clip_is_16k_mono_s16(self):
        with tempfile.TemporaryDirectory() as tmp:
            rec = write_wav(Path(tmp) / "r.wav", silence(1.5) + tone(1.0) + silence(1.5))
            out = Path(tmp) / "out"
            run_main(["wake", "--out", str(out), str(rec)])
            with wave.open(str(out / "wake" / "r_1.wav")) as w:
                self.assertEqual((w.getframerate(), w.getnchannels(), w.getsampwidth()), (RATE, 1, 2))

    def test_rerun_removes_this_recordings_stale_clips_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            out = tmp / "out"
            (out / "wake" / "rejected").mkdir(parents=True)
            stale = [out / "wake" / "Session-1_7.wav", out / "wake" / "rejected" / "Session-1_8.wav"]
            other = out / "wake" / "Session-10_1.wav"  # a different recording whose name starts the same way
            for p in stale + [other]:
                p.write_bytes(b"x")
            rec = write_wav(tmp / "Session 1.wav", silence(1.5) + tone(1.0) + silence(1.5))
            code, text = run_main(["wake", "--out", str(out), str(rec)])
            self.assertEqual(code, 0, text)
            for p in stale:
                self.assertFalse(p.exists(), p)
            self.assertTrue(other.exists())

    def test_two_recordings_with_the_same_safe_name_are_refused(self):
        with self.assertRaises(SystemExit):
            so.check_stems_unique([Path("a b.wav"), Path("a+b.wav")])  # both become "a-b"

    @unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
    def test_stereo_44k_flac_is_converted_with_ffmpeg(self):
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


class EditTest(unittest.TestCase):
    def test_merge_then_drop_use_detected_numbers(self):
        spans = [(0.0, 1.0), (2.0, 3.0), (4.0, 5.0), (6.0, 7.0), (8.0, 9.0)]
        out = so.apply_edits(spans, merges=[(2, 3)], drops=[5])
        self.assertEqual([sources for _, sources in out], [(1,), (2, 3), (4,)])
        self.assertEqual(out[1][0], (2.0, 5.0))

    def test_merged_and_dropped_is_refused(self):
        with self.assertRaises(SystemExit):
            so.apply_edits([(0.0, 1.0), (2.0, 3.0)], merges=[(1, 2)], drops=[2])

    def test_out_of_range_edit_is_refused(self):
        with self.assertRaises(SystemExit):
            so.apply_edits([(0.0, 1.0)], merges=[], drops=[3])

    def test_merge_argument_must_be_a_range(self):
        with self.assertRaises(SystemExit):
            so.parse_merge("17")
        self.assertEqual(so.parse_merge("17+18"), (17, 18))


class TereoTest(unittest.TestCase):
    def _tereo_recording(self, alone_s: float = 0.5, carrier_s: float = 0.9, extra_front: int = 0,
                         split_first: bool = False) -> list[int]:
        """68 utterances: alone (alone_s) then carrier (carrier_s), 1.5 s apart. Options add a noise utterance at the
        front, or split the first alone utterance into two pieces 0.6 s apart (for --merge)."""
        samples = silence(1.5)
        for _ in range(extra_front):
            samples += tone(0.5, freq=500.0) + silence(1.5)
        for i in range(2 * len(WORDS)):
            if i == 0 and split_first:
                samples += tone(0.3, freq=150.0) + silence(0.6) + tone(0.3, freq=150.0) + silence(1.5)
                continue
            length = alone_s if i % 2 == 0 else carrier_s
            samples += tone(length, freq=180.0 + 3 * i) + silence(1.5)
        return samples

    def test_sixty_eight_utterances_map_in_order_alone_then_carrier(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = write_wav(tmp / "owner_tereo.wav", self._tereo_recording())
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), str(rec)])
            self.assertEqual(code, 0, text)
            clips = json.loads((out / "manifest.json").read_text())["clips"]
            self.assertEqual(len(clips), 68)
            for k, word in enumerate(WORDS):
                alone, carrier = clips[2 * k], clips[2 * k + 1]
                self.assertEqual((alone["file"], alone["variant"]), (f"owner/{word['id']}.wav", "alone"))
                self.assertEqual((carrier["file"], carrier["variant"]), (f"owner/{word['id']}_carrier.wav", "carrier"))
                self.assertEqual(alone["spoken"], word["text"])
                self.assertEqual(carrier["spoken"], f"I said {word['text']}")
                self.assertTrue((out / carrier["file"]).is_file())

    def test_merge_joins_a_split_word_into_one_utterance(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = write_wav(tmp / "owner_tereo.wav", self._tereo_recording(carrier_s=1.5, split_first=True))
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), "--merge", "1+2", str(rec)])
            self.assertEqual(code, 0, text)
            self.assertEqual(len(json.loads((out / "manifest.json").read_text())["clips"]), 68)

    def test_without_the_merge_a_split_word_is_refused_with_the_table(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = write_wav(tmp / "owner_tereo.wav", self._tereo_recording(carrier_s=1.5, split_first=True))
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), str(rec)])
            self.assertEqual(code, 2)
            self.assertIn("69 utterances", text.replace("tereo: ", ""))
            self.assertIn("index  start_s", text)
            self.assertFalse((out / "manifest.json").exists())

    def test_drop_removes_an_extra_utterance(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = write_wav(tmp / "owner_tereo.wav", self._tereo_recording(extra_front=1))
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), "--drop", "1", str(rec)])
            self.assertEqual(code, 0, text)

    def test_pair_check_refuses_equal_length_carriers_unless_forced(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = write_wav(tmp / "owner_tereo.wav", self._tereo_recording(alone_s=0.5, carrier_s=0.5))
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), str(rec)])
            self.assertEqual(code, 2)
            self.assertIn("Pair check failed", text)
            self.assertFalse((out / "manifest.json").exists())
            code, text = run_main(["tereo", "--out", str(out), "--force", str(rec)])
            self.assertEqual(code, 0, text)

    def test_wrong_count_prints_timings_and_writes_nothing(self):
        samples = silence(1.5)
        for i in range(2 * len(WORDS) - 1):
            samples += tone(0.5 if i % 2 == 0 else 0.9, freq=180.0 + i) + silence(1.5)
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            rec = write_wav(tmp / "owner_tereo.wav", samples)
            out = tmp / "out"
            code, text = run_main(["tereo", "--out", str(out), str(rec)])
            self.assertEqual(code, 2)
            self.assertIn("67 utterances after --merge/--drop, expected 68", text)
            rows = [line for line in text.splitlines() if line.strip()[:1].isdigit()]
            self.assertEqual(len(rows), 67)
            self.assertFalse((out / "manifest.json").exists())
            self.assertFalse((out / "owner").exists())

    def test_tereo_takes_one_recording(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            a = write_wav(tmp / "a.wav", silence(1.0))
            b = write_wav(tmp / "b.wav", silence(1.0))
            with self.assertRaises(SystemExit):
                so.main(["tereo", "--out", str(tmp / "out"), str(a), str(b)])


class AdaptiveWakeTest(unittest.TestCase):
    def _spans(self, samples: list[int], expect: int | None) -> list:
        return so.find_wake_spans(pcm_of(samples), expect)

    def test_reverb_tail_with_rt60_half_a_second_gives_ten_of_ten(self):
        # Each phrase is followed by a tail that falls 60 dB in 0.5 s (amplitude 10^(-6 t)). The gaps are 1.5 s of room.
        tail = lambda t: 10 ** (-6 * t)  # noqa: E731
        phrases = [hey_jandal() + tone(1.0, db=-25, envelope=tail) for _ in range(10)]
        found = self._spans(phrase_recording(phrases, floor_db=-72), expect=10)
        self.assertEqual(len(found), 10)

    def test_pause_noise_twelve_db_above_the_lead_in_floor_does_not_bridge_phrases(self):
        # Floor -72 dBFS; the pauses inside the run are noise at -60 dBFS (12 dB above the floor), 0.4 s each.
        samples = noise(1.5, -72, seed=1)
        for k in range(10):
            samples += hey_jandal()
            samples += noise(0.4, -60, seed=10 + k) if k < 9 else noise(1.5, -72, seed=50)
        self.assertEqual(len(self._spans(samples, expect=10)), 10)

    def test_casual_hey_with_a_035_s_internal_pause_stays_one_clip(self):
        samples = noise(1.5, -72, seed=2) + casual_hey_jandal() + noise(1.5, -72, seed=3)
        self.assertEqual(len(self._spans(samples, expect=None)), 1)

    def test_ten_reps_with_short_04_s_pauses_split_to_ten(self):
        samples = silence(1.5)
        for k in range(10):
            samples += hey_jandal() + silence(0.4 if k < 9 else 1.5)
        self.assertEqual(len(self._spans(samples, expect=10)), 10)
        self.assertEqual(len(self._spans(samples, expect=None)), 10)

    def test_a_phrase_touching_the_first_frame_is_flagged(self):
        found = self._spans(hey_jandal() + silence(1.5), expect=None)
        self.assertEqual([edge for _, edge in found], [True])

    @unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
    def test_an_unreadable_recording_is_skipped_and_the_others_are_written(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            bad = tmp / "bad.m4a"
            bad.write_bytes(b"not audio at all")
            good = write_wav(tmp / "good.wav", silence(1.5) + tone(1.0) + silence(1.5))
            out = tmp / "out"
            code, text = run_main(["wake", "--out", str(out), str(bad), str(good)])
            self.assertEqual(code, 2, text)
            self.assertIn("ffmpeg could not read it", text)
            self.assertTrue((out / "wake" / "good_1.wav").exists())


class OutLocationTest(unittest.TestCase):
    def test_outside_the_repository_is_allowed(self):
        with tempfile.TemporaryDirectory() as tmp:
            so.check_out_location(Path(tmp) / "out")  # no exception

    def test_inside_the_repository_and_not_ignored_is_refused(self):
        with self.assertRaises(SystemExit):
            so.check_out_location(REPO / "scripts" / "tests" / "not_ignored_out")

    def test_inside_the_repository_and_git_ignored_is_allowed(self):
        # build/ is git-ignored in this repository (.gitignore), so a path under it is accepted.
        so.check_out_location(REPO / "build" / "splitter-test")


if __name__ == "__main__":
    unittest.main()
