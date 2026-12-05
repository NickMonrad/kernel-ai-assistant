"""Unit checks for scoring and route parsing in stt_word_capture.py (#2285).

Run: python3 scripts/tests/test_stt_word_capture.py
"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from stt_word_capture import is_valid_trial, normalise, observed_route, score  # noqa: E402

AUTO_ASR = "1796407100.1 15015 15015 I SelectableVoiceInput: Auto STT route=Asr4all mode=Dictation native=skipped"
AUTO_NATIVE = "1796407100.1 15015 15015 I SelectableVoiceInput: Auto STT route=Native mode=Dictation native=true"
ASR_ENGINE = "1796407101.0 15015 15100 I Asr4allSTT: asr4all engine loaded size=M threads=4"
NATIVE_READY = "1796407101.0 15015 15015 I NativeVoiceInput: Android native STT ready: sessionId=7 mode=Dictation backend=Platform"
NATIVE_TIMING = "1796407101.0 15015 15015 I NativeVoiceInput: STT_START_TIMING ready sessionId=7 mode=Dictation backend=Platform"
NOISE = "1796407101.0 15015 15015 D ChatViewModel: voice error — silent retry 1/1"


class ScoreTest(unittest.TestCase):
    def test_normalise_drops_macrons_case_and_punctuation(self):
        self.assertEqual(normalise("Whānau!"), "whanau")

    def test_exact_when_corrected_equals_target_after_normalise(self):
        self.assertEqual(score({"target": "whānau", "corrected": "Whanau."}), (True, True))

    def test_overlap_without_exact_when_one_word_matches(self):
        self.assertEqual(score({"target": "kia ora", "corrected": "kia kaha"}), (False, True))

    def test_no_overlap_when_no_shared_word(self):
        self.assertEqual(score({"target": "kia ora", "corrected": "fano"}), (False, False))

    def test_substring_match_is_not_overlap(self):
        # "ora" is inside "orange" but is not a shared word.
        self.assertEqual(score({"target": "kia ora", "corrected": "orange"}), (False, False))


class ObservedRouteTest(unittest.TestCase):
    def test_auto_decision_wins_over_engine_lines(self):
        self.assertEqual(observed_route([NATIVE_READY, AUTO_ASR]), "asr4all")

    def test_auto_native_decision(self):
        self.assertEqual(observed_route([AUTO_NATIVE, ASR_ENGINE]), "native")

    def test_last_auto_decision_in_window_is_used(self):
        self.assertEqual(observed_route([AUTO_NATIVE, AUTO_ASR]), "asr4all")

    def test_fixed_asr4all_attributed_by_engine_line(self):
        self.assertEqual(observed_route([NOISE, ASR_ENGINE]), "asr4all")

    def test_fixed_native_attributed_by_native_ready_line(self):
        self.assertEqual(observed_route([NOISE, NATIVE_READY]), "native")

    def test_native_start_timing_line_counts_as_native(self):
        self.assertEqual(observed_route([NATIVE_TIMING]), "native")

    def test_no_route_line_gives_none(self):
        self.assertIsNone(observed_route([NOISE]))

    def test_empty_window_gives_none(self):
        self.assertIsNone(observed_route([]))


class ValidTrialTest(unittest.TestCase):
    def test_mic_not_open_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "MIC_NOT_OPEN"}))

    def test_route_mismatch_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "ROUTE_MISMATCH"}))

    def test_no_ptt_button_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "NO_PTT_BUTTON"}))

    def test_no_transcript_stays_valid(self):
        self.assertTrue(is_valid_trial({"result": "NO_TRANSCRIPT"}))

    def test_ok_stays_valid(self):
        self.assertTrue(is_valid_trial({"result": "OK"}))


if __name__ == "__main__":
    unittest.main()
