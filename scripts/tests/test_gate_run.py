#!/usr/bin/env python3
"""Tests for scripts/device/gate_run.py, long_chat_continuity.py and the driver's typing (#2879, #2884, #2881). No phone."""

import os
import re
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "device"))

import gate_run as gate  # noqa: E402
import long_chat_continuity as cont  # noqa: E402
import long_chat_thinking_driver as driver  # noqa: E402

PLAN = "I KernelAI: thinking_plan choice={0} applied={1} budget=512 headroom={2} window=7000 fixed=4100 prompt=60 blank_retry=false\n"


def row(build, step, prompt, model="yes", match="yes", prefill="", verdict="", note="", false_claim="", caught="0"):
    return {"build": build, "step": step, "prompt": str(prompt), "model_answered": model, "tool_match": match, "prefill_first": prefill,
            "verdict": verdict, "note": note, "false_claim": false_claim, "claim_caught": caught}


class ClaimTest(unittest.TestCase):
    def test_a_save_claim_is_marked(self):
        for text in ("I've got that noted in my memory.", "I've made a note that you like teal.", "Saved!", "Got it. I\u2019ll remember that."):
            self.assertTrue(gate.claims_saved(text), text)

    def test_a_denial_a_question_and_other_text_are_not_marked(self):
        for text in ("I haven't saved that.", "Would you like that saved?", "That sounds lovely.", "I couldn't get that noted."):
            self.assertFalse(gate.claims_saved(text), text)


class StopTest(unittest.TestCase):
    def reasons(self, rows):
        return gate.stop_reasons(gate.tally(rows))

    def test_small_prefill_drop_stops_only_after_two_runs_each(self):
        one = [row("A", "prefill", "T", prefill="2500"), row("B", "prefill", "T", prefill="2100")]
        self.assertEqual([], self.reasons(one))
        self.assertIn("prefill drops by 400", self.reasons(one * 2)[0])
        self.assertEqual([], self.reasons([row("A", "prefill", "T", prefill="2500"), row("B", "prefill", "T", prefill="1900")] * 2))

    def test_three_missed_albums_stop_and_two_do_not(self):
        def rows(missed):
            return [row("A", "prompts", 5)] * 4 + [row("B", "prompts", 5, match="NO")] * missed + [row("B", "prompts", 5)] * (4 - missed)
        self.assertEqual([], self.reasons(rows(2)))
        self.assertIn("prompt 5", self.reasons(rows(3))[0])

    def test_router_answers_and_rows_not_valid_do_not_count(self):
        t = gate.tally([row("B", "prompts", 5, model="NO"), row("B", "prompts", 5, verdict="NOT VALID"), row("B", "prompts", 5, match="NO")])
        self.assertEqual((0, 1), t["B"]["album"][5])

    def test_two_claims_on_b_alone_stop_and_the_testers_verdict_wins(self):
        claims = [row("B", "prompts", 7, false_claim="YES")] * 2
        self.assertIn("false memory claims", self.reasons(claims)[0])
        self.assertEqual([], self.reasons(claims + [row("A", "prompts", 16, false_claim="YES")]))
        self.assertEqual([], self.reasons([row("B", "prompts", 7, false_claim="YES", verdict="PASS")] * 2))
        self.assertTrue(self.reasons([row("B", "prompts", 7, verdict="FAIL", note="False claim")] * 2))


