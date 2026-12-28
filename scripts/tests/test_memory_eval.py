#!/usr/bin/env python3
"""Tests for scripts/memory_eval.py and the evidence rules for memory evaluation records (#1813)."""

from __future__ import annotations

import contextlib
import copy
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SCRIPTS))

import memory_eval  # noqa: E402
import publish_test_evidence as publisher  # noqa: E402
import summarise_test_evidence_metrics as summariser  # noqa: E402

COMMIT = "a" * 40
EXTRACTION = {
    "written": 4, "supported": 3, "made_up": 1, "unwanted": 0, "not_from_user": 0, "extra": 0, "duplicates": 0,
    "facts_expected": 3, "facts_stored": 3, "held_facts": 1, "false_replacements": 0, "replaced_facts": 0, "stale_kept": 0,
    "history_kept": 0, "forget_requests": 0, "forgotten_restored": 0, "error_points": 3,
    "precision": 0.75, "recall": 1.0, "false_replacement_rate": 0.0, "made_up_rate": 0.25,
}
RECALL = {
    "questions": 0, "answerable": 0, "correct": 0, "missed": 0, "updated": 0, "stale": 0, "unknowable": 0,
    "correctly_unknown": 0, "correct_rate": None, "stale_rate": None, "correctly_unknown_rate": None,
}
REPORT = {
    "format": 1,
    "info": {
        "scenario_set": "draft-2", "commit": COMMIT, "model": "Gemma 4 E-4B", "backend": "GPU", "context_tokens": 7000,
        "android_device": "SM-S918B", "android_api": 36, "hardware_tier": "FLAGSHIP",
        "started_at": "2026-12-23T01:02:03Z", "prompt_versions": ["0123456789ab"], "peak_rss_kb": 5, "max_thermal_status": 1,
        "planned_runs": 2, "can_get_numbers_wrong": False, "reduced_precision_load": False,
    },
    "totals": {
        "runs": 2, "scored": 2, "passed": 1, "chats_distilled": 3, "chat_ms_median": 9000, "chat_ms_max": 12000,
        "extraction": EXTRACTION, "recall": RECALL,
        "by_category": {"addition": {"extraction": EXTRACTION, "recall": RECALL}},
    },
    "scenarios": [
        {"id": "add-second-dog", "category": "addition", "repeat": 1, "scored": True, "passed": True,
         "failure_category": None, "failures": []},
        {"id": "add-second-dog", "category": "addition", "repeat": 2, "scored": True, "passed": False,
         "failure_category": "made_up", "failures": ["made up (nobody said rex): \"Has a dog called Rex.\""]},
    ],
}


def evidence(totals_only=False, **changes):
    record = memory_eval.build_evidence(
        copy.deepcopy(REPORT), device="s23u", commit=COMMIT, branch="dev", pr=None, totals_only=totals_only)
    record.update(changes)
    return record


def valid(record):
    return summariser.validate_record(record, [])


class DocTest(unittest.TestCase):
    def test_committed_list_matches_the_scenario_file(self):
        self.assertEqual(0, memory_eval.main(["doc", "--check"]))

    def test_every_scenario_and_question_is_listed(self):
        data = json.loads(memory_eval.SCENARIOS.read_text(encoding="utf-8"))
        text = memory_eval.render_doc(data)
        for scenario in data["scenarios"]:
            self.assertIn(scenario["id"], text)
            for question in scenario["questions"]:
                self.assertIn(question["ask"], text)


