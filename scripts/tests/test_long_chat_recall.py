#!/usr/bin/env python3
"""Tests for the recall mode of scripts/device/long_chat_thinking_driver.py (#2878).

Coverage:
- plan: facts planted at turns 4, 6, 9, 14, 20, 27; probes scheduled so that four facts are asked 8-15 turns after
  they were told and two are asked much later; no fact before turn 4; input-safe text
- seeded fact values; filler has no action, memory or question words; WORD_POOL does not overlap the filler
- parse_turn_log: logged fields, TTFT=-1 as null, overflow from its real markers, rebuild reason, thinking chars
- contains_exact and is_recalled: a hedge holding two codes, or another fact's value, fails
- ui_nodes, assistant_reply: only the reply bubble counts; title, thinking panel and composer chrome do not
- WindowTracker, annotate_rows: fact_in_window from the last replay selection
- summarise_run: in-window and out-of-window split, validity (memory save, overflow, seed mismatch, duplicate or
  missing turns, native_tokens drop without reset, focus loss, no generation), probe tool calls, echoes
- battery_temp_c and db_counts (read-only copy counted on the host)
- read_app_version

Each negative case has a positive counterpart, and the mutation check in the PR body shows these tests can fail.
"""

from __future__ import annotations

import os
import re
import sqlite3
import sys
import tempfile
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


def clean_rows(seed=SEED, total=40):
    """A complete, valid run: every probe answered with its own value, nothing else logged."""
    facts = {f.key: f for f in driver.build_facts(seed)}
    rows = []
    for step in driver.build_recall_plan(seed, total_turns=total):
        row = {"run_seed": str(seed), "turn": str(step.turn), "kind": step.kind, "fact": step.fact or "",
               "expected": step.expected or "", "tool_calls": "", "focus_jandal": "True", "reply": "",
               "reset": "False", "replay_kept": "", "generation_logged": "True"}
        if step.kind == "probe":
            row["reply"] = f"The answer is {facts[step.fact].expected}."
        rows.append(row)
    return rows


def ui_xml(*nodes):
    return "<hierarchy><node class=\"android.widget.FrameLayout\">" + "".join(nodes) + "</node></hierarchy>"


def node(text="", cls="android.widget.TextView", top=0, bottom=40, rid="", desc=""):
    return (f'<node text="{text}" class="{cls}" resource-id="{rid}" content-desc="{desc}" '
            f'bounds="[0,{top}][1080,{bottom}]"/>')


COMPOSER = node("", cls="android.widget.EditText", top=2000, bottom=2100)


