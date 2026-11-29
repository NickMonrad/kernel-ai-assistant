"""Tests for scripts/wake_threshold_sweep.py (#2018). Synthetic data only."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPT_DIR))

import wake_threshold_sweep as sweep  # noqa: E402


def _item(item_id, cls, scores, subset=None):
    return sweep.Item(item_id=item_id, cls=cls, subset=subset, scores=scores)


def _row(threshold, genuine, near_miss, owner_natural=4, owner_clone=19):
    return {
        "threshold": threshold,
        "genuine_accepted": genuine,
        "genuine_total": 625,
        "owner_natural_accepted": owner_natural,
        "owner_clone_accepted": owner_clone,
        "near_miss_accepted": near_miss,
        "near_miss_total": 700,
    }


class WakePhraseMatcherTest(unittest.TestCase):
    def test_accepts_production_forms(self):
        for text in ["hey jandal", "Hi Jandel", "a handal", "hey hando", "hey jando", "A, Jandal"]:
            self.assertTrue(sweep.contains_wake_phrase(text), text)

    def test_rejects_non_wake_text(self):
        for text in ["jandal", "hey there", "candle", "hello world"]:
            self.assertFalse(sweep.contains_wake_phrase(text), text)


class Float32BoundaryTest(unittest.TestCase):
    def test_score_equal_to_float32_threshold_fast_accepts(self):
        threshold = 0.69
        score = sweep.f32(threshold)  # what the Kotlin detector stores for 0.69f
        outcome = sweep.run_item(_item("a", "genuine", [score]), lambda f: False, 0.5, threshold)
        self.assertEqual(sweep.Outcome(True, 0), outcome)

    def test_score_just_below_threshold_is_verified(self):
        outcome = sweep.run_item(_item("a", "near_miss", [0.68]), lambda f: False, 0.5, 0.69)
        self.assertEqual(sweep.Outcome(False, 1), outcome)


class RunItemTest(unittest.TestCase):
    def test_verifier_accept_stops_at_first_accepting_frame(self):
        calls = []

        def verdict(frame):
            calls.append(frame)
            return frame == 2

        outcome = sweep.run_item(_item("a", "genuine", [0.6, 0.6, 0.6, 0.9]), verdict, 0.5, 0.69)
        self.assertEqual(sweep.Outcome(True, 3), outcome)
        self.assertEqual([0, 1, 2], calls)

    def test_scores_below_low_are_ignored_without_verifier(self):
        def verdict(frame):
            raise AssertionError("verifier must not run below the low threshold")

        outcome = sweep.run_item(_item("a", "background_speech", [0.1, 0.49, None]), verdict, 0.5, 0.69)
        self.assertEqual(sweep.Outcome(False, 0), outcome)

    def test_missing_verdict_fails_loudly(self):
        with self.assertRaises(KeyError):
            sweep.make_verdict(_item("x", "genuine", []), {})(3)


class SelectKneeTest(unittest.TestCase):
    def test_rule_picks_highest_near_miss_cut_per_genuine_point(self):
        rows = [
            _row(0.65, 500, 90),
            _row(0.70, 499, 80),   # 10 nm / (1/625*100=0.16pp) = 62.5
            _row(0.75, 480, 60),   # 30 nm / (20/625*100=3.2pp) = 9.4
        ]
        self.assertEqual(0.70, sweep.select_knee(rows)["threshold"])

    def test_owner_loss_disqualifies_a_row(self):
        rows = [
            _row(0.65, 500, 90, owner_clone=19),
            _row(0.70, 499, 40, owner_clone=18),  # best ratio, but loses an owner item
            _row(0.75, 480, 60, owner_clone=19),
        ]
        self.assertEqual(0.75, sweep.select_knee(rows)["threshold"])

    def test_no_qualifying_row_raises(self):
        rows = [_row(0.65, 500, 90), _row(0.70, 500, 90)]
        with self.assertRaises(ValueError):
            sweep.select_knee(rows)


class EvaluateTest(unittest.TestCase):
    def test_counts_by_class_and_owner_subset(self):
        items = [
            _item("g1", "genuine", [0.9], subset="owner-natural"),
            _item("g2", "genuine", [0.6, 0.6], subset="cloned-1736"),
            _item("n1", "near_miss", [0.6]),
        ]
        verdicts = {"g2@0": False, "g2@1": True, "n1@0": False}
        row = sweep.evaluate(items, verdicts, 0.5, 0.69, {"S21": 500.0})
        self.assertEqual(2, row["genuine_accepted"])
        self.assertEqual(1, row["owner_natural_accepted"])
        self.assertEqual(1, row["owner_clone_accepted"])
        self.assertEqual(0, row["near_miss_accepted"])
        self.assertEqual(1.0, row["genuine_verifier_calls_mean"])
        self.assertEqual(500.0, row["genuine_verify_ms_mean_S21"])


class SweepValuesTest(unittest.TestCase):
    def test_inclusive_steps_without_float_drift(self):
        values = sweep.sweep_values(0.65, 0.95, 0.01)
        self.assertEqual(31, len(values))
        self.assertEqual(0.88, values[23])
        self.assertEqual(0.95, values[-1])


class CliTest(unittest.TestCase):
    def test_cli_writes_csv_and_markdown(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            items_path = tmp_path / "items.json"
            items_path.write_text(
                '{"items": [{"id": "g", "class": "genuine", "subset": "owner-natural", "scores": [0.95]},'
                ' {"id": "n", "class": "near_miss", "subset": null, "scores": [0.7, 0.6]}]}'
            )
            verdicts_path = tmp_path / "verdicts.jsonl"
            verdicts_path.write_text('{"key": "n@1", "text": "hey jandal"}\n')
            out_csv = tmp_path / "out.csv"
            out_md = tmp_path / "out.md"
            rc = sweep.main([
                "--items", str(items_path), "--verdicts", str(verdicts_path),
                "--start", "0.65", "--stop", "0.66", "--step", "0.01",
                "--out-csv", str(out_csv), "--out-md", str(out_md),
            ])
            self.assertEqual(0, rc)
            self.assertIn("threshold,genuine_accepted", out_csv.read_text().splitlines()[0])
            self.assertIn("Knee (select_knee)", out_md.read_text())


if __name__ == "__main__":
    unittest.main()