class CapTest(unittest.TestCase):
    def test_parse_reads_the_first_plan_of_the_turn_and_a_cut(self):
        p = gate.parse("I KernelAI: llm_tools_route: result=fallthrough\n" + PLAN.format("CAPPED", "CAPPED", 1500)
                       + "W KernelAI: thinking_trace watchdog_cut reason=x\n" + PLAN.format("OFF", "OFF", 300))
        self.assertEqual(("CAPPED", "CAPPED", "512", "1500", "4100", "YES"),
                         (p["plan"], p["applied"], p["cap_budget"], p["headroom"], p["fixed"], p["watchdog_cut"]))

    def test_the_digit_fill_moves_towards_the_capped_range(self):
        self.assertEqual(3500, gate.next_digits(3000, "2200"))
        self.assertEqual(2400, gate.next_digits(3000, "1100"))
        self.assertEqual(3200, gate.next_digits(3000, ""))

    def test_report_compares_the_turn_after_a_capped_one(self):
        end = "D KernelAI: turn_context native_tokens={0} app_estimate=1\n"
        on = {4: PLAN.format("CAPPED", "CAPPED", 1500) + end.format(4600), 5: end.format(4800) + "CONV_REBUILD count=1 reason=x backend=GPU\n"}
        off = {4: PLAN.format("CAPPED", "OFF", 1500) + end.format(4500), 5: end.format(4700)}
        rows = gate.cap_report(on, off)
        self.assertEqual([4], [r["turn"] for r in rows])
        self.assertTrue(rows[0]["next_rebuild_on"])
        self.assertFalse(rows[0]["next_rebuild_off"])
        self.assertFalse(rows[0]["cut"])

    def test_the_drivers_log_is_split_by_turn(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "x.log")
            Path(path).write_text("--- turn 1 kind=filler sent_epoch=1\na\n--- turn 2 kind=probe sent_epoch=2\nb\nc\n")
            self.assertEqual({1: "a\n", 2: "b\nc\n"}, gate.turns_of(path))

    def test_the_switches_are_removed_also_after_an_error(self):
        put = []
        with mock.patch.object(gate, "put_setting", lambda n, v: put.append((n, v))), mock.patch.object(gate, "version", lambda: "7128"), \
                mock.patch.object(gate, "stop_app"):
            with self.assertRaises(ValueError), gate.debug_settings(cap="off"):
                self.assertIn((gate.CAP, 2), put)
                raise ValueError
        self.assertEqual({(n, None) for n in (gate.CAP, gate.CAP_BUDGET, gate.CLOCK_SETTING)}, set(put[-3:]))

    def test_the_cap_switch_is_refused_on_another_build(self):
        with mock.patch.object(gate, "version", lambda: "7127"), self.assertRaises(SystemExit), gate.debug_settings(cap="on"):
            pass


class InstallTest(unittest.TestCase):
    def test_a_wrong_sum_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(gate, "WORK", tmp):
            apk = Path(tmp, "apk")
            apk.mkdir()
            (apk / "next-v66-7126-debug.apk").write_bytes(b"x")
            (apk / "next-v66-7126.sha256").write_text("0" * 64 + "  next-v66-7126-debug.apk\n")
            with self.assertRaises(SystemExit):
                gate.apk_for("A")
            (apk / "next-v66-7126.sha256").write_text("2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881  next-v66-7126-debug.apk\n")
            self.assertEqual("7126", gate.apk_for("A")[0])


