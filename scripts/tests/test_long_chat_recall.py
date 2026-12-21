#!/usr/bin/env python3
"""Tests for the recall mode of scripts/device/long_chat_thinking_driver.py (#2878).

Coverage:
- plan: facts at turns 2/5/9/14/20/27, one probe per fact at turns 30-40, input-safe prose, no phone-action words
- digits variant fills filler turns with digit blocks
- parse_turn_log: logged fields parsed; a missing log field is None (missing-field case)
- contains_exact: whole-token, case-insensitive match
- score_rows: a missed fact and a probe with no reply are both reported
- reply_after_probe and texts_from_ui_xml: reply read from the chat text after the probe
- read_app_version: versionName and versionCode, None when absent
"""

from __future__ import annotations

import random
import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR / "device"))

import long_chat_thinking_driver as driver  # noqa: E402

SAVE_TRIGGER_WORDS = re.compile(r"\b(keep|kept|keeping|remember|save|saved|note|mention|store|record|will not)\b", re.I)
PHONE_ACTION_WORDS = re.compile(r"\b(alarm|remind|reminder|call|message|text|list|timer|remember|save|note|send)\b", re.I)

FULL_LOG = "\n".join([
    "D/KernelOOM(1): native_tokens=3120 app_estimate=3051 next_turn_tokens=210 projected=3300 threshold=6144 proactive_reset=true",
    "D/KernelAI(1): history_replay_selection reason=proactive mode=TRIGGER tier=STANDARD budget=4096 kept=6 dropped=14",
    "D/KernelOOM(1): turn_context native_tokens=3400 app_estimate=3390 window=8192",
    "I/LiteRtInferenceEngine(1): LiteRT benchmark: init=1.2s, TTFT=0.85s, prefill=812 tokens @ 410.5 tokens/s, decode=40 tokens @ 18.2 tokens/s [backend=GPU]",
    "I/LiteRtInferenceEngine(1): Generation complete: total=12345ms, TTFT=850ms, visibleChunks=40 [backend=GPU] thermal=NONE tier=NORMAL headroom=0.91",
    "D/LiteRtInferenceEngine(1): thinking_off_for_pass reason=lowRoom",
])

MISSING_FIELDS_LOG = "D/KernelOOM(1): turn_context native_tokens=none app_estimate=812 window=8192"


class PlanTest(unittest.TestCase):
    def test_facts_at_plant_turns_and_probes_at_turns_30_to_40(self) -> None:
        plan = driver.build_recall_plan()
        self.assertEqual(len(plan), 40)
        facts = {s.turn: s.fact for s in plan if s.kind == "fact"}
        probes = {s.turn: s.fact for s in plan if s.kind == "probe"}
        self.assertEqual(sorted(facts), [2, 5, 9, 14, 20, 27])
        self.assertEqual(sorted(probes), [30, 32, 34, 36, 38, 40])
        self.assertEqual(sorted(facts.values()), sorted(probes.values()))

    def test_texts_are_input_safe_and_free_of_phone_action_words(self) -> None:
        for step in driver.build_recall_plan():
            self.assertRegex(step.text, driver.SAFE_INPUT.pattern, f"turn {step.turn} not input-safe")
            if step.kind == "filler":
                self.assertIsNone(PHONE_ACTION_WORDS.search(step.text), f"turn {step.turn} has a phone-action word")

    def test_no_wording_that_makes_the_model_call_save_memory(self) -> None:
        for step in driver.build_recall_plan():
            self.assertIsNone(SAVE_TRIGGER_WORDS.search(step.text), f"turn {step.turn} uses a save-trigger word")

    def test_digits_variant_uses_digit_blocks_for_filler(self) -> None:
        plan = driver.build_recall_plan("digits", digits=50, rng=random.Random(1))
        fillers = [s.text for s in plan if s.kind == "filler"]
        self.assertTrue(fillers)
        for text in fillers:
            self.assertEqual(len(text), 50)
            self.assertTrue(text.isdigit())

    def test_facts_are_synthetic_values_in_expected_form(self) -> None:
        expected = {f.key: f.expected for f in driver.FACTS}
        self.assertEqual(expected["shed_gate"], "3142")
        self.assertEqual(expected["cold_room"], "2.75")
        self.assertEqual(expected["depot_cabinet"], "60218")
        self.assertEqual(len(expected), 6)