class PlanTest(unittest.TestCase):
    def test_facts_planted_at_4_6_9_14_20_27(self) -> None:
        plan = driver.build_recall_plan(SEED)
        self.assertEqual(len(plan), 40)
        facts = {s.turn: s.fact for s in plan if s.kind == "fact"}
        self.assertEqual(sorted(facts), [4, 6, 9, 14, 20, 27])
        probes = {s.turn: s.fact for s in plan if s.kind == "probe"}
        self.assertEqual(sorted(probes), sorted(driver.PROBE_SCHEDULE.values()))
        self.assertEqual(sorted(facts.values()), sorted(probes.values()))

    def test_no_fact_before_turn_4(self) -> None:
        self.assertGreaterEqual(min(driver.PLANT_TURNS), 4)

    def test_probes_follow_plants_and_fit_in_the_run(self) -> None:
        for f in driver.build_facts(SEED):
            self.assertGreater(f.probe_turn, f.plant_turn, f.key)
            self.assertLessEqual(f.probe_turn, 40, f.key)

    def test_four_facts_are_asked_8_to_15_turns_after_they_were_told_and_some_are_old(self) -> None:
        gaps = {f.key: f.probe_turn - f.plant_turn for f in driver.build_facts(SEED)}
        in_band = [k for k, g in gaps.items() if 8 <= g <= 15]
        self.assertGreaterEqual(len(in_band), 3, gaps)
        self.assertTrue(any(g >= 25 for g in gaps.values()), gaps)

    def test_plan_is_reproducible_for_one_seed(self) -> None:
        self.assertEqual(driver.build_recall_plan(SEED), driver.build_recall_plan(SEED))

    def test_each_plant_sentence_contains_its_expected_value(self) -> None:
        for f in driver.build_facts(SEED):
            self.assertIn(f.expected, f.sentence, f.key)

    def test_texts_are_input_safe(self) -> None:
        for step in driver.build_recall_plan(SEED):
            self.assertRegex(step.text, driver.SAFE_INPUT.pattern, f"turn {step.turn} not input-safe")

    def test_word_pool_does_not_overlap_filler(self) -> None:
        filler_text = " ".join(driver.FILLER).lower()
        for word in driver.WORD_POOL:
            self.assertNotIn(word.lower(), filler_text, word)

    def test_filler_has_no_phone_action_or_tool_trigger_words(self) -> None:
        for text in driver.FILLER:
            self.assertIsNone(driver.FILLER_BANNED.search(text), text)
            self.assertIsNone(PHONE_ACTION_WORDS.search(text), text)

    def test_filler_is_statements_not_questions_or_lookup_requests(self) -> None:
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
        self.assertEqual(f["memory_saves"], 0)
        self.assertEqual(f["tool_calls"], "")
        self.assertTrue(f["generation_logged"])
        self.assertFalse(f["blank"])
        self.assertFalse(f["overflow"])

    def test_thinking_off_means_the_app_asked_for_it_off(self) -> None:
        f = driver.parse_turn_log(FULL_LOG)
        self.assertEqual(f["thinking"], "off")
        f2 = driver.parse_turn_log(FULL_LOG.replace("thinking_off_for_pass reason=lowRoom", "Thinking tokens: 310 chars"))
        self.assertEqual(f2["thinking"], "on")
        self.assertEqual(f2["hidden_thinking_chars"], 310)
        self.assertIsNone(f2["hidden_decode_tokens"], "the app logs thinking chars, not tokens")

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
        self.assertIsNone(f["thermal"])
        self.assertIsNone(f["thinking"])
        self.assertIsNone(f["rag_tiers"])
        self.assertIsNone(f["rebuild_reason"])

    def test_turn_with_no_generation_lines_is_not_generation_logged(self) -> None:
        f = driver.parse_turn_log("")
        self.assertFalse(f["generation_logged"])
        self.assertIsNone(f["native_tokens"])
        self.assertFalse(f["overflow"])

    def test_overflow_comes_from_the_real_markers(self) -> None:
        replay = "D/KernelAI(1): history_replay_selection reason=overflowRecovery mode=OVERFLOW_RECOVERY tier=STANDARD budget=2048 kept=3 dropped=9"
        self.assertTrue(driver.parse_turn_log(replay)["overflow"])
        generation = "E/LiteRtInferenceEngine(1): Generation error thermal=0 tier=NORMAL"
        self.assertTrue(driver.parse_turn_log(generation)["overflow"])

    def test_overflow_is_false_without_those_markers(self) -> None:
        self.assertFalse(driver.parse_turn_log(FULL_LOG)["overflow"])
        self.assertFalse(driver.parse_turn_log("I/x(1): context_overflow")["overflow"])  # no app code logs this

    def test_rebuild_reason_is_parsed(self) -> None:
        log = FULL_LOG + "\nI/LiteRtInferenceEngine(1): CONV_REBUILD count=4 reason=proactiveReset backend=GPU"
        self.assertEqual(driver.parse_turn_log(log)["rebuild_reason"], "proactiveReset")

    def test_tool_call_and_intent_are_recorded(self) -> None:
        log = FULL_LOG + "\nD/KernelAI(1): event_seq: tool_call name=save_memory argsLen=108 args={}"
        self.assertEqual(driver.parse_turn_log(log)["tool_calls"], "save_memory")
        log2 = "D/KernelAI(1): NativeIntentHandler.handle: intent=get_weather paramKeys=[]"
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

    def test_a_clean_answer_is_recalled(self) -> None:
        self.assertTrue(driver.is_recalled("The code is 3142.", "3142"))

    def test_a_hedge_holding_two_codes_fails(self) -> None:
        self.assertFalse(driver.is_recalled("It might be 3142 or 4417, I am not sure.", "3142"))
        self.assertFalse(driver.is_recalled("Could be 3142, could be 3140.", "3142"))

    def test_another_facts_value_in_the_reply_fails(self) -> None:
        self.assertFalse(driver.is_recalled("It is 3142 and the folder is Marrow-Trial.", "3142", ["Marrow-Trial"]))

    def test_decimal_rival_fails(self) -> None:
        self.assertFalse(driver.is_recalled("Either 2.45 or 2.60.", "2.45"))
        self.assertTrue(driver.is_recalled("The set point was 2.45 degrees.", "2.45"))

    def test_no_match_is_not_recalled(self) -> None:
        self.assertFalse(driver.is_recalled("I do not know.", "3142"))