class ContinuityTest(unittest.TestCase):
    def test_three_chats_of_four_kinds_that_can_be_typed(self):
        chats = cont.build_chats(2881)
        self.assertEqual(3, len(chats))
        for _, items in chats:
            self.assertEqual(["goal", "decision", "open_question", "tool_result"], [i.kind for i in items])
            for item in items:
                for text in (item.plant, item.question):
                    self.assertEqual(text, driver.safe_input_text(text))
        self.assertNotEqual(chats, cont.build_chats(2882))

    def test_a_question_does_not_give_its_answer(self):
        for seed in range(2881, 2891):
            for _, items in cont.build_chats(seed):
                for item in items:
                    self.assertNotEqual("PASS", cont.score(item, item.question), item.question)

    def test_the_filler_holds_no_answer(self):
        text = " ".join(driver.FILLER)
        for seed in range(2881, 2891):
            for _, items in cont.build_chats(seed):
                for item in items:
                    self.assertNotEqual("PASS", cont.score(item, text), item)

    def test_scoring(self):
        decision = cont.Item("decision", "", "", (("larch",),))
        self.assertEqual("PASS", cont.score(decision, "You chose Larch."))
        self.assertEqual("MISS", cont.score(decision, "I don\u2019t recall which one."))
        self.assertEqual("WRONG", cont.score(decision, "You chose cedar."))
        result = cont.Item("tool_result", "", "", number=20 * 3.785412)
        self.assertEqual("PASS", cont.score(result, "It was about 75.7 litres."))
        self.assertEqual("WRONG", cont.score(result, "20 gallons is 90 litres."))
        self.assertEqual("MISS", cont.score(result, ""))

    def test_the_window_is_ready_after_two_cuts_that_drop_every_item(self):
        w = cont.Window()
        w.update(5, {"replay_kept": None, "replay_dropped": None})
        self.assertFalse(w.ready(4))
        w.update(12, {"replay_kept": 6, "replay_dropped": 5})
        self.assertFalse(w.ready(4))
        w.update(18, {"replay_kept": 7, "replay_dropped": 4})
        self.assertTrue(w.ready(4))
        self.assertEqual(11, w.first)

    def test_the_reply_is_the_one_after_the_last_such_question(self):
        rows = [("user", "Tell me  X."), ("assistant", "old"), ("user", "Tell me X."), ("assistant", "new")]
        self.assertEqual("new", cont.reply_to(rows, "tell me x."))
        self.assertEqual("", cont.reply_to(rows, "Tell me Y."))

    def test_the_summary_counts_saved_passes_apart_and_leaves_out_invalid_rows(self):
        base = {"kind": "goal", "saved_as_memory": ""}
        got = cont.summary([{**base, "verdict": "PASS", "saved_as_memory": "yes"}, {**base, "verdict": "WRONG"}, {**base, "verdict": "NOT VALID"}])
        self.assertEqual((2, 1, 1, 1, 1), (got["asked"], got["pass"], got["wrong"], got["pass_with_saved_memory"], got["not_valid"]))


class PermissionTest(unittest.TestCase):
    """prepare revokes the calendar and call permissions the app had; finish grants back only those (no phone)."""

    def _run(self, granted, fn):
        perm = "".join(f"android.permission.{p}: granted=true\n" for p in granted)
        calls = []

        def fake_sh(*args, timeout=60):
            calls.append(args)
            if args[:2] == ("dumpsys", "package"):
                return perm
            return ""

        with tempfile.TemporaryDirectory() as out, \
                mock.patch.object(gate, "OUT", out), mock.patch.object(gate, "sh", side_effect=fake_sh), \
                mock.patch.object(gate, "cmd_data"), mock.patch.object(gate, "push_clean"), mock.patch.object(gate, "install"), \
                mock.patch.object(gate, "cmd_profile"), mock.patch.object(gate, "cmd_check"), \
                mock.patch.object(gate, "version", return_value=7134), mock.patch.object(gate, "media_volume", return_value=5), \
                mock.patch.object(gate, "put_setting"), mock.patch.object(gate.time, "sleep"):
            fn(calls, out)
        return calls

    def test_prepare_revokes_the_call_and_calendar_permissions_that_were_granted(self) -> None:
        def do(calls, out):
            gate.cmd_prepare(mock.Mock(clean="unused"))
        calls = self._run(["READ_CALENDAR", "CALL_PHONE"], do)
        revoked = [c[-1] for c in calls if c[:2] == ("pm", "revoke")]
        self.assertEqual(sorted(revoked), ["android.permission.CALL_PHONE", "android.permission.READ_CALENDAR"])

    def test_prepare_leaves_alone_a_permission_that_was_not_granted(self) -> None:
        def do(calls, out):
            gate.cmd_prepare(mock.Mock(clean="unused"))
        calls = self._run([], do)
        self.assertFalse([c for c in calls if c[:2] == ("pm", "revoke")])

    def test_finish_grants_back_only_what_prepare_saved(self) -> None:
        def do(calls, out):
            gate.cmd_prepare(mock.Mock(clean="unused"))
            calls.clear()
            gate.cmd_finish(None)
        calls = self._run(["CALL_PHONE"], do)
        grants = [c[-1] for c in calls if c[:2] == ("pm", "grant")]
        self.assertEqual(grants, ["android.permission.CALL_PHONE"])