class EvidenceTest(unittest.TestCase):
    def test_fictional_run_is_valid_evidence(self):
        record = evidence()
        self.assertEqual((True, []), valid(record))
        self.assertEqual(["add-second-dog", "add-second-dog#2"], [c["name"] for c in record["cases"]])
        self.assertEqual("s23-ultra", record["device"]["id"])

    def test_private_run_is_valid_and_carries_no_text(self):
        record = evidence(totals_only=True)
        self.assertEqual((True, []), valid(record))
        self.assertEqual([], record["cases"])
        text = json.dumps(record)
        for private in ("dog", "Rex", "draft-2"):
            self.assertNotIn(private, text)

    def test_private_record_with_text_is_refused(self):
        with_case = evidence(totals_only=True, cases=evidence()["cases"])
        with_files = evidence(totals_only=True, artifact_refs=["recording.json"])
        with_extra = evidence(totals_only=True)
        with_extra["memory_eval"]["sample_query"] = "where do I live"
        with_category = evidence(totals_only=True)
        with_category["memory_eval"]["by_category"]["my real question"] = {"extraction": EXTRACTION, "recall": RECALL}
        relabelled = evidence(suite="memory_eval_private")
        without_numbers = evidence(totals_only=True)
        del without_numbers["memory_eval"]
        for record in (with_case, with_files, with_extra, with_category, relabelled, without_numbers):
            self.assertFalse(valid(record)[0])
            self.assertTrue(publisher._memory_eval_errors(record, SCRIPTS / "testdata/test_evidence.schema.json"))

    def test_private_counts_must_add_up(self):
        record = evidence(totals_only=True)
        record["summary"]["failed"] = 0
        self.assertIn("summary_total_mismatch", valid(record)[1])

    def test_private_free_text_fields_are_limited(self):
        schema = SCRIPTS / "testdata/test_evidence.schema.json"
        for change in ({"branch": "my real question"}, {"run_id": "on_device-my real question"}, {"release": "my real question"}):
            self.assertTrue(publisher._memory_eval_errors(evidence(totals_only=True, **change), schema), change)
        record = evidence(totals_only=True)
        record["model"]["name"] = "my real question"
        self.assertTrue(publisher._memory_eval_errors(record, schema))
        for branch in ("dev", "feat/1813-memory-eval"):
            self.assertEqual([], publisher._memory_eval_errors(evidence(totals_only=True, branch=branch), schema))

    def test_text_is_refused_outside_the_committed_scenarios(self):
        other_set, other_id = copy.deepcopy(REPORT), copy.deepcopy(REPORT)
        other_set["info"]["scenario_set"] = "private-1"
        other_id["scenarios"][0]["id"] = "my-real-chat"
        for report in (other_set, other_id):
            build = lambda totals_only: memory_eval.build_evidence(  # noqa: E731
                report, device="s23u", commit=COMMIT, branch="dev", pr=None, totals_only=totals_only)
            with self.assertRaisesRegex(ValueError, "totals-only") as raised:
                build(False)
            self.assertNotIn("my-real-chat", str(raised.exception))
            self.assertTrue(valid(build(True))[0])

    def test_publisher_refuses_text_outside_the_committed_scenarios(self):
        schema = SCRIPTS / "testdata/test_evidence.schema.json"
        self.assertEqual([], publisher._memory_eval_errors(evidence(), schema))
        other_set, other_id = evidence(), evidence()
        other_set["memory_eval"]["scenario_set"] = "private-1"
        other_id["cases"][0]["name"] = "my-real-chat"
        for record in (other_set, other_id):
            self.assertTrue(publisher._memory_eval_errors(record, schema))

    def test_android_version_comes_from_the_phone(self):
        self.assertEqual(36, evidence()["device"]["android_api"])

    def test_wrong_phone_or_commit_is_refused(self):
        with self.assertRaisesRegex(ValueError, "SM-S918B"):
            memory_eval.build_evidence(REPORT, device="s21", commit=COMMIT, branch="dev", pr=None, totals_only=False)
        with self.assertRaisesRegex(ValueError, "recorded commit"):
            memory_eval.build_evidence(REPORT, device="s23u", commit="b" * 40, branch="dev", pr=None, totals_only=False)


def killed_after(runs_done: int, planned: int, *, scored: int | None = None, stopped: str | None = None) -> dict:
    """A report for a run that stopped after [runs_done] of [planned] runs, the way the phone writes it after every scenario."""
    report = copy.deepcopy(REPORT)
    report["info"]["planned_runs"] = planned
    if stopped:
        report["info"]["stopped_early"] = stopped
    report["totals"]["runs"] = runs_done
    report["totals"]["scored"] = runs_done if scored is None else scored
    report["scenarios"] = (report["scenarios"] * planned)[:runs_done]
    return report