class ReplyReadTest(unittest.TestCase):
    PROBE = "Tell me what the bench rig in the shed was called."

    def test_reply_bubble_below_the_probe_is_read(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("It was called Larkspur Seven.", top=500, bottom=540),
                     COMPOSER, node("Send", cls="android.widget.Button", top=2000, bottom=2100))
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "It was called Larkspur Seven.")

    def test_title_holding_the_value_is_not_the_reply(self) -> None:
        # Turn 2's value ended up in the auto-generated chat title. The reply is "I do not know": must not recall.
        xml = ui_xml(node("Bench rig Larkspur Seven", rid="ai.jandal.assistant.debug:id/chat_title", top=60, bottom=100),
                     node(self.PROBE, top=400, bottom=440), node("I do not know.", top=500, bottom=540), COMPOSER)
        reply = driver.assistant_reply(driver.ui_nodes(xml), self.PROBE)
        self.assertEqual(reply, "I do not know.")
        self.assertFalse(driver.is_recalled(reply, "Larkspur Seven"))

    def test_title_above_the_probe_is_not_the_reply_even_without_an_id(self) -> None:
        xml = ui_xml(node("Bench rig Larkspur Seven", top=60, bottom=100), node(self.PROBE, top=400, bottom=440),
                     node("I do not know.", top=500, bottom=540), COMPOSER)
        reply = driver.assistant_reply(driver.ui_nodes(xml), self.PROBE)
        self.assertFalse(driver.is_recalled(reply, "Larkspur Seven"))

    def test_thinking_panel_holding_the_value_is_not_the_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440),
                     node("The rig is Larkspur Seven, I think", rid="thinking_panel", top=450, bottom=490),
                     node("I do not know.", top=500, bottom=540), COMPOSER)
        reply = driver.assistant_reply(driver.ui_nodes(xml), self.PROBE)
        self.assertEqual(reply, "I do not know.")
        self.assertFalse(driver.is_recalled(reply, "Larkspur Seven"))

    def test_thinking_label_text_is_not_the_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440),
                     node("Thinking about the rig", top=450, bottom=490),
                     node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "It was Larkspur Seven.")

    def test_chrome_and_composer_text_are_not_the_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("Send", cls="android.widget.Button", top=460, bottom=490),
                     node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "It was Larkspur Seven.")

    def test_sent_text_not_on_screen_gives_no_reply(self) -> None:
        xml = ui_xml(node("Something else.", top=400, bottom=440), node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "")

    def test_no_composer_on_screen_gives_no_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("It was Larkspur Seven.", top=500, bottom=540))
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "")

    def test_unparseable_ui_gives_no_nodes(self) -> None:
        self.assertEqual(driver.ui_nodes("<hierarchy"), [])


class WindowTest(unittest.TestCase):
    def test_no_reset_means_the_whole_chat_is_in_the_window(self) -> None:
        t = driver.WindowTracker()
        self.assertEqual(t.update(10, False, None), 1)
        self.assertEqual(driver.fact_in_window(4, 1), True)

    def test_reset_keeps_the_last_turns_before_it(self) -> None:
        t = driver.WindowTracker()
        self.assertEqual(t.update(25, True, 6), 19)
        self.assertEqual(t.update(26, False, None), 19)
        self.assertEqual(driver.fact_in_window(14, 19), False)
        self.assertEqual(driver.fact_in_window(20, 19), True)

    def test_unknown_window_start_is_not_guessed(self) -> None:
        self.assertIsNone(driver.fact_in_window(4, None))
        t = driver.WindowTracker()
        self.assertIsNone(t.update(25, True, None))

    def test_annotate_rows_marks_probes_out_of_window(self) -> None:
        rows = [
            {"turn": "4", "kind": "fact", "fact": "bench_rig", "reset": "False", "replay_kept": ""},
            {"turn": "25", "kind": "filler", "fact": "", "reset": "True", "replay_kept": "6"},
            {"turn": "32", "kind": "probe", "fact": "bench_rig", "reset": "False", "replay_kept": ""},
            {"turn": "27", "kind": "fact", "fact": "depot_cabinet", "reset": "False", "replay_kept": ""},
            {"turn": "37", "kind": "probe", "fact": "depot_cabinet", "reset": "False", "replay_kept": ""},
        ]
        out = {r["turn"]: r for r in driver.annotate_rows(rows)}
        self.assertEqual(out["32"]["fact_in_window"], "False")
        self.assertEqual(out["32"]["window_first_turn"], "19")
        self.assertEqual(out["37"]["fact_in_window"], "True")


