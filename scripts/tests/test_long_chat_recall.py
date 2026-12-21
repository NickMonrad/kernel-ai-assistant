#!/usr/bin/env python3
"""Tests for the recall mode of scripts/device/long_chat_thinking_driver.py (#2878).

Coverage:
- plan: facts at turns 2/5/9/14/20/27, one probe per fact at turns 30-40, input-safe text
- seeded fact values: a new seed gives new values, the same seed gives the same plan, values keep their shapes
- filler: no media, weather, list, call, timer, message or memory-save words (these open apps or tools)
- parse_turn_log: logged fields parsed; missing fields are None; TTFT=-1 is None; tool calls and memory saves counted
- contains_exact: whole-token, case-insensitive match
- summarise_run: a missed fact, an unanswered probe, a tool call in a filler turn, an aborted run (focus lost) and a
  clean complete run; each negative case must be flagged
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

PHONE_ACTION_WORDS = re.compile(r"\b(alarm|remind|reminder|call|message|text|list|timer|remember|save|note|send)\b", re.I)
SAVE_TRIGGER_WORDS = re.compile(r"\b(keep|kept|keeping|remember|save|saved|note|mention|store|record|will not)\b", re.I)

FULL_LOG = "\n".join([
    "D/KernelOOM(1): native_tokens=3120 app_estimate=3051 next_turn_tokens=210 projected=3300 threshold=6144 proactive_reset=true",
    "D/KernelAI(1): history_replay_selection reason=proactive mode=TRIGGER tier=STANDARD budget=4096 kept=6 dropped=14",
    "D/KernelOOM(1): turn_context native_tokens=3400 app_estimate=3390 window=8192",
    "I/LiteRtInferenceEngine(1): LiteRT benchmark: init=1.2s, TTFT=0.85s, prefill=812 tokens @ 410.5 tokens/s, decode=40 tokens @ 18.2 tokens/s [backend=GPU]",
    "I/LiteRtInferenceEngine(1): Generation complete: total=12345ms, TTFT=850ms, visibleChunks=40 [backend=GPU] thermal=0 tier=NORMAL headroom=0.91",
    "D/LiteRtInferenceEngine(1): thinking_off_for_pass reason=lowRoom",
])
MISSING_FIELDS_LOG = "D/KernelOOM(1): turn_context native_tokens=none app_estimate=812 window=8192"
SEED = 2878


def clean_rows(seed=SEED):
    """A complete, valid run: every probe answered with its own value."""
    facts = {f.key: f for f in driver.build_facts(seed)}
    rows = []
    for step in driver.build_recall_plan(seed):
        row = {"run_seed": str(seed), "turn": str(step.turn), "kind": step.kind, "fact": step.fact or "",
               "expected": step.expected or "", "tool_calls": "", "focus_jandal": "True", "reply": ""}
        if step.kind == "probe":
            row["reply"] = f"The answer is {facts[step.fact].expected}."
        rows.append(row)
    return rows


class PlanTest(unittest.TestCase):
    def test_facts_at_plant_turns_and_probes_at_turns_30_to_40(self) -> None:
        plan = driver.build_recall_plan(SEED)
        self.assertEqual(len(plan), 40)
        facts = {s.turn: s.fact for s in plan if s.kind == "fact"}
        probes = {s.turn: s.fact for s in plan if s.kind == "probe"}
        self.assertEqual(sorted(facts), [2, 5, 9, 14, 20, 27])
        self.assertEqual(sorted(probes), [30, 32, 34, 36, 38, 40])
        self.assertEqual(sorted(facts.values()), sorted(probes.values()))

    def test_plan_is_reproducible_for_one_seed(self) -> None:
        self.assertEqual(driver.build_recall_plan(SEED), driver.build_recall_plan(SEED))

    def test_each_plant_sentence_contains_its_expected_value(self) -> None:
        for f in driver.build_facts(SEED):
            self.assertIn(f.expected, f.sentence, f.key)

    def test_texts_are_input_safe(self) -> None:
        for step in driver.build_recall_plan(SEED):
            self.assertRegex(step.text, driver.SAFE_INPUT.pattern, f"turn {step.turn} not input-safe")

    def test_filler_has_no_phone_action_or_tool_trigger_words(self) -> None:
        for text in driver.FILLER:
            self.assertIsNone(driver.FILLER_BANNED.search(text), text)
            self.assertIsNone(PHONE_ACTION_WORDS.search(text), text)

    def test_filler_is_statements_not_questions_or_lookup_requests(self) -> None:
        # A question or an "explain" request makes the model call a lookup tool (#2878 pilot: query_wikipedia).
        for text in driver.FILLER:
            self.assertIsNone(driver.FILLER_QUESTION.search(text), text)

    def test_question_rule_can_fail(self) -> None:
        self.assertIsNotNone(driver.FILLER_QUESTION.search("Explain how a heat pump works."))
        self.assertIsNotNone(driver.FILLER_QUESTION.search("Is it worth it?"))

    def test_no_wording_that_makes_the_model_call_save_memory(self) -> None:
        for step in driver.build_recall_plan(SEED):
            self.assertIsNone(SAVE_TRIGGER_WORDS.search(step.text), f"turn {step.turn} uses a save-trigger word")

    def test_digits_variant_uses_digit_blocks_for_filler(self) -> None:
        plan = driver.build_recall_plan(SEED, "digits", digits=50)
        fillers = [s.text for s in plan if s.kind == "filler"]
        self.assertTrue(fillers)
        for text in fillers:
            self.assertEqual(len(text), 50)
            self.assertTrue(text.isdigit())


class SeededFactsTest(unittest.TestCase):
    def test_a_new_seed_gives_new_values(self) -> None:
        a = {f.key: f.expected for f in driver.build_facts(1001)}
        b = {f.key: f.expected for f in driver.build_facts(1002)}
        for key in a:
            self.assertNotEqual(a[key], b[key], key)

    def test_values_keep_their_shapes(self) -> None:
        for seed in (1, 2878, 99999):
            values = {f.key: f.expected for f in driver.build_facts(seed)}
            self.assertRegex(values["shed_gate"], r"^\d{4}$")
            self.assertRegex(values["cold_room"], r"^2\.\d{2}$")
            self.assertRegex(values["dry_run"], r"^[A-Za-z]+-(Dry|Trial|Pilot)$")
            self.assertRegex(values["bench_rig"], r"^[A-Za-z]+ [A-Za-z]+$")
            self.assertRegex(values["workshop_lead"], r"^[A-Za-z]+ [A-Za-z]+$")
            self.assertRegex(values["depot_cabinet"], r"^\d{5}$")

    def test_same_seed_gives_same_values(self) -> None:
        self.assertEqual(driver.build_facts(SEED), driver.build_facts(SEED))


class ParseTurnLogTest(unittest.TestCase):
    def test_logged_fields_are_parsed(self) -> None:
        f = driver.parse_turn_log(FULL_LOG)
        self.assertEqual(f["native_tokens"], 3400)
        self.assertEqual(f["app_estimate"], 3390)
        self.assertTrue(f["reset"])
        self.assertEqual((f["replay_kept"], f["replay_dropped"]), (6, 14))
        self.assertEqual(f["ttft_ms"], 850)
        self.assertEqual(f["visible_chunks"], 40)
        self.assertEqual(f["prefill_tokens"], 812)
        self.assertEqual(f["prefill_tps"], 410.5)
        self.assertEqual(f["decode_tokens"], 40)
        self.assertEqual(f["decode_tps"], 18.2)
        self.assertEqual(f["thermal"], "0")
        self.assertEqual(f["thermal_tier"], "NORMAL")
        self.assertEqual(f["headroom"], 0.91)
        self.assertEqual(f["backend"], "GPU")
        self.assertEqual(f["thinking"], "off")
        self.assertEqual(f["memory_saves"], 0)
        self.assertEqual(f["tool_calls"], "")
        self.assertTrue(f["generation_logged"])
        self.assertFalse(f["blank"])
        self.assertFalse(f["overflow"])

    def test_ttft_minus_one_is_null_not_a_time(self) -> None:
        log = FULL_LOG.replace("TTFT=850ms, visibleChunks=40", "TTFT=-1ms, visibleChunks=0")
        f = driver.parse_turn_log(log)
        self.assertIsNone(f["ttft_ms"])
        self.assertEqual(f["visible_chunks"], 0)

    def test_missing_log_fields_are_none(self) -> None:
        f = driver.parse_turn_log(MISSING_FIELDS_LOG)
        self.assertIsNone(f["native_tokens"])
        self.assertEqual(f["app_estimate"], 812)
        self.assertIsNone(f["reset"])
        self.assertIsNone(f["ttft_ms"])
        self.assertIsNone(f["prefill_tps"])
        self.assertIsNone(f["decode_tps"])
        self.assertIsNone(f["thermal"])
        self.assertIsNone(f["thinking"])
        self.assertIsNone(f["rag_tiers"])
        self.assertIsNone(f["battery_temp_c"])
        self.assertFalse(f["generation_logged"] is True and f["ttft_ms"] is not None)

    def test_turn_with_no_generation_lines_is_not_generation_logged(self) -> None:
        f = driver.parse_turn_log("")
        self.assertFalse(f["generation_logged"])
        self.assertIsNone(f["native_tokens"])
        self.assertIsNone(f["replay_kept"])
        self.assertFalse(f["overflow"])

    def test_tool_call_and_intent_are_recorded(self) -> None:
        log = FULL_LOG + "\nD/KernelAI(1): event_seq: tool_call name=save_memory argsLen=108 args={}"
        self.assertEqual(driver.parse_turn_log(log)["tool_calls"], "save_memory")
        log2 = "D/KernelAI(1): NativeIntentHandler.handle: intent=get_weather"
        self.assertEqual(driver.parse_turn_log(log2)["tool_calls"], "get_weather")

    def test_memory_save_is_counted_from_the_app_log_line(self) -> None:
        log = FULL_LOG + "\nD/KernelAI(1): SaveMemorySkill: stored core memory \u2014 'The spare key cabinet'"
        self.assertEqual(driver.parse_turn_log(log)["memory_saves"], 1)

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


class SummariseRunTest(unittest.TestCase):
    def test_clean_complete_run_scores_six_and_is_valid(self) -> None:
        s = driver.summarise_run(clean_rows(), str(SEED))
        self.assertEqual(s["score_out_of_6"], 6)
        self.assertTrue(s["complete"])
        self.assertTrue(s["valid"])
        self.assertEqual(s["missed"], [])

    def test_missed_fact_is_reported_by_key(self) -> None:
        rows = clean_rows()
        for r in rows:
            if r["kind"] == "probe" and r["fact"] == "shed_gate":
                r["reply"] = "I do not know the code."
        s = driver.summarise_run(rows, str(SEED))
        self.assertEqual(s["score_out_of_6"], 5)
        self.assertEqual(s["missed"], ["shed_gate"])
        self.assertTrue(s["complete"])

    def test_unanswered_probe_is_a_miss_and_makes_the_run_incomplete(self) -> None:
        rows = [r for r in clean_rows() if int(r["turn"]) <= 35]
        s = driver.summarise_run(rows, str(SEED))
        self.assertEqual(s["probes_planned"], 6)
        self.assertEqual(s["score_out_of_6"], 3)
        self.assertEqual(len(s["missed"]), 3)
        self.assertFalse(s["complete"])

    def test_tool_call_in_a_filler_turn_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[0]["tool_calls"] = "get_weather"  # turn 1 is filler
        s = driver.summarise_run(rows, str(SEED))
        self.assertFalse(s["valid"])
        self.assertEqual(s["invalid"][0]["turn"], "1")
        self.assertIn("get_weather", s["invalid"][0]["why"])

    def test_focus_lost_stops_the_run_as_incomplete_and_invalid(self) -> None:
        rows = [r for r in clean_rows() if int(r["turn"]) <= 20]
        rows[-1]["focus_jandal"] = "False"
        s = driver.summarise_run(rows, str(SEED))
        self.assertFalse(s["complete"])
        self.assertFalse(s["valid"])
        self.assertTrue(any(x["why"] == "focus left Jandal" for x in s["invalid"]))

    def test_no_rows_scores_zero_and_is_incomplete(self) -> None:
        s = driver.summarise_run([], str(SEED))
        self.assertEqual(s["score_out_of_6"], 0)
        self.assertFalse(s["complete"])


class ScoreRowsLegacyTest(unittest.TestCase):
    def test_missed_fact_and_missing_reply_are_reported(self) -> None:
        rows = [
            {"kind": "probe", "fact": "bench_rig", "expected": "Larkspur Seven", "reply": "It was Larkspur Seven."},
            {"kind": "probe", "fact": "shed_gate", "expected": "3142", "reply": "I do not know the code."},
            {"kind": "probe", "fact": "dry_run", "expected": "Bramble-Dry", "reply": ""},
        ]
        score = driver.score_rows(rows)
        self.assertEqual(score["recalled"], 1)
        self.assertEqual(score["missed"], ["shed_gate", "dry_run"])
        self.assertEqual(score["no_reply_found"], ["dry_run"])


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