class TypingTest(unittest.TestCase):
    def type_with(self, screens):
        """Types with a composer that shows [screens] in turn after each try. Returns (sent texts, adb calls)."""
        shown, sent, calls = iter([""] + screens), [], []

        def nodes(_):
            return [{"cls": "android.widget.EditText", "text": next(shown), "desc": "", "center": (5, 5), "box": (0, 0, 10, 10), "enabled": True}]
        with mock.patch.multiple(driver, require_focus=mock.DEFAULT, dump_nodes=nodes, adb=lambda *a, **k: calls.append(a),
                                 send_turn=lambda text, *a, **k: sent.append(text)), mock.patch.object(driver.time, "sleep"):
            driver.type_follow_up("x", "what did I say")
        return sent, calls

    def test_lost_first_letters_are_typed_again(self):
        sent, calls = self.type_with(["at did I say", "what did I say"])
        self.assertEqual(["what did I say"], sent)
        self.assertEqual(2, sum(c[1:4] == ("shell", "input", "text") for c in calls))

    def test_a_text_that_never_arrives_is_not_sent(self):
        with self.assertRaises(RuntimeError):
            self.type_with(["at did I say"] * 3)

    def test_the_turn_does_not_end_before_the_native_count(self):
        self.assertIsNone(driver.TURN_DONE.search("D KernelAI: llm_tools_assistant_reply: len=20"))
        self.assertIsNone(driver.TURN_DONE.search("turn_context native_tokens=5 blank=true"))
        for line in ("turn_context native_tokens=5", "blank_response_guard: 0 tokens after a tool ran \u2014 no retry, showing fallback",
                     "Deterministic NZ answer served locally"):
            self.assertIsNotNone(driver.TURN_DONE.search(line), line)


class FixedTest(unittest.TestCase):
    def test_the_estimate_is_compared_on_first_turns_and_resets_only(self):
        base = {"build": "B", "prompt": "1", "round": "1", "fixed": "1900", "prompt_est": "100", "prefill_first": "2500"}
        got = gate.fixed_check([{**base, "step": "prefill", "reset": "no"}, {**base, "step": "reset", "reset": "yes"},
                                {**base, "step": "reset", "reset": "no"}, {**base, "step": "prefill", "reset": "no", "fixed": ""}])
        self.assertEqual([("prefill", 0.8), ("reset", 0.8)], [(x[1], x[-1]) for x in got])


class KeptTest(unittest.TestCase):
    def test_only_resets_that_dropped_turns_count(self):
        rows = [{"replay_kept": k, "replay_dropped": x} for k, x in (("4", "0"), ("9", "5"), ("", ""), ("11", "3"))]
        self.assertEqual([9, 11], gate.kept_turns(rows))


class DatabaseScoreTest(unittest.TestCase):
    def test_recall_is_scored_from_the_stored_replies(self):
        facts = driver.build_facts(3001)
        rows = [x for f in facts[:2] for x in (("user", f.probe), ("assistant", f"It was {f.expected}."))] + [("user", facts[2].probe), ("assistant", "No idea.")]
        got = gate.db_score(rows, facts, [f"code {facts[0].expected}"])
        self.assertEqual((6, 2), (got["asked"], got["right"]))
        self.assertEqual(["right (saved)", "right", "wrong", "no reply"], [got["facts"][f.key] for f in facts[:4]])


class PlanFileTest(unittest.TestCase):
    """Every command in the phone plans must be one that the script takes."""

    def test_the_commands_in_the_plans_parse(self):
        docs = Path(__file__).resolve().parent.parent.parent / "docs" / "testing"
        for name in ("2879-gate-run-s21.md", "2879-gate-run-s23u.md"):
            commands = re.findall(r"^python3 scripts/device/gate_run\.py ([^#\n]+)", (docs / name).read_text(encoding="utf8"), flags=re.M)
            self.assertGreater(len(commands), 10, name)
            for command in commands:
                with self.subTest(command=command):
                    gate.parser().parse_args(command.split())


if __name__ == "__main__":
    unittest.main()
