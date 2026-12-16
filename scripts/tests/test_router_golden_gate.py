import json
import pathlib
import tempfile
import unittest

from scripts import router_golden_gate as gate

SECTION = "## Unrequested changes\n\n"


def row(row_id, status="pass", expect=None, **fields):
    out = {"id": row_id, "status": status, "expect": expect or {"route": "intent", "intent": "add_to_list"}}
    out.update(fields)
    return out


class RouterGoldenGateTest(unittest.TestCase):
    def test_no_change_has_no_problems(self):
        base = {"a.one": row("a.one")}
        self.assertEqual([], gate.find_problems(base, dict(base), ""))

    def test_unnamed_downgrade_fails_and_named_downgrade_passes(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", status="known_fail")}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Downgrades a.one on purpose."))

    def test_deleted_row_needs_its_id_named(self):
        base = {"a.one": row("a.one", status="known_fail")}
        self.assertEqual(1, len(gate.find_problems(base, {}, "")))
        self.assertEqual([], gate.find_problems(base, {}, SECTION + "Deletes a.one (duplicate)."))

    def test_expect_change_needs_its_id_named(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", expect={"route": "fallthrough"})}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Unrequested: a.one expect"))

    def test_a_longer_id_does_not_name_a_shorter_one(self):
        base = {"lead.text": row("lead.text")}
        head = {}
        self.assertEqual(1, len(gate.find_problems(base, head, SECTION + "Deletes lead.text_mum_cancel_alarm")))

    def test_a_status_upgrade_is_not_a_problem(self):
        base = {"a.one": row("a.one", status="known_fail")}
        head = {"a.one": row("a.one", status="pass")}
        self.assertEqual([], gate.find_problems(base, head, ""))

    def test_known_fail_to_decision_is_flagged(self):
        base = {"a.one": row("a.one", status="known_fail", observed="FallThrough(bestGuess=null)")}
        head = {"a.one": row("a.one", status="decision")}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Moves a.one to decision."))

    def test_decision_to_pass_is_flagged(self):
        base = {"a.one": row("a.one", status="decision")}
        head = {"a.one": row("a.one", status="pass")}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Upgrades a.one to pass."))

    def test_observed_change_needs_its_id_named(self):
        base = {"a.one": row("a.one", status="known_fail", observed="FallThrough(bestGuess=null)")}
        head = {"a.one": row("a.one", status="known_fail", observed="RegexMatch(cancel_alarm, {})")}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Re-records a.one."))

    def test_phrase_change_needs_its_id_named(self):
        base = {"a.one": row("a.one", phrase="set an alarm")}
        head = {"a.one": row("a.one", phrase="set an alarm for 7")}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Fixes the phrase of a.one."))

    def test_config_change_needs_its_id_named(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", config={"input": "voice"})}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Retags a.one as voice."))

    def test_tag_set_change_needs_its_id_named(self):
        base = {"a.one": row("a.one", tags=["holdout", "direct"])}
        head = {"a.one": row("a.one", tags=["direct"])}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, SECTION + "Drops holdout from a.one."))

    def test_tag_reorder_is_not_a_problem(self):
        base = {"a.one": row("a.one", tags=["holdout", "direct"])}
        head = {"a.one": row("a.one", tags=["direct", "holdout"])}
        self.assertEqual([], gate.find_problems(base, head, ""))

    def test_names_outside_the_section_do_not_count(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", status="known_fail")}
        body = "Downgrades a.one on purpose.\n\n" + SECTION + "Nothing here."
        self.assertEqual(1, len(gate.find_problems(base, head, body)))

    def test_missing_section_with_changes_fails(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", status="known_fail")}
        problems = gate.find_problems(base, head, "No section here; a.one is mentioned anyway.")
        self.assertEqual(1, len(problems))
        self.assertIn("## Unrequested changes", problems[0])
        self.assertIn("a.one", problems[0])

    def test_missing_section_without_changes_is_fine(self):
        base = {"a.one": row("a.one")}
        self.assertEqual([], gate.find_problems(base, dict(base), "No section, no changes."))

    def test_section_ends_at_the_next_level_two_heading(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", status="known_fail")}
        body = SECTION + "Downgrades it on purpose.\n\n## Evidence\n\na.one is mentioned here too."
        self.assertEqual(1, len(gate.find_problems(base, head, body)))

    def test_main_reads_files_and_exits_non_zero_on_problem(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp, "base.jsonl")
            head = pathlib.Path(tmp, "head.jsonl")
            body = pathlib.Path(tmp, "body.md")
            base.write_text(json.dumps(row("a.one")) + "\n", encoding="utf-8")
            head.write_text(json.dumps(row("a.one", status="decision")) + "\n", encoding="utf-8")
            body.write_text("No naming here.\n", encoding="utf-8")
            args = ["--base", str(base), "--head", str(head), "--pr-body", str(body)]
            self.assertEqual(1, gate.main(args))
            body.write_text(SECTION + "Downgrades a.one with the owner's OK.\n", encoding="utf-8")
            self.assertEqual(0, gate.main(args))

    def test_missing_base_table_skips_the_gate(self):
        with tempfile.TemporaryDirectory() as tmp:
            head = pathlib.Path(tmp, "head.jsonl")
            body = pathlib.Path(tmp, "body.md")
            head.write_text(json.dumps(row("a.one")) + "\n", encoding="utf-8")
            body.write_text("", encoding="utf-8")
            args = ["--base", str(pathlib.Path(tmp, "absent.jsonl")), "--head", str(head), "--pr-body", str(body)]
            self.assertEqual(0, gate.main(args))


if __name__ == "__main__":
    unittest.main()