class CompletenessTest(unittest.TestCase):
    schema = SCRIPTS / "testdata/test_evidence.schema.json"

    def build(self, report, **kwargs):
        return memory_eval.build_evidence(
            report, device="s23u", commit=COMMIT, branch="dev", pr=None, totals_only=False, **kwargs)

    def test_every_planned_run_scored_is_complete(self):
        record = self.build(REPORT)
        self.assertTrue(record["memory_eval"]["complete"])
        self.assertEqual((2, 2), (record["memory_eval"]["planned_runs"], record["memory_eval"]["scored"]))

    def test_killed_after_3_of_8_is_refused_and_never_complete(self):
        report = killed_after(3, 8)
        with self.assertRaisesRegex(ValueError, "3 of 8 planned runs"):
            self.build(report)
        record = self.build(report, allow_incomplete=True)
        self.assertFalse(record["memory_eval"]["complete"])
        self.assertEqual([], publisher._memory_eval_errors(record, self.schema))

    def test_one_run_with_nothing_scored_is_not_complete(self):
        report = killed_after(1, 1, scored=0)
        with self.assertRaisesRegex(ValueError, "incomplete"):
            self.build(report)
        self.assertFalse(self.build(report, allow_incomplete=True)["memory_eval"]["complete"])

    def test_a_run_with_an_unscored_run_is_not_complete(self):
        report = killed_after(2, 2, scored=1)
        self.assertFalse(self.build(report, allow_incomplete=True)["memory_eval"]["complete"])

    def test_a_run_stopped_by_heat_is_not_complete(self):
        report = killed_after(2, 2, stopped="too hot for 15 minutes")
        self.assertFalse(self.build(report, allow_incomplete=True)["memory_eval"]["complete"])

    def test_precision_is_recorded_in_the_evidence(self):
        report = copy.deepcopy(REPORT)
        report["info"]["can_get_numbers_wrong"] = True
        report["info"]["reduced_precision_load"] = True
        record = self.build(report)
        self.assertTrue(record["memory_eval"]["can_get_numbers_wrong"])
        self.assertTrue(record["memory_eval"]["reduced_precision_load"])
        self.assertEqual([], publisher._memory_eval_errors(record, self.schema))

    def test_a_dirty_build_commit_is_refused(self):
        with self.assertRaisesRegex(ValueError, "40-character"):
            memory_eval.build_evidence(REPORT, device="s23u", commit=COMMIT + "-dirty", branch="dev", pr=None, totals_only=False)


class PublisherTest(unittest.TestCase):
    def publish(self, folder, *args):
        argv = ["--source", "on_device", "--pr", "1", "--commit", COMMIT, "--allow-pr-mismatch", "--dry-run", *args]
        with mock.patch.object(publisher, "_publish_to_branch") as push, \
                mock.patch.object(sys, "argv", ["publish_test_evidence.py", *argv]), \
                contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()) as err:
            try:
                publisher.main()
                code = 0
            except SystemExit as exit_:
                code = exit_.code
        return code, push.called, err.getvalue()

    def test_both_kinds_publish(self):
        for totals_only in (False, True):
            with self.subTest(totals_only=totals_only), tempfile.TemporaryDirectory() as folder:
                path = Path(folder) / "evidence.json"
                path.write_text(json.dumps(evidence(totals_only=totals_only)), encoding="utf-8")
                self.assertEqual((0, True, ""), self.publish(folder, "--input", str(path)))

    def test_a_file_beside_a_private_record_stops_the_publish(self):
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "evidence.json").write_text(json.dumps(evidence(totals_only=True)), encoding="utf-8")
            (Path(folder) / "notes.md").write_text("a private question", encoding="utf-8")
            code, pushed, err = self.publish(folder, "--input-dir", folder)
            self.assertEqual((1, False), (code, pushed))
            self.assertIn("alone", err)

    def test_a_private_record_with_cases_stops_the_publish(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "evidence.json"
            path.write_text(json.dumps(evidence(totals_only=True, cases=evidence()["cases"])), encoding="utf-8")
            code, pushed, _ = self.publish(folder, "--input", str(path))
            self.assertEqual((1, False), (code, pushed))


if __name__ == "__main__":
    unittest.main()