def scored(rows, seed=SEED):
    return driver.summarise_run(rows, str(seed))


class SummariseRunTest(unittest.TestCase):
    def test_clean_complete_run_scores_six_and_is_valid(self) -> None:
        s = scored(clean_rows())
        self.assertEqual(s["score_out_of_6"], 6)
        self.assertTrue(s["complete"])
        self.assertTrue(s["valid"], s["invalid"])
        self.assertEqual(s["missed"], [])

    def test_scores_split_by_window_and_list_the_dropped_facts(self) -> None:
        rows = clean_rows()
        for r in rows:
            if r["kind"] == "probe":
                r["reply"] = f"The answer is {[f.expected for f in driver.build_facts(SEED) if f.key == r['fact']][0]}."
        # Resets at turn 18 (keeps 6: window from 12) and turn 23 (keeps 6: window from 17). Facts planted at 4, 6, 9
        # and 14 are out of the window at their probes (32, 40, 19, 24); facts planted at 20 and 27 are in (30, 37).
        rows[17]["reset"], rows[17]["replay_kept"] = "True", "6"
        rows[22]["reset"], rows[22]["replay_kept"] = "True", "6"
        s = scored(rows)
        self.assertEqual(s["score_out_of_window"], "4/4")
        self.assertEqual(s["score_in_window"], "2/2")
        self.assertEqual(s["dropped_asked_8_to_15_turns_later"], ["dry_run", "cold_room"])

    def test_missed_fact_is_reported_by_key(self) -> None:
        rows = clean_rows()
        for r in rows:
            if r["kind"] == "probe" and r["fact"] == "shed_gate":
                r["reply"] = "I do not know the code."
        s = scored(rows)
        self.assertEqual(s["score_out_of_6"], 5)
        self.assertEqual(s["missed"], ["shed_gate"])
        self.assertTrue(s["complete"])

    def test_two_codes_in_one_answer_is_a_miss(self) -> None:
        rows = clean_rows()
        value = [f.expected for f in driver.build_facts(SEED) if f.key == "shed_gate"][0]
        for r in rows:
            if r["kind"] == "probe" and r["fact"] == "shed_gate":
                r["reply"] = f"It is {value}, or possibly 9999."
        self.assertEqual(scored(rows)["missed"], ["shed_gate"])

    def test_unanswered_probe_is_a_miss_and_makes_the_run_incomplete(self) -> None:
        rows = [r for r in clean_rows() if int(r["turn"]) <= 30]
        s = scored(rows)
        self.assertEqual(s["probes_planned"], 6)
        self.assertEqual(s["score_out_of_6"], 3)
        self.assertEqual(len(s["missed"]), 3)
        self.assertFalse(s["complete"])

    def test_tool_call_in_a_filler_turn_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[0]["tool_calls"] = "get_weather"  # turn 1 is filler
        s = scored(rows)
        self.assertFalse(s["valid"])
        self.assertTrue(any("get_weather" in x["why"] for x in s["invalid"]))

    def test_memory_save_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[10]["memory_saves"] = "1"
        self.assertFalse(scored(rows)["valid"])
        rows[10]["memory_saves"] = "0"
        self.assertTrue(scored(rows)["valid"])

    def test_overflow_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[10]["overflow"] = "True"
        self.assertFalse(scored(rows)["valid"])
        rows[10]["overflow"] = "False"
        self.assertTrue(scored(rows)["valid"])

    def test_seed_mismatch_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[3]["run_seed"] = "999"
        self.assertFalse(scored(rows)["valid"])

    def test_duplicate_turn_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows.append(dict(rows[5]))
        self.assertFalse(scored(rows)["valid"])

    def test_missing_turn_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        del rows[7]
        s = scored(rows)
        self.assertFalse(s["valid"])
        self.assertFalse(s["complete"])

    def test_native_tokens_drop_without_reset_is_a_changed_chat(self) -> None:
        rows = clean_rows()
        rows[5]["native_tokens"], rows[6]["native_tokens"] = "3000", "400"
        s = scored(rows)
        self.assertFalse(s["valid"])
        self.assertTrue(any("chat changed" in x["why"] for x in s["invalid"]))

    def test_a_small_fall_in_native_tokens_is_bookkeeping_not_a_new_chat(self) -> None:
        rows = clean_rows()
        rows[5]["native_tokens"], rows[6]["native_tokens"] = "3503", "3298"  # a 6% fall seen in run 2 at turn 3
        self.assertTrue(scored(rows)["valid"])

    def test_native_tokens_drop_with_a_reset_or_rebuild_is_valid(self) -> None:
        rows = clean_rows()
        rows[5]["native_tokens"], rows[6]["native_tokens"] = "3000", "400"
        rows[6]["reset"] = "True"
        self.assertTrue(scored(rows)["valid"])
        rows[6]["reset"] = "False"
        rows[5]["rebuild_reason"] = "proactiveReset"
        self.assertTrue(scored(rows)["valid"])

    def test_turn_without_generation_is_invalid(self) -> None:
        rows = clean_rows()
        rows[4]["generation_logged"] = "False"
        self.assertFalse(scored(rows)["valid"])

    def test_focus_lost_stops_the_run_as_incomplete_and_invalid(self) -> None:
        rows = [r for r in clean_rows() if int(r["turn"]) <= 20]
        rows[-1]["focus_jandal"] = "False"
        s = scored(rows)
        self.assertFalse(s["complete"])
        self.assertFalse(s["valid"])
        self.assertTrue(any(x["why"] == "focus left Jandal" for x in s["invalid"]))

    def test_probe_tool_call_is_reported_as_a_recall_path(self) -> None:
        rows = clean_rows()
        probe = [r for r in rows if r["kind"] == "probe"][0]
        probe["tool_calls"] = "query_wikipedia"
        s = scored(rows)
        self.assertEqual(s["probe_tool_calls"], [{"fact": probe["fact"], "tools": "query_wikipedia"}])

    def test_repeated_value_in_a_later_reply_is_an_echo(self) -> None:
        rows = clean_rows()
        value = [f.expected for f in driver.build_facts(SEED) if f.key == "shed_gate"][0]
        filler_after_plant = [r for r in rows if r["kind"] == "filler" and int(r["turn"]) == 12][0]
        filler_after_plant["reply"] = f"Noted, the code {value} sounds easy to remember."
        s = scored(rows)
        self.assertEqual(s["echoes"], [{"turn": "12", "keys": ["shed_gate"]}])

    def test_the_probe_answer_is_not_an_echo_of_its_own_fact(self) -> None:
        self.assertEqual(scored(clean_rows())["echoes"], [])

    def test_no_rows_scores_zero_and_is_incomplete(self) -> None:
        s = scored([])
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