class ParseTurnLogTest(unittest.TestCase):
    def test_logged_fields_are_parsed(self) -> None:
        f = driver.parse_turn_log(FULL_LOG)
        self.assertEqual(f["native_tokens"], 3400)
        self.assertEqual(f["app_estimate"], 3390)
        self.assertTrue(f["reset"])
        self.assertEqual((f["replay_kept"], f["replay_dropped"]), (6, 14))
        self.assertEqual(f["ttft_ms"], 850)
        self.assertEqual(f["prefill_tokens"], 812)
        self.assertEqual(f["prefill_tps"], 410.5)
        self.assertEqual(f["decode_tokens"], 40)
        self.assertEqual(f["decode_tps"], 18.2)
        self.assertEqual(f["thermal"], "NONE")
        self.assertEqual(f["thermal_tier"], "NORMAL")
        self.assertEqual(f["headroom"], 0.91)
        self.assertEqual(f["backend"], "GPU")
        self.assertEqual(f["thinking"], "off")
        self.assertEqual(f["memory_saves"], 0)
        self.assertFalse(f["blank"])
        self.assertFalse(f["overflow"])

    def test_memory_save_is_counted_from_the_app_log_line(self) -> None:
        log = FULL_LOG + "\nD/KernelAI(1): SaveMemorySkill: stored core memory \u2014 'The spare key cabinet'"
        self.assertEqual(driver.parse_turn_log(log)["memory_saves"], 1)

    def test_missing_log_fields_are_none(self) -> None:
        # Only a turn_context with no native count, no generation-complete, no benchmark and no reset line.
        f = driver.parse_turn_log(MISSING_FIELDS_LOG)
        self.assertIsNone(f["native_tokens"])
        self.assertEqual(f["app_estimate"], 812)
        self.assertIsNone(f["reset"])
        self.assertIsNone(f["ttft_ms"])
        self.assertIsNone(f["prefill_tps"])
        self.assertIsNone(f["decode_tps"])
        self.assertIsNone(f["thermal"])
        self.assertIsNone(f["thinking"])
        # RAG tiers and battery temperature are never logged on main, so they are always None.
        self.assertIsNone(f["rag_tiers"])
        self.assertIsNone(f["battery_temp_c"])

    def test_empty_log_gives_all_none_and_no_crash(self) -> None:
        f = driver.parse_turn_log("")
        self.assertIsNone(f["native_tokens"])
        self.assertIsNone(f["replay_kept"])
        self.assertFalse(f["overflow"])

    def test_last_occurrence_wins_for_repeated_lines(self) -> None:
        log = FULL_LOG + "\nD/KernelOOM(1): turn_context native_tokens=5000 app_estimate=4900 window=8192"
        self.assertEqual(driver.parse_turn_log(log)["native_tokens"], 5000)


class ExactMatchTest(unittest.TestCase):
    def test_whole_token_match_only(self) -> None:
        self.assertTrue(driver.contains_exact("The code is 3142.", "3142"))
        self.assertFalse(driver.contains_exact("The code is 31420.", "3142"))
        self.assertFalse(driver.contains_exact("Code 1314 only.", "3142"))

    def test_case_insensitive_and_decimal(self) -> None:
        self.assertTrue(driver.contains_exact("the bench rig is larkspur seven", "Larkspur Seven"))
        self.assertTrue(driver.contains_exact("It was 2.75 degrees.", "2.75"))
        self.assertFalse(driver.contains_exact("It was 2.750 degrees.", "2.75"))


class ScoreTest(unittest.TestCase):
    def test_missed_fact_and_missing_reply_are_reported(self) -> None:
        rows = [
            {"kind": "probe", "fact": "bench_rig", "expected": "Larkspur Seven", "reply": "It was Larkspur Seven."},
            {"kind": "probe", "fact": "shed_gate", "expected": "3142", "reply": "I do not know the code."},
            {"kind": "probe", "fact": "dry_run", "expected": "Bramble-Dry", "reply": ""},
            {"kind": "filler", "fact": "", "expected": "", "reply": ""},
        ]
        score = driver.score_rows(rows)
        self.assertEqual(score["probes"], 3)
        self.assertEqual(score["recalled"], 1)
        self.assertAlmostEqual(score["score"], 1 / 3)
        self.assertEqual(score["missed"], ["shed_gate", "dry_run"])
        self.assertEqual(score["no_reply_found"], ["dry_run"])

    def test_no_probes_gives_no_score(self) -> None:
        score = driver.score_rows([{"kind": "filler"}])
        self.assertIsNone(score["score"])
        self.assertEqual(score["probes"], 0)


class ReplyReadTest(unittest.TestCase):
    XML = (
        '<hierarchy><node text="" class="android.view.View">'
        '<node text="Tell me what the bench rig in the shed was called." class="android.widget.TextView"/>'
        '<node text="It was called Larkspur Seven." class="android.widget.TextView"/>'
        '<node text="Send" class="android.widget.Button"/>'
        "</node></hierarchy>"
    )

    def test_reply_follows_probe_and_drops_chrome(self) -> None:
        texts = driver.texts_from_ui_xml(self.XML)
        reply = driver.reply_after_probe(texts, "Tell me what the bench rig in the shed was called.")
        self.assertEqual(reply, "It was called Larkspur Seven.")

    def test_probe_not_on_screen_gives_empty_reply(self) -> None:
        texts = driver.texts_from_ui_xml(self.XML)
        self.assertEqual(driver.reply_after_probe(texts, "A different probe."), "")

    def test_unparseable_ui_gives_no_text(self) -> None:
        self.assertEqual(driver.texts_from_ui_xml("<hierarchy"), [])


class AppVersionTest(unittest.TestCase):
    def test_version_name_and_code(self) -> None:
        text = "  versionCode=16 minSdk=35 targetSdk=36\n  versionName=0.1.26-debug\n"
        self.assertEqual(driver.read_app_version(text), {"version_code": "16", "version_name": "0.1.26-debug"})

    def test_absent_version_is_none(self) -> None:
        self.assertEqual(driver.read_app_version(""), {"version_code": None, "version_name": None})


if __name__ == "__main__":
    unittest.main()
