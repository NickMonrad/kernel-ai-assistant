"""Unit checks for the scoring used by stt_word_capture.py (#2285). Run: python3 -m unittest discover -s scripts/tests"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from stt_word_capture import normalise, score  # noqa: E402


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


if __name__ == "__main__":
    unittest.main()