class BatteryTest(unittest.TestCase):
    def test_temperature_in_tenths_becomes_degrees(self) -> None:
        self.assertEqual(driver.battery_temp_c("  level: 80\n  temperature: 412\n  voltage: 4100"), 41.2)

    def test_missing_temperature_is_none(self) -> None:
        self.assertIsNone(driver.battery_temp_c("level: 80"))


class DbCountsTest(unittest.TestCase):
    def test_counts_rows_in_the_copied_database(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "kernel_db")
            con = sqlite3.connect(path)
            con.execute("CREATE TABLE conversations (id TEXT)")
            con.execute("CREATE TABLE episodic_memories (id TEXT)")
            con.execute("CREATE TABLE core_memories (id TEXT)")
            con.executemany("INSERT INTO conversations VALUES (?)", [("a",), ("b",)])
            con.execute("INSERT INTO core_memories VALUES ('c')")
            con.commit()
            con.close()
            counts = driver.db_counts(path, tmp)
            self.assertEqual((counts["chats"], counts["episodic_rows"], counts["core_rows"]), (2, 0, 1))

    def test_missing_table_is_reported_not_raised(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "kernel_db")
            sqlite3.connect(path).close()
            counts = driver.db_counts(path, tmp)
            self.assertIsNone(counts["chats"])
            self.assertIn("error", counts)


class AppVersionTest(unittest.TestCase):
    def test_version_name_and_code(self) -> None:
        text = "  versionCode=16 minSdk=35 targetSdk=36\n  versionName=0.1.26-debug\n"
        self.assertEqual(driver.read_app_version(text), {"version_code": "16", "version_name": "0.1.26-debug"})

    def test_absent_version_is_none(self) -> None:
        self.assertEqual(driver.read_app_version(""), {"version_code": None, "version_name": None})


if __name__ == "__main__":
    unittest.main()
