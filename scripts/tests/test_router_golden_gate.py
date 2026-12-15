import json
import pathlib
import tempfile
import unittest

from scripts import router_golden_gate as gate


def row(row_id, status="pass", expect=None):
    return {"id": row_id, "status": status, "expect": expect or {"route": "intent", "intent": "add_to_list"}}


class RouterGoldenGateTest(unittest.TestCase):
    def test_no_change_has_no_problems(self):
        base = {"a.one": row("a.one")}
        self.assertEqual([], gate.find_problems(base, dict(base), ""))

    def test_unnamed_downgrade_fails_and_named_downgrade_passes(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", status="known_fail")}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, "Downgrades a.one on purpose."))

    def test_deleted_row_needs_its_id_named(self):
        base = {"a.one": row("a.one", status="known_fail")}
        self.assertEqual(1, len(gate.find_problems(base, {}, "")))
        self.assertEqual([], gate.find_problems(base, {}, "Deletes a.one (duplicate)."))

    def test_expect_change_needs_its_id_named(self):
        base = {"a.one": row("a.one")}
        head = {"a.one": row("a.one", expect={"route": "fallthrough"})}
        self.assertEqual(1, len(gate.find_problems(base, head, "")))
        self.assertEqual([], gate.find_problems(base, head, "Unrequested: a.one expect"))

    def test_a_longer_id_does_not_name_a_shorter_one(self):
        base = {"lead.text": row("lead.text")}
        head = {}
        self.assertEqual(1, len(gate.find_problems(base, head, "Deletes lead.text_mum_cancel_alarm")))

    def test_a_status_upgrade_is_not_a_problem(self):
        base = {"a.one": row("a.one", status="known_fail")}
        head = {"a.one": row("a.one", status="pass")}
        self.assertEqual([], gate.find_problems(base, head, ""))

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
            body.write_text("Downgrades a.one with the owner's OK.\n", encoding="utf-8")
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
