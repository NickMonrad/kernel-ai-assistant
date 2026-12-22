#!/usr/bin/env python3
"""Tests for the recall mode of scripts/device/long_chat_thinking_driver.py (#2878).

Coverage:
- facts: planted at 4, 6, 9, 14, 20, 27; the two old facts on fixed probe turns; seeded values and shapes
- Scheduler: an adaptive fact is asked on the first free turn after the window passes its plant turn; older first when
  two are due together; a fact still in the window is asked at the end; resume rebuilds the asked set and the window
- simulated chunked runs on the real reset turns of run 2 (S21 and S23U): a resumed run matches an unbroken one
- filler: no action, memory or question words; one FILLER_BANNED definition
- parse_turn_log: opening and end counts, one-shot title replays ignored, RAG trace fields or not_run, passes,
  hidden_decode_tokens_est, overflow markers, tool calls, memory saves, TTFT -1 as null
- reader: thinking indicator makes the reply unread; a "Thinking" label is dropped, a reply starting with it is kept;
  title and thinking panel never count; the Send button is matched exactly
- recall: whole-token match, hedges with two codes or another run value fail
- WindowTracker, tracker_from_rows, annotate_rows
- summarise_run: in/out split, probe gaps, unread replies, not_run RAG turns, validity (opening count strict,
  memory save, overflow, seed, duplicate or missing turns, generation, focus, tool call)
- rag_joins: the fact's own message and an echo injected since the last reset, and "not_run" when a turn has no line
- db_counts, battery_temp_c, hidden_decode_tokens_est, read_app_version
"""

from __future__ import annotations

import csv
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR / "device"))

import long_chat_thinking_driver as driver  # noqa: E402

PHONE_ACTION_WORDS = re.compile(r"\b(alarm|remind|reminder|call|message|text|list|timer|remember|save|note|send)\b", re.I)
SAVE_TRIGGER_WORDS = re.compile(r"\b(keep|kept|keeping|remember|save|saved|note|mention|store|record|will not)\b", re.I)

# Real resets from run 2 (turn -> kept turns), read from the saved CSVs of the old driver.
# Read from the raw run-2 logs with parse_turn_log (replay reason proactiveReset; the title replay at turn 3 is excluded).
RUN2_S21_RESETS = {11: 8, 17: 8, 24: 8, 30: 8, 36: 11}
RUN2_S23U_RESETS = {8: 7, 12: 9, 16: 8, 19: 8, 22: 9, 25: 9, 29: 7, 34: 9, 38: 11}

FULL_LOG = "\n".join([
    "D/KernelOOM(1): native_tokens=3120 app_estimate=3051 next_turn_tokens=210 projected=3300 threshold=6144 proactive_reset=true",
    "D/KernelAI(1): history_replay_selection reason=proactiveReset mode=TRIGGER tier=STANDARD budget=4096 kept=6 dropped=14",
    "D/KernelOOM(1): turn_context native_tokens=3400 app_estimate=3390 window=8192",
    "I/LiteRtInferenceEngine(1): LiteRT benchmark: init=1.2s, TTFT=0.85s, prefill=812 tokens @ 410.5 tokens/s, decode=40 tokens @ 18.2 tokens/s [backend=GPU]",
    "I/LiteRtInferenceEngine(1): Generation complete: total=12345ms, TTFT=850ms, visibleChunks=40 [backend=GPU] thermal=0 tier=NORMAL headroom=0.91",
    "D/LiteRtInferenceEngine(1): thinking_off_for_pass reason=lowRoom",
])
SEED = 2878


def fact(key, seed=SEED):
    return {f.key: f for f in driver.build_facts(seed)}[key]


def simulate(resets, resume_at=None, total=40, seed=SEED):
    """Turn decisions for a run whose window-changing replays happen at [resets] (turn -> kept). With resume_at, the run
    stops after that turn and continues from rows only, the way a resumed chunk does."""
    facts = driver.build_facts(seed)
    rows = []
    sched = driver.Scheduler(facts, total)
    tracker = driver.WindowTracker()
    for turn in range(1, total + 1):
        if resume_at and turn == resume_at + 1:
            asked = {r["fact"]: int(r["turn"]) for r in rows if r["kind"] == "probe"}
            sched = driver.Scheduler(facts, total, asked=asked)
            tracker = driver.tracker_from_rows(rows)
        kind, key, reason = sched.decide(turn, tracker.first)
        if kind == "probe":
            sched.asked[key] = turn
        kept = resets.get(turn)
        tracker.update(turn, kept is not None, kept)
        plant = {f.key: f.plant_turn for f in facts}
        rows.append({
            "turn": str(turn), "kind": kind, "fact": key or "", "probe_reason": reason or "",
            "probe_gap": str(turn - plant[key]) if kind == "probe" else "",
            "replay_reason": "proactiveReset" if kept is not None else "",
            "replay_kept": "" if kept is None else str(kept),
            "window_first_turn": "" if tracker.first is None else str(tracker.first),
        })
    return rows


def decisions(rows):
    return [(r["kind"], r["fact"], r["probe_reason"]) for r in rows]


def clean_rows(seed=SEED, total=40, resets=None):
    """A complete, valid run from the scheduler: every probe answered with its own value, nothing else logged."""
    facts = {f.key: f for f in driver.build_facts(seed)}
    rows = []
    for row in simulate(resets or {}, total=total, seed=seed):
        row.update({"run_seed": str(seed), "expected": "", "tool_calls": "", "focus_jandal": "True", "reply": "",
                    "generation_logged": "True", "reset": "False", "reply_status": "ok"})
        if row["kind"] == "probe":
            row["expected"] = facts[row["fact"]].expected
            row["reply"] = f"The answer is {facts[row['fact']].expected}."
        elif row["kind"] in ("filler", "fact"):
            row["reply"] = "Noted."
        rows.append(row)
    for i, row in enumerate(rows):  # end count per turn; each opening equals the previous end count
        row["native_tokens"] = str(3000 + 10 * i)
        row["opening_native_tokens"] = "" if i == 0 else str(3000 + 10 * (i - 1))
    return rows


def ui_xml(*nodes):
    return "<hierarchy><node class=\"android.widget.FrameLayout\">" + "".join(nodes) + "</node></hierarchy>"


def node(text="", cls="android.widget.TextView", top=0, bottom=40, rid="", desc="", clickable="false"):
    return (f'<node text="{text}" class="{cls}" resource-id="{rid}" content-desc="{desc}" clickable="{clickable}" '
            f'bounds="[0,{top}][1080,{bottom}]"/>')


COMPOSER = node("", cls="android.widget.EditText", top=2000, bottom=2100)


def send_center(nodes):
    button = driver.send_button(nodes)
    return button["center"] if button else None


class FactLayoutTest(unittest.TestCase):
    def test_plant_turns_and_old_facts_on_fixed_probe_turns(self) -> None:
        facts = driver.build_facts(SEED)
        self.assertEqual(sorted(f.plant_turn for f in facts), [4, 6, 9, 14, 20, 23])
        self.assertEqual(fact("bench_rig").fixed_probe_turn, 32)
        self.assertEqual(fact("shed_gate").fixed_probe_turn, 40)
        for key in ("dry_run", "cold_room", "workshop_lead", "depot_cabinet"):
            self.assertIsNone(fact(key).fixed_probe_turn, key)

    def test_no_fact_before_turn_4(self) -> None:
        self.assertGreaterEqual(min(f.plant_turn for f in driver.build_facts(SEED)), 4)

    def test_each_plant_sentence_contains_its_expected_value(self) -> None:
        for f in driver.build_facts(SEED):
            self.assertIn(f.expected, f.sentence, f.key)

    def test_values_keep_their_shapes_and_change_with_the_seed(self) -> None:
        a = {f.key: f.expected for f in driver.build_facts(1001)}
        b = {f.key: f.expected for f in driver.build_facts(1002)}
        for key in a:
            self.assertNotEqual(a[key], b[key], key)
        for seed in (1, 2878, 99999):
            v = {f.key: f.expected for f in driver.build_facts(seed)}
            self.assertRegex(v["shed_gate"], r"^\d{4}$")
            self.assertRegex(v["cold_room"], r"^2\.\d{2}$")
            self.assertRegex(v["dry_run"], r"^[A-Za-z]+-(Dry|Trial|Pilot)$")
            self.assertRegex(v["bench_rig"], r"^[A-Za-z]+ [A-Za-z]+$")
            self.assertRegex(v["workshop_lead"], r"^[A-Za-z]+ [A-Za-z]+$")
            self.assertRegex(v["depot_cabinet"], r"^\d{5}$")

    def test_word_pool_does_not_overlap_filler(self) -> None:
        filler_text = " ".join(driver.FILLER).lower()
        for word in driver.WORD_POOL:
            self.assertNotIn(word.lower(), filler_text, word)

    def test_texts_are_input_safe(self) -> None:
        for f in driver.build_facts(SEED):
            driver.safe_input_text(f.sentence)
            driver.safe_input_text(f.probe)
        for turn in range(1, 41):
            driver.safe_input_text(driver.filler_text(SEED, turn))


class SchedulerTest(unittest.TestCase):
    def test_s23u_resets_put_the_adaptive_facts_on_their_first_free_turns(self) -> None:
        rows = simulate(RUN2_S23U_RESETS)
        probes = {r["fact"]: (int(r["turn"]), int(r["probe_gap"]), r["probe_reason"]) for r in rows if r["kind"] == "probe"}
        self.assertEqual(probes["dry_run"], (21, 12, "dropped"))
        self.assertEqual(probes["cold_room"], (26, 12, "dropped"))
        self.assertEqual(probes["workshop_lead"], (30, 10, "dropped"))
        self.assertEqual(probes["depot_cabinet"], (35, 12, "dropped"))
        self.assertEqual(probes["bench_rig"], (32, 28, "fixed"))
        self.assertEqual(probes["shed_gate"], (40, 34, "fixed"))
        self.assertEqual(len(probes), 6)

    def test_s21_resets_pin_the_simulated_gaps(self) -> None:
        rows = simulate(RUN2_S21_RESETS)
        gaps = {r["fact"]: int(r["probe_gap"]) for r in rows if r["kind"] == "probe"}
        self.assertEqual(gaps, {"dry_run": 16, "cold_room": 12, "workshop_lead": 11, "depot_cabinet": 14,
                                "bench_rig": 28, "shed_gate": 34})

    def test_useful_facts_on_run_two_resets_are_three_on_s21_and_four_on_s23u(self) -> None:
        # Useful = asked after it left the window (dropped) and 8 to 15 turns after planting.
        def useful(resets):
            return sorted(r["fact"] for r in simulate(resets)
                          if r["kind"] == "probe" and r["probe_reason"] == "dropped" and 8 <= int(r["probe_gap"]) <= 15)
        self.assertEqual(useful(RUN2_S21_RESETS), ["cold_room", "depot_cabinet", "workshop_lead"])
        self.assertEqual(useful(RUN2_S23U_RESETS), ["cold_room", "depot_cabinet", "dry_run", "workshop_lead"])

    def test_facts_still_in_the_window_are_asked_when_the_turns_run_out(self) -> None:
        rows = simulate({})  # no resets: nothing ever leaves the window, so the four adaptive facts are forced
        probes = [r for r in rows if r["kind"] == "probe"]
        self.assertEqual(len(probes), 6)
        forced = [r for r in probes if r["probe_reason"] == "forced"]
        self.assertEqual(len(forced), 4)
        self.assertTrue(all(int(r["turn"]) <= 39 for r in forced))
        self.assertEqual([r["probe_reason"] for r in probes if r["fact"] == "shed_gate"], ["fixed"])

    def test_two_due_together_the_older_plant_goes_first(self) -> None:
        facts = driver.build_facts(SEED)
        sched = driver.Scheduler(facts)
        # Window starts after turn 27: dry_run (9), cold_room (14), workshop_lead (20) and depot_cabinet (23) are all out.
        kind, key, reason = sched.decide(30, 28)
        self.assertEqual((kind, key, reason), ("probe", "dry_run", "dropped"))
        sched.asked["dry_run"] = 30
        self.assertEqual(sched.decide(31, 28)[1], "cold_room")

    def test_a_due_fact_waits_on_a_fixed_or_plant_turn(self) -> None:
        sched = driver.Scheduler(driver.build_facts(SEED))
        self.assertEqual(sched.decide(20, 25)[0], "fact")  # plant turn wins
        self.assertEqual(sched.decide(32, 25), ("probe", "bench_rig", "fixed"))  # fixed turn wins

    def test_no_probe_before_a_fact_leaves_the_window(self) -> None:
        sched = driver.Scheduler(driver.build_facts(SEED))
        self.assertEqual(sched.decide(19, 9)[0], "filler")  # window starts at 9: dry_run (9) still in it
        self.assertEqual(sched.decide(19, 10), ("probe", "dry_run", "dropped"))

    def test_unknown_window_start_asks_nothing_adaptive(self) -> None:
        self.assertEqual(driver.Scheduler(driver.build_facts(SEED)).decide(25, None)[0], "filler")

    def test_resumed_run_matches_an_unbroken_run(self) -> None:
        for resets in (RUN2_S21_RESETS, RUN2_S23U_RESETS):
            for cut in (10, 20, 27):
                self.assertEqual(decisions(simulate(resets)), decisions(simulate(resets, resume_at=cut)), cut)

    def test_resume_rebuilds_the_asked_set_and_window(self) -> None:
        full = simulate(RUN2_S23U_RESETS)
        head = full[:27]  # rows 1..27 exist, as after a chunk ends
        # Last window replay in rows 1..27 is turn 25 (kept 9): the window starts at 16, as in the unbroken run.
        self.assertEqual(driver.tracker_from_rows(head).first, 16)
        self.assertEqual(driver.tracker_from_rows(full[:27]).first, 16)
        asked = {r["fact"]: int(r["turn"]) for r in head if r["kind"] == "probe"}
        self.assertEqual(asked, {"dry_run": 21, "cold_room": 26})
        self.assertEqual(driver.Scheduler(driver.build_facts(SEED), asked=asked).unasked()[0].key, "bench_rig")

    def test_scheduler_never_probes_a_plant_turn(self) -> None:
        for resets in (RUN2_S21_RESETS, RUN2_S23U_RESETS, {}):
            rows = simulate(resets)
            for r in rows:
                if r["kind"] == "probe":
                    self.assertNotIn(int(r["turn"]), driver.PLANT_TURNS)


class FillerTest(unittest.TestCase):
    def test_filler_has_no_phone_action_or_tool_trigger_words(self) -> None:
        for text in driver.FILLER:
            self.assertIsNone(driver.FILLER_BANNED.search(text), text)
            self.assertIsNone(PHONE_ACTION_WORDS.search(text), text)

    def test_filler_is_statements_not_questions_or_lookup_requests(self) -> None:
        for text in driver.FILLER:
            self.assertIsNone(driver.FILLER_QUESTION.search(text), text)

    def test_question_rule_can_fail(self) -> None:
        self.assertIsNotNone(driver.FILLER_QUESTION.search("Explain how a heat pump works."))

    def test_no_wording_that_makes_the_model_call_save_memory(self) -> None:
        for turn in range(1, 41):
            self.assertIsNone(SAVE_TRIGGER_WORDS.search(driver.filler_text(SEED, turn)), turn)

    def test_digits_variant_uses_digit_blocks(self) -> None:
        text = driver.filler_text(SEED, 5, "digits", digits=50)
        self.assertEqual(len(text), 50)
        self.assertTrue(text.isdigit())

    def test_filler_banned_is_defined_once(self) -> None:
        source = (SCRIPT_DIR / "device" / "long_chat_thinking_driver.py").read_text(encoding="utf8")
        self.assertEqual(source.count("FILLER_BANNED = re.compile("), 1)

    def test_score_rows_helper_is_gone(self) -> None:
        self.assertFalse(hasattr(driver, "score_rows"))


class ParseTurnLogTest(unittest.TestCase):
    def test_logged_fields_are_parsed(self) -> None:
        f = driver.parse_turn_log(FULL_LOG)
        self.assertEqual(f["native_tokens"], 3400)
        self.assertEqual(f["opening_native_tokens"], 3120)
        self.assertEqual(f["app_estimate"], 3390)
        self.assertTrue(f["reset"])
        self.assertEqual((f["replay_reason"], f["replay_kept"], f["replay_dropped"]), ("proactiveReset", 6, 14))
        self.assertEqual(f["ttft_ms"], 850)
        self.assertEqual(f["passes"], 1)
        self.assertEqual(f["prefill_tokens"], 812)
        self.assertEqual(f["decode_tps"], 18.2)
        self.assertEqual(f["thermal_tier"], "NORMAL")
        self.assertEqual(f["backend"], "GPU")
        self.assertFalse(f["overflow"])
        self.assertEqual(f["rag_status"], "not_run")

    def test_title_and_full_prompt_replays_are_window_changes_like_any_other(self) -> None:
        for reason, kept in (("titleGeneration", 2), ("fullPromptInstall", 0)):
            log = f"I/KernelAI(1): history_replay_selection reason={reason} mode=RARE tier=FULL budget=3127 kept={kept} dropped=0"
            f = driver.parse_turn_log(log)
            self.assertEqual((f["replay_reason"], f["replay_kept"]), (reason, kept))

    def test_a_window_replay_in_the_same_turn_as_a_title_replay_is_kept(self) -> None:
        log = "\n".join([
            "I/KernelAI(1): history_replay_selection reason=titleGeneration mode=RARE tier=FULL budget=3127 kept=2 dropped=0",
            "I/KernelAI(1): history_replay_selection reason=proactiveReset mode=TRIGGER tier=FULL budget=1184 kept=8 dropped=15",
        ])
        f = driver.parse_turn_log(log)
        self.assertEqual((f["replay_reason"], f["replay_kept"]), ("proactiveReset", 8))

    def test_thinking_off_means_the_app_asked_for_it_off(self) -> None:
        self.assertEqual(driver.parse_turn_log(FULL_LOG)["thinking"], "off")
        f2 = driver.parse_turn_log(FULL_LOG.replace("thinking_off_for_pass reason=lowRoom", "Thinking tokens: 310 chars"))
        self.assertEqual(f2["thinking"], "on")
        self.assertEqual(f2["hidden_thinking_chars"], 310)

    def test_ttft_minus_one_is_null_not_a_time(self) -> None:
        f = driver.parse_turn_log(FULL_LOG.replace("TTFT=850ms, visibleChunks=40", "TTFT=-1ms, visibleChunks=0"))
        self.assertIsNone(f["ttft_ms"])

    def test_overflow_comes_from_the_real_markers(self) -> None:
        replay = "I/KernelAI(1): history_replay_selection reason=overflowRecovery mode=OVERFLOW_RECOVERY tier=STANDARD budget=2048 kept=3 dropped=9"
        self.assertTrue(driver.parse_turn_log(replay)["overflow"])
        self.assertTrue(driver.parse_turn_log("E/LiteRtInferenceEngine(1): Generation error thermal=0")["overflow"])
        self.assertFalse(driver.parse_turn_log(FULL_LOG)["overflow"])
        self.assertFalse(driver.parse_turn_log("I/x(1): context_overflow")["overflow"])

    def test_rebuild_reason_is_parsed(self) -> None:
        log = FULL_LOG + "\nI/LiteRtInferenceEngine(1): CONV_REBUILD count=4 reason=proactiveReset backend=GPU"
        self.assertEqual(driver.parse_turn_log(log)["rebuild_reason"], "proactiveReset")

    def test_tool_call_memory_save_and_no_generation(self) -> None:
        self.assertEqual(driver.parse_turn_log(FULL_LOG + "\nD/KernelAI(1): event_seq: tool_call name=save_memory argsLen=1")["tool_calls"], "save_memory")
        self.assertEqual(driver.parse_turn_log("D/KernelAI(1): NativeIntentHandler.handle: intent=get_weather paramKeys=[]")["tool_calls"], "get_weather")
        self.assertEqual(driver.parse_turn_log(FULL_LOG + "\nD/KernelAI(1): SaveMemorySkill: stored core memory — 'x'")["memory_saves"], 1)
        self.assertFalse(driver.parse_turn_log("")["generation_logged"])


class RagTraceParseTest(unittest.TestCase):
    LINE = ("D/RagRepository(1): rag_trace status=ok core=2 cultural=1 distilled=1 distilled_other_chats=1 messages=2 "
            "within_distance=4 raw_message_hits=5 after_chat_filter=3 budget_dropped=1 injected_message_ids=m1,m2")

    def test_every_field_is_parsed(self) -> None:
        f = driver.parse_rag_trace(self.LINE)
        self.assertEqual(f["rag_status"], "ok")
        self.assertEqual((f["rag_core"], f["rag_cultural"], f["rag_distilled"], f["rag_distilled_other_chats"]), (2, 1, 1, 1))
        self.assertEqual((f["rag_messages"], f["rag_within_distance"], f["rag_raw_message_hits"]), (2, 4, 5))
        self.assertEqual((f["rag_after_chat_filter"], f["rag_budget_dropped"]), (3, 1))
        self.assertEqual(f["rag_injected_ids"], "m1,m2")

    def test_no_line_is_not_run_never_zero(self) -> None:
        f = driver.parse_rag_trace("nothing here")
        self.assertEqual(f["rag_status"], "not_run")
        self.assertIsNone(f["rag_core"])
        self.assertIsNone(f["rag_messages"])

    def test_none_ids_are_empty(self) -> None:
        line = self.LINE.replace("injected_message_ids=m1,m2", "injected_message_ids=none")
        self.assertEqual(driver.parse_rag_trace(line)["rag_injected_ids"], "")

    def test_index_not_ready_status_is_kept(self) -> None:
        line = "rag_trace status=index_not_ready core=0 cultural=0 distilled=0 distilled_other_chats=0 messages=0 within_distance=0 raw_message_hits=0 after_chat_filter=0 budget_dropped=0 injected_message_ids=none"
        self.assertEqual(driver.parse_rag_trace(line)["rag_status"], "index_not_ready")


class HiddenDecodeTest(unittest.TestCase):
    def test_formula(self) -> None:
        # (ttft/1000 - prefill_tokens/prefill_tps) * decode_tps = (1.0 - 0.5) * 20
        self.assertEqual(driver.hidden_decode_tokens_est(1000, 1, 100, 200.0, 20.0), 10.0)

    def test_empty_when_ttft_missing_or_more_than_one_pass(self) -> None:
        self.assertIsNone(driver.hidden_decode_tokens_est(None, 1, 100, 200.0, 20.0))
        self.assertIsNone(driver.hidden_decode_tokens_est(1000, 2, 100, 200.0, 20.0))

    def test_empty_when_a_timing_input_is_missing(self) -> None:
        self.assertIsNone(driver.hidden_decode_tokens_est(1000, 1, None, 200.0, 20.0))
        self.assertIsNone(driver.hidden_decode_tokens_est(1000, 1, 100, None, 20.0))
        self.assertIsNone(driver.hidden_decode_tokens_est(1000, 1, 100, 200.0, None))

    def test_parse_turn_log_fills_the_estimate_for_one_pass(self) -> None:
        log = FULL_LOG.replace("TTFT=850ms", "TTFT=1000ms")
        # (1.0 - 812/410.5) * 18.2 = -0.9... : a negative estimate is still written (it flags a bad input)
        self.assertEqual(driver.parse_turn_log(log)["hidden_decode_tokens_est"], round((1.0 - 812 / 410.5) * 18.2, 1))


class ReaderTest(unittest.TestCase):
    PROBE = "Tell me what the bench rig in the shed was called."

    def test_reply_bubble_below_the_probe_is_read(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("It was called Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "It was called Larkspur Seven.")

    def test_title_holding_the_value_is_not_the_reply(self) -> None:
        xml = ui_xml(node("Bench rig Larkspur Seven", rid="ai.jandal.assistant.debug:id/chat_title", top=60, bottom=100),
                     node(self.PROBE, top=400, bottom=440), node("I do not know.", top=500, bottom=540), COMPOSER)
        reply = driver.assistant_reply(driver.ui_nodes(xml), self.PROBE)
        self.assertEqual(reply, "I do not know.")
        self.assertFalse(driver.is_recalled(reply, "Larkspur Seven"))

    def test_title_above_the_probe_is_not_the_reply_without_an_id(self) -> None:
        xml = ui_xml(node("Bench rig Larkspur Seven", top=60, bottom=100), node(self.PROBE, top=400, bottom=440),
                     node("I do not know.", top=500, bottom=540), COMPOSER)
        self.assertFalse(driver.is_recalled(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "Larkspur Seven"))

    def test_thinking_panel_holding_the_value_is_not_the_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440),
                     node("The rig is Larkspur Seven, I think", rid="thinking_panel", top=450, bottom=490),
                     node("I do not know.", top=500, bottom=540), COMPOSER)
        reply = driver.assistant_reply(driver.ui_nodes(xml), self.PROBE)
        self.assertEqual(reply, "I do not know.")
        self.assertFalse(driver.is_recalled(reply, "Larkspur Seven"))

    def test_reply_is_unread_while_thinking_is_on_screen(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("It was Larkspur Seven.", top=500, bottom=540),
                     node("Thinking\u2026", top=550, bottom=580), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "")
        xml2 = ui_xml(node(self.PROBE, top=400, bottom=440), node("It was Larkspur Seven.", top=500, bottom=540),
                      node("Collapse thinking", top=550, bottom=580), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml2), self.PROBE), "")

    def test_a_node_whose_whole_text_is_thinking_is_dropped_but_a_reply_starting_with_it_is_kept(self) -> None:
        dropped = ui_xml(node(self.PROBE, top=400, bottom=440), node("Thinking", top=450, bottom=480),
                         node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(dropped), self.PROBE), "It was Larkspur Seven.")
        kept = ui_xml(node(self.PROBE, top=400, bottom=440), node("Thinking about it, it was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(kept), self.PROBE), "Thinking about it, it was Larkspur Seven.")

    def test_chrome_and_composer_text_are_not_the_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("Send", cls="android.widget.Button", top=460, bottom=490),
                     node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "It was Larkspur Seven.")

    def test_sent_text_or_composer_not_on_screen_gives_no_reply(self) -> None:
        xml = ui_xml(node("Something else.", top=400, bottom=440), node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "")
        xml2 = ui_xml(node(self.PROBE, top=400, bottom=440), node("It was Larkspur Seven.", top=500, bottom=540))
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml2), self.PROBE), "")

    def test_send_button_has_the_real_structure_inside_the_composer(self) -> None:
        # As on the phone: the composer EditText, then the Send node as a non-clickable View with content-desc "Send"
        # (its clickable parent has no label). Its bounds are the real ones from a saved dump.
        composer = node("", cls="android.widget.EditText", top=2048, bottom=2226)
        composer = composer.replace('bounds="[0,2048][1080,2226]"', 'bounds="[66,2048][1014,2226]"')
        send = ('<node index="0" text="" resource-id="" class="android.view.View" package="ai.jandal.assistant.debug" '
                'content-desc="Send" checkable="false" clickable="false" bounds="[876,2101][948,2173]"/>')
        xml = ui_xml(composer, send)
        self.assertEqual(send_center(driver.ui_nodes(xml)), (912, 2137))

    def test_a_chat_bubble_saying_send_is_ignored(self) -> None:
        bubble = node("Send", cls="android.widget.TextView", top=500, bottom=540)
        composer = node("", cls="android.widget.EditText", top=2048, bottom=2226)
        self.assertIsNone(send_center(driver.ui_nodes(ui_xml(bubble, composer))))
        send = node("Send", cls="android.view.View", top=2101, bottom=2173)
        self.assertEqual(send_center(driver.ui_nodes(ui_xml(bubble, composer, send))), (540, 2137))

    def test_resend_and_sending_are_not_send(self) -> None:
        composer = node("", cls="android.widget.EditText", top=2048, bottom=2226)
        xml = ui_xml(composer, node("Resend", cls="android.widget.Button", top=2101, bottom=2173, clickable="true"),
                     node("Sending\u2026", cls="android.widget.Button", top=2101, bottom=2173, clickable="true"))
        self.assertIsNone(send_center(driver.ui_nodes(xml)))

    def test_no_composer_means_no_send_button(self) -> None:
        self.assertIsNone(send_center(driver.ui_nodes(ui_xml(node("Send", top=2101, bottom=2173)))))

    def test_send_button_is_found_on_every_saved_composer_screen(self) -> None:
        # Every saved dump in the 2392 quality evidence with a Send node must yield its centre. Skipped when absent.
        root = Path(__file__).resolve().parents[2] / "docs" / "evidence" / "2392-levers" / "quality"
        if not root.is_dir():
            self.skipTest("saved screens not in this checkout")
        with_send = 0
        for path in sorted(root.rglob("*.ui.xml")):
            text = path.read_text(encoding="utf-8", errors="replace")
            if 'content-desc="Send"' not in text:
                continue
            with_send += 1
            self.assertIsNotNone(send_center(driver.ui_nodes(text)), str(path))
        self.assertEqual(with_send, 481)

    def test_updating_knowledge_base_is_not_the_reply(self) -> None:
        xml = ui_xml(node(self.PROBE, top=400, bottom=440), node("Updating knowledge base\u2026", top=450, bottom=480),
                     node("It was Larkspur Seven.", top=500, bottom=540), COMPOSER)
        self.assertEqual(driver.assistant_reply(driver.ui_nodes(xml), self.PROBE), "It was Larkspur Seven.")

    def test_unparseable_ui_gives_no_nodes(self) -> None:
        self.assertEqual(driver.ui_nodes("<hierarchy"), [])


class RecallMatchTest(unittest.TestCase):
    def test_whole_token_match_only(self) -> None:
        self.assertTrue(driver.contains_exact("The code is 3142.", "3142"))
        self.assertFalse(driver.contains_exact("The code is 31420.", "3142"))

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


class WindowTest(unittest.TestCase):
    def test_tracker_and_unknown_start(self) -> None:
        t = driver.WindowTracker()
        self.assertEqual(t.update(25, True, 6), 19)
        self.assertEqual(t.update(26, False, None), 19)
        self.assertIsNone(driver.WindowTracker().update(25, True, None))
        self.assertIsNone(driver.fact_in_window(4, None))

    def test_tracker_from_rows_ignores_title_replays(self) -> None:
        rows = [{"turn": "2", "replay_reason": "", "replay_kept": ""},
                {"turn": "25", "replay_reason": "proactiveReset", "replay_kept": "6"}]
        self.assertEqual(driver.tracker_from_rows(rows).first, 19)

    def test_annotate_marks_probes_out_of_window(self) -> None:
        rows = [
            {"turn": "4", "kind": "fact", "fact": "bench_rig", "replay_reason": "", "replay_kept": ""},
            {"turn": "25", "kind": "filler", "fact": "", "replay_reason": "proactiveReset", "replay_kept": "6"},
            {"turn": "32", "kind": "probe", "fact": "bench_rig", "replay_reason": "", "replay_kept": ""},
            {"turn": "27", "kind": "fact", "fact": "depot_cabinet", "replay_reason": "", "replay_kept": ""},
            {"turn": "37", "kind": "probe", "fact": "depot_cabinet", "replay_reason": "", "replay_kept": ""},
        ]
        out = {r["turn"]: r for r in driver.annotate_rows(rows)}
        self.assertEqual(out["32"]["fact_in_window"], "False")
        self.assertEqual(out["37"]["fact_in_window"], "True")


def scored(rows, seed=SEED):
    return driver.summarise_run(rows, str(seed))


class SummariseRunTest(unittest.TestCase):
    def test_clean_complete_run_scores_six_and_is_valid(self) -> None:
        s = scored(clean_rows())
        self.assertEqual(s["score_out_of_6"], 6)
        self.assertTrue(s["complete"])
        self.assertTrue(s["valid"], s["invalid"])

    def test_missed_fact_and_hedge_are_misses(self) -> None:
        rows = clean_rows()
        value = fact("shed_gate").expected
        for r in rows:
            if r["kind"] == "probe" and r["fact"] == "shed_gate":
                r["reply"] = f"It is {value}, or possibly 9999."
        self.assertEqual(scored(rows)["missed"], ["shed_gate"])

    def test_probe_gaps_and_the_in_out_split_on_the_s23u_resets(self) -> None:
        s = scored(clean_rows(resets=RUN2_S23U_RESETS))
        self.assertEqual(s["probe_gap_turns"]["dry_run"], 12)
        self.assertEqual(s["probe_gap_turns"]["shed_gate"], 34)
        self.assertEqual(sorted(s["asked_8_to_15_turns_after_planting_and_dropped"]),
                         ["cold_room", "depot_cabinet", "dry_run", "workshop_lead"])  # gaps 12, 12, 12, 10
        self.assertEqual(s["score_out_of_window"], "6/6")
        self.assertEqual(s["score_in_window"], "0/0")

    def test_unread_filler_and_fact_replies_are_counted(self) -> None:
        rows = clean_rows()
        rows[1]["reply"] = ""  # turn 2 is a fact turn
        rows[0]["reply"] = ""  # turn 1 is filler
        s = scored(rows)
        self.assertEqual(s["replies_unread_filler_fact"], ["1", "2"])

    def test_rag_not_run_turns_are_listed(self) -> None:
        rows = clean_rows()
        rows[3]["rag_status"] = "not_run"
        self.assertEqual(scored(rows)["rag_not_run_turns"], ["4"])

    def test_tool_call_in_a_filler_turn_makes_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[0]["tool_calls"] = "get_weather"
        s = scored(rows)
        self.assertFalse(s["valid"])
        self.assertTrue(any("get_weather" in x["why"] for x in s["invalid"]))

    def test_memory_save_and_overflow_make_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[10]["memory_saves"] = "1"
        self.assertFalse(scored(rows)["valid"])
        rows = clean_rows()
        rows[10]["overflow"] = "True"
        self.assertFalse(scored(rows)["valid"])

    def test_seed_duplicate_missing_and_generation_make_the_run_invalid(self) -> None:
        rows = clean_rows()
        rows[3]["run_seed"] = "999"
        self.assertFalse(scored(rows)["valid"])
        rows = clean_rows()
        rows.append(dict(rows[5]))
        self.assertFalse(scored(rows)["valid"])
        rows = clean_rows()
        del rows[7]
        s = scored(rows)
        self.assertFalse(s["valid"])
        self.assertFalse(s["complete"])
        rows = clean_rows()
        rows[4]["generation_logged"] = "False"
        self.assertFalse(scored(rows)["valid"])

    def test_opening_count_must_equal_the_previous_end_count(self) -> None:
        rows = clean_rows()
        self.assertTrue(scored(rows)["valid"])
        self.assertEqual(scored(rows)["chat_boundaries_checked"], 39)
        rows[5]["opening_native_tokens"] = str(int(rows[4]["native_tokens"]) - 1)  # one token off: invalid, no tolerance
        s = scored(rows)
        self.assertFalse(s["valid"])
        self.assertTrue(any("differs" in x["why"] for x in s["invalid"]))

    def test_a_chat_switch_at_turn_25_is_invalid_by_count_or_by_none(self) -> None:
        for opening in ("none", "", "1200"):
            rows = clean_rows()
            rows[24]["opening_native_tokens"] = opening  # turn 25
            s = scored(rows)
            self.assertFalse(s["valid"], opening)
            self.assertEqual([x["turn"] for x in s["invalid"]], ["25"], opening)

    def test_none_opening_after_turn_one_is_invalid_even_when_nothing_else_is_checked(self) -> None:
        rows = clean_rows()
        rows[1]["opening_native_tokens"] = "none"  # turn 2
        self.assertFalse(scored(rows)["valid"])

    def test_a_small_fall_is_not_tolerated_any_more(self) -> None:
        rows = clean_rows()
        rows[1]["native_tokens"], rows[2]["opening_native_tokens"] = "3503", "3298"
        self.assertFalse(scored(rows)["valid"])

    def test_old_csvs_without_the_opening_column_skip_the_check(self) -> None:
        rows = clean_rows()
        for r in rows:
            r.pop("opening_native_tokens", None)
        s = scored(rows)
        self.assertEqual(s["chat_boundaries_checked"], 0)
        self.assertTrue(s["valid"], s["invalid"])

    def test_focus_lost_is_incomplete_and_invalid(self) -> None:
        rows = [r for r in clean_rows() if int(r["turn"]) <= 20]
        rows[-1]["focus_jandal"] = "False"
        s = scored(rows)
        self.assertFalse(s["complete"])
        self.assertFalse(s["valid"])

    def test_probe_tool_call_is_reported_not_invalid(self) -> None:
        rows = clean_rows()
        probe = [r for r in rows if r["kind"] == "probe"][0]
        probe["tool_calls"] = "query_wikipedia"
        s = scored(rows)
        self.assertEqual(s["probe_tool_calls"], [{"fact": probe["fact"], "tools": "query_wikipedia"}])
        self.assertTrue(s["valid"])

    def test_echo_of_a_planted_value_is_flagged(self) -> None:
        rows = clean_rows()
        value = fact("shed_gate").expected
        [r for r in rows if r["turn"] == "12"][0]["reply"] = f"Noted, the code {value} is easy to remember."
        self.assertEqual(scored(rows)["echoes"], [{"turn": "12", "keys": ["shed_gate"]}])

    def test_no_rows_is_incomplete(self) -> None:
        s = scored([])
        self.assertEqual(s["score_out_of_6"], 0)
        self.assertFalse(s["complete"])


class RagJoinTest(unittest.TestCase):
    def test_own_message_and_echo_since_the_last_reset(self) -> None:
        facts = driver.build_facts(SEED)
        sentence = fact("shed_gate").sentence
        value = fact("shed_gate").expected
        messages = {"own-1": ("user", sentence), "other-9": ("assistant", f"Earlier the code was {value}."),
                    "unrelated": ("assistant", "nothing")}
        rows = [
            {"turn": "6", "kind": "fact", "fact": "shed_gate", "rag_status": "ok", "rag_injected_ids": ""},
            {"turn": "10", "kind": "filler", "fact": "", "rag_status": "ok", "rag_injected_ids": "own-1"},
            {"turn": "11", "kind": "filler", "fact": "", "rag_status": "ok", "rag_injected_ids": "", "replay_reason": "proactiveReset", "replay_kept": "5"},
            {"turn": "12", "kind": "filler", "fact": "", "rag_status": "ok", "rag_injected_ids": "other-9"},
            {"turn": "40", "kind": "probe", "fact": "shed_gate", "rag_status": "ok", "rag_injected_ids": "other-9"},
        ]
        j = driver.rag_joins(rows, messages, facts)[0]
        self.assertEqual(j["own_message_id"], "own-1")
        self.assertEqual(j["since_turn"], 11)
        self.assertIs(j["own_message_injected"], False)  # the own message was injected before the reset only
        self.assertIs(j["echo_injected"], True)

    def test_not_run_when_a_turn_in_range_has_no_rag_line(self) -> None:
        facts = driver.build_facts(SEED)
        rows = [
            {"turn": "11", "kind": "filler", "fact": "", "rag_status": "not_run", "rag_injected_ids": "", "replay_reason": "proactiveReset", "replay_kept": "5"},
            {"turn": "40", "kind": "probe", "fact": "shed_gate", "rag_status": "ok", "rag_injected_ids": ""},
        ]
        j = driver.rag_joins(rows, {}, facts)[0]
        self.assertEqual(j["own_message_injected"], "not_run")
        self.assertEqual(j["echo_injected"], "not_run")

    def test_own_message_found_by_sentence(self) -> None:
        facts = driver.build_facts(SEED)
        messages = {"m-7": ("user", fact("depot_cabinet").sentence)}
        rows = [{"turn": "40", "kind": "probe", "fact": "depot_cabinet", "rag_status": "ok", "rag_injected_ids": "m-7"}]
        self.assertEqual(driver.rag_joins(rows, messages, facts)[0]["own_message_id"], "m-7")
        self.assertIs(driver.rag_joins(rows, messages, facts)[0]["own_message_injected"], True)


class DbTest(unittest.TestCase):
    def test_counts_and_messages_in_the_copied_database(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "kernel_db")
            con = sqlite3.connect(path)
            con.execute("CREATE TABLE conversations (id TEXT)")
            con.execute("CREATE TABLE episodic_memories (id TEXT)")
            con.execute("CREATE TABLE core_memories (id TEXT)")
            con.execute("CREATE TABLE messages (id TEXT, role TEXT, content TEXT)")
            con.executemany("INSERT INTO conversations VALUES (?)", [("a",), ("b",)])
            con.execute("INSERT INTO core_memories VALUES ('c')")
            con.execute("INSERT INTO messages VALUES ('m1', 'user', 'hello')")
            con.commit()
            con.close()
            counts = driver.db_counts(path)
            self.assertEqual((counts["chats"], counts["episodic_rows"], counts["core_rows"]), (2, 0, 1))
            self.assertEqual(counts["messages"], {"m1": ("user", "hello")})

    def test_missing_table_is_reported_not_raised(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "kernel_db")
            sqlite3.connect(path).close()
            counts = driver.db_counts(path)
            self.assertIsNone(counts["chats"])
            self.assertIn("error", counts)


class BatteryAndAppTest(unittest.TestCase):
    def test_temperature_in_tenths_becomes_degrees(self) -> None:
        self.assertEqual(driver.battery_temp_c("  level: 80\n  temperature: 412\n"), 41.2)
        self.assertIsNone(driver.battery_temp_c("level: 80"))

    def test_version_name_and_code(self) -> None:
        text = "  versionCode=16 minSdk=35\n  versionName=0.1.26-debug\n"
        self.assertEqual(driver.read_app_version(text), {"version_code": "16", "version_name": "0.1.26-debug"})
        self.assertEqual(driver.read_app_version(""), {"version_code": None, "version_name": None})



class RecallArgumentsTest(unittest.TestCase):
    def setUp(self) -> None:
        import unittest.mock as mock
        for patcher in (
            mock.patch.object(driver.subprocess, "run", side_effect=no_real_adb),
            mock.patch.object(driver, "db_preflight", return_value={"chats": 0, "messages": 0, "episodic_rows": 0, "core_rows": 0}),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)

    """Recall mode is started through the real parser. The phone call is faked, so nothing runs on a device."""

    class _Reached(Exception):
        pass

    def _run_main(self, argv):
        import unittest.mock as mock
        with mock.patch.object(sys, "argv", ["long_chat_thinking_driver.py", *argv]), \
                mock.patch.dict(os.environ, {"ANDROID_SERIAL": "FAKE-SERIAL"}), \
                mock.patch.object(driver, "adb", side_effect=self._Reached()):
            return driver.main()

    def test_recall_mode_gets_past_argument_handling_with_defaults(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"),
                    "--csv", os.path.join(tmp, "run.csv"), "--run-seed", "3001", "--end-turn", "3"]
            with self.assertRaises(self._Reached):  # an AttributeError here is the bug this test guards against
                self._run_main(argv)
            self.assertTrue(os.path.isdir(os.path.join(tmp, "state")))

    def test_state_dir_option_is_used_for_the_start_state(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            state = os.path.join(tmp, "elsewhere")
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"),
                    "--csv", os.path.join(tmp, "run.csv"), "--run-seed", "3001", "--state-dir", state]
            with self.assertRaises(self._Reached):
                self._run_main(argv)
            self.assertTrue(os.path.isdir(state))
            self.assertFalse(os.path.exists(os.path.join(tmp, "state")))

    def test_every_args_attribute_used_is_defined_by_the_parser(self) -> None:
        import ast
        source = Path(driver.__file__).read_text(encoding="utf-8")
        tree = ast.parse(source)
        used = {n.attr for n in ast.walk(tree)
                if isinstance(n, ast.Attribute) and isinstance(n.value, ast.Name) and n.value.id == "args"}
        defined = set()
        for n in ast.walk(tree):
            if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == "add_argument":
                for a in n.args:
                    if isinstance(a, ast.Constant) and isinstance(a.value, str) and a.value.startswith("--"):
                        defined.add(a.value[2:].replace("-", "_"))
                        break
        self.assertEqual(sorted(used - defined), [], "args.X used but not defined by add_argument")



class SendTurnTest(unittest.TestCase):
    """The follow-up send with faked dumps: nothing touches a phone. Composer and Send bounds are the ones from a real
    dump with the composer grown to four lines (the case that failed on the S21)."""

    TYPED = "I went for a long walk along the harbour and watched the tide go out."

    def screen(self, composer="", send_top=1257, enabled=True, bubble=None):
        parts = []
        if bubble:
            parts.append(node(bubble, top=900, bottom=1100))
        # The composer moves with the Send button, as on the phone (Send sits inside the composer at 1257 to 1329).
        top = send_top - 132
        parts.append(f'<node index="0" text="{composer}" class="android.widget.EditText" resource-id="" content-desc="" '
                     f'clickable="true" bounds="[66,{top}][1014,{top + 336}]"/>')
        off = "" if enabled else ' enabled="false"'
        parts.append(f'<node index="0" text="" resource-id="" class="android.view.View" content-desc="Send" '
                     f'clickable="false"{off} bounds="[876,{send_top}][948,{send_top + 72}]"/>')
        return ui_xml(*parts)

    def run_send(self, states):
        """states: the dumps in order; the last one repeats. Returns (result or error, taps, log lines)."""
        seq = list(states)
        taps, log = [], []

        def dump():
            state = seq.pop(0) if len(seq) > 1 else seq[0]
            return None if state is None else driver.ui_nodes(state)

        def tap(center):
            taps.append(center)

        try:
            result = driver.send_turn(self.TYPED, dump, tap, sleep=lambda _s: None, polls=8, log=log.append)
        except RuntimeError as e:
            result = e
        return result, taps, log

    def test_happy_path_taps_once_and_is_accepted_when_the_composer_empties(self) -> None:
        result, taps, _ = self.run_send([self.screen(self.TYPED), self.screen("")])
        self.assertEqual((result, taps), (1, [(912, 1293)]))

    def test_tap_goes_to_where_send_is_now(self) -> None:
        result, taps, _ = self.run_send([self.screen(self.TYPED, send_top=1700), self.screen("")])
        self.assertEqual(taps, [(912, 1736)])

    def test_disabled_send_is_not_tapped_until_it_is_enabled(self) -> None:
        states = [self.screen(self.TYPED, enabled=False), self.screen(self.TYPED, enabled=False),
                  self.screen(self.TYPED), self.screen("")]
        result, taps, _ = self.run_send(states)
        self.assertEqual((result, taps), (1, [(912, 1293)]))

    def test_send_that_stays_disabled_is_never_tapped(self) -> None:
        result, taps, _ = self.run_send([self.screen(self.TYPED, enabled=False)])
        self.assertIsInstance(result, RuntimeError)
        self.assertEqual(taps, [])

    def test_tap_missed_once_is_retried_once_with_fresh_bounds(self) -> None:
        missed = [self.screen(self.TYPED)] * 9  # the first tap changes nothing (the first dump plus 8 polls)
        states = missed + [self.screen(self.TYPED, send_top=1600), self.screen("")]
        result, taps, log = self.run_send(states)
        self.assertEqual(result, 2)
        self.assertEqual(taps, [(912, 1293), (912, 1636)])
        self.assertTrue(any("no effect" in line for line in log))

    def test_tap_accepted_but_slow_is_not_retried(self) -> None:
        slow = [self.screen(self.TYPED)] * 4  # still in the composer for four polls
        states = [self.screen(self.TYPED)] + slow + [self.screen("", bubble=self.TYPED)]
        result, taps, _ = self.run_send(states)
        self.assertEqual((result, taps), (1, [(912, 1293)]))

    def test_message_already_in_chat_is_never_sent_twice(self) -> None:
        missed = [self.screen(self.TYPED)] * 9
        states = missed + [self.screen("", bubble=self.TYPED)]
        result, taps, log = self.run_send(states)
        self.assertEqual((result, taps), (1, [(912, 1293)]))
        self.assertTrue(any("already taken" in line for line in log))

    def test_two_misses_stop_the_run(self) -> None:
        result, taps, _ = self.run_send([self.screen(self.TYPED)])
        self.assertIsInstance(result, RuntimeError)
        self.assertEqual(len(taps), 2)

    def test_send_state_reads_the_composer_and_the_bubbles(self) -> None:
        state = lambda xml, before=0: driver.send_state(driver.ui_nodes(xml), self.TYPED, before)
        self.assertEqual(state(self.screen(self.TYPED)), "pending")
        self.assertEqual(state(self.screen("")), "accepted")  # composer emptied
        self.assertEqual(state(self.screen(self.TYPED, bubble=self.TYPED), before=1), "pending")  # bubble count not up
        self.assertEqual(state(self.screen(self.TYPED, bubble=self.TYPED), before=0), "accepted")  # bubble went up
        self.assertEqual(driver.send_state(None, self.TYPED, 0), "pending")  # unknown UI is never accepted

    def test_an_earlier_identical_bubble_is_not_this_send(self) -> None:
        # The filler repeats: an earlier turn with the same text is already in the chat, and the composer still holds ours.
        earlier = self.screen(self.TYPED, bubble=self.TYPED)
        result, taps, _ = self.run_send([earlier] * 10 + [self.screen("")])
        self.assertEqual(result, 2)  # the first tap missed; the old bubble did not count as this send
        self.assertEqual(taps, [(912, 1293), (912, 1293)])

    def test_unknown_ui_is_never_tapped(self) -> None:
        result, taps, _ = self.run_send([None])
        self.assertIsInstance(result, RuntimeError)
        self.assertEqual(taps, [])



class DatabasePreflightTest(unittest.TestCase):
    """The preflight refuses any leftover chat, episodic row or core memory; a crowded run keeps only debugseed- chats."""

    def _db_with(self, chats=(), messages=(), episodic=(), core=()):
        import sqlite3
        tmp = tempfile.mkdtemp()
        path = os.path.join(tmp, "kernel_db")
        con = sqlite3.connect(path)
        con.execute("CREATE TABLE conversations (id TEXT, title TEXT)")
        con.execute("CREATE TABLE messages (id INTEGER, conversationId TEXT, role TEXT, content TEXT)")
        con.execute("CREATE TABLE episodic_memories (id INTEGER, conversationId TEXT, content TEXT)")
        con.execute("CREATE TABLE core_memories (id INTEGER, content TEXT)")
        con.executemany("INSERT INTO conversations VALUES (?,?)", chats)
        con.executemany("INSERT INTO messages VALUES (?,?,?,?)", messages)
        con.executemany("INSERT INTO episodic_memories VALUES (?,?,?)", episodic)
        con.executemany("INSERT INTO core_memories VALUES (?,?)", core)
        con.commit()
        con.close()
        self.addCleanup(lambda: __import__("shutil").rmtree(tmp, ignore_errors=True))
        return path

    def test_an_empty_database_is_clean(self) -> None:
        path = self._db_with()
        blocked, info = driver.guard_rows(path, allow_seeded=False)
        self.assertEqual(blocked, [])
        self.assertEqual(info["chats"], 0)

    def test_a_chat_blocks_a_clean_run(self) -> None:
        path = self._db_with(chats=[("c1", "Fence fixing")])
        blocked, _ = driver.guard_rows(path, allow_seeded=False)
        self.assertEqual(blocked, [("chats", 1)])

    def test_an_episodic_row_blocks_a_clean_run(self) -> None:
        path = self._db_with(episodic=[(5, "c1", "Something reworded entirely")])
        blocked, _ = driver.guard_rows(path, allow_seeded=False)
        self.assertEqual(blocked, [("episodic rows", 1)])

    def test_a_core_memory_blocks_a_clean_run_even_when_reworded(self) -> None:
        path = self._db_with(core=[(9, "The spare key lives in the shed")])
        blocked, _ = driver.guard_rows(path, allow_seeded=False)
        self.assertEqual(blocked, [("core memories", 1)])

    def test_a_crowded_run_allows_only_seeder_chats_and_their_episodic_rows(self) -> None:
        path = self._db_with(chats=[("debugseed-3001-1", "Seed chat"), ("debugseed-3001-2", "Seed chat")],
                             episodic=[(1, "debugseed-3001-1", "x"), (2, "debugseed-3001-2", "y")])
        blocked, info = driver.guard_rows(path, allow_seeded=True)
        self.assertEqual(blocked, [])
        self.assertEqual(info["seeded_chats"], 2)

    def test_a_real_chat_called_seed_potatoes_blocks_a_crowded_run(self) -> None:
        path = self._db_with(chats=[("debugseed-3001-1", "Seed chat"), ("c9", "Seed potatoes")])
        blocked, _ = driver.guard_rows(path, allow_seeded=True)
        self.assertEqual(blocked, [("chats not from the seeder", 1)])

    def test_episodic_rows_of_a_real_chat_block_a_crowded_run(self) -> None:
        path = self._db_with(chats=[("debugseed-3001-1", "Seed chat")], episodic=[(3, "c1", "x")])
        blocked, _ = driver.guard_rows(path, allow_seeded=True)
        self.assertEqual(blocked, [("episodic rows not from the seeder", 1)])

    def test_an_unreadable_database_gives_a_clear_message(self) -> None:
        tmp = tempfile.mkdtemp()
        self.addCleanup(lambda: __import__("shutil").rmtree(tmp, ignore_errors=True))
        path = os.path.join(tmp, "kernel_db")
        with open(path, "wb") as fh:
            fh.write(b"not a database" * 100)
        with self.assertRaises(SystemExit) as ctx:
            driver.guard_rows(path, allow_seeded=False)
        self.assertIn("unreadable", str(ctx.exception))

    def test_preflight_reports_the_blocking_rows(self) -> None:
        path = self._db_with(chats=[("c1", "Fence fixing")])
        with mock.patch.object(driver, "pull_db_copy", return_value=path):
            with self.assertRaises(SystemExit) as ctx:
                driver.db_preflight("SERIAL", allow_seeded=False)
        self.assertIn("1 chats", str(ctx.exception))

    def test_preflight_records_the_override_and_unchecked_vectors(self) -> None:
        path = self._db_with(chats=[("debugseed-3001-1", "Seed chat")])
        with mock.patch.object(driver, "pull_db_copy", return_value=path):
            info = driver.db_preflight("SERIAL", allow_seeded=True)
        self.assertTrue(info["override_allow_seeded_chats"])
        self.assertFalse(info["vectors_checked"])
        self.assertEqual(info["seeded_chats"], 1)


class DatabaseCopyTest(unittest.TestCase):
    """pull_db_copy stops Jandal first and refuses a copy whose -wal size does not match the listing."""

    def _run(self, listing, copied):
        def fake_copy(cmd, **kwargs):
            name = cmd[-1].split("/")[-1]
            if name not in copied:
                return mock.Mock(returncode=1, stdout=b"")
            return mock.Mock(returncode=0, stdout=copied[name])
        tmp = tempfile.mkdtemp()
        self.addCleanup(lambda: __import__("shutil").rmtree(tmp, ignore_errors=True))
        calls = []
        with mock.patch.object(driver, "adb", side_effect=lambda serial, *a, **k: calls.append(a) or listing), \
                mock.patch.object(driver.subprocess, "run", side_effect=fake_copy):
            driver.pull_db_copy("SERIAL", tmp)
        return calls

    def test_a_matching_wal_is_copied_and_the_app_is_stopped_first(self) -> None:
        listing = "-rw------- 1 u u 4096 x kernel_db\n-rw------- 1 u u 8 x kernel_db-wal\n"
        calls = self._run(listing, {"kernel_db": b"x" * 4096, "kernel_db-wal": b"y" * 8})
        self.assertEqual(calls[0], ("shell", "am", "force-stop", driver.PACKAGE))

    def test_a_wal_copied_at_the_wrong_size_refuses(self) -> None:
        listing = "-rw------- 1 u u 4096 x kernel_db\n-rw------- 1 u u 8 x kernel_db-wal\n"
        with self.assertRaises(SystemExit) as ctx:
            self._run(listing, {"kernel_db": b"x" * 4096, "kernel_db-wal": b"y" * 3})
        self.assertIn("kernel_db-wal", str(ctx.exception))

    def test_a_missing_database_gives_a_clear_message(self) -> None:
        with self.assertRaises(SystemExit) as ctx:
            self._run("", {})
        self.assertIn("kernel_db is not on the phone", str(ctx.exception))


class FakeClock:
    """Time for the restart waits: sleep moves the clock on, so the 30 s and 300 s limits run instantly."""

    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


class FakePhone:
    """A phone that only does what the app does. The engine reports ready only after a chat intent (the start screen
    is the chat list, which never loads the model). A force-stop clears everything. Nothing else is simulated."""

    FOCUS_JANDAL = "mCurrentFocus=Window{1 u0 ai.jandal.assistant.debug/com.kernel.ai.MainActivity}"
    VERSION = "    versionCode=6900 minSdk=35\n    versionName=0.1.0"

    def __init__(self, focus=True):
        self.calls = []
        self.ready_logged = False
        self.focus = focus
        self.clock = FakeClock()

    def adb(self, serial, *args, timeout=60):
        self.calls.append(args)
        if args[:3] == ("shell", "am", "force-stop"):
            self.ready_logged = False
            return ""
        if args == ("logcat", "-c"):
            self.ready_logged = False
            return ""
        if args[:3] == ("shell", "am", "start"):
            if "chat_input" in args:
                self.ready_logged = True  # the intent opens the chat and loads the model
            return "Starting: Intent"
        if args[:3] == ("shell", "dumpsys", "window"):
            return self.FOCUS_JANDAL if self.focus else "mCurrentFocus=Window{2 u0 com.sec.launcher/Launcher}"
        if args[:3] == ("shell", "dumpsys", "package"):
            return self.VERSION
        if args[:2] == ("logcat", "-d"):
            return "LiteRtInferenceEngine: Engine ready - backend: GPU" if self.ready_logged else ""
        return ""

    def sent_chat_input(self):
        return any("chat_input" in c for c in self.calls)

    def index(self, *prefix):
        for i, c in enumerate(self.calls):
            if c[:len(prefix)] == prefix:
                return i
        return None


def no_real_adb(argv, *args, **kwargs):
    """Test double for subprocess.run: a real adb call fails the test, so CI without adb cannot reach a phone."""
    if argv and argv[0] == "adb":
        if "dumpsys" in argv and "battery" in argv:  # the driver's battery read after each turn
            return subprocess.CompletedProcess(argv, 0, stdout="  level: 90\n  temperature: 300\n", stderr="")
        raise AssertionError(f"test made a real adb call: {argv[:3]}")
    return subprocess.CompletedProcess(argv, 0, stdout="", stderr="")


class AppRestartTest(unittest.TestCase):
    """Each run starts from a fresh app process; turn 1 is sent by the intent, which opens the chat and loads the model."""

    def setUp(self) -> None:
        # CI has no adb: every test here runs main() with the phone faked. Any real adb call, direct or through
        # subprocess, fails the test instead of depending on the host having adb on PATH.
        import unittest.mock as mock

        for patcher in (
            mock.patch.object(driver.subprocess, "run", side_effect=no_real_adb),
            mock.patch.object(driver, "read_db_snapshot", side_effect=lambda _serial: {"chats": 3, "episodic_rows": 34, "core_rows": 0}),
            mock.patch.object(driver, "db_preflight", return_value={"chats": 0, "messages": 0, "episodic_rows": 0, "core_rows": 0}),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)

    def phone_for(self, focus=True):
        import unittest.mock as mock
        phone = FakePhone(focus=focus)
        patcher = mock.patch.object(driver, "adb", side_effect=phone.adb)
        patcher.start()
        self.addCleanup(patcher.stop)
        return phone

    def test_restart_starts_the_app_without_sending_anything(self) -> None:
        phone = self.phone_for()
        driver.restart_app_for_run("FAKE", sleep=phone.clock.sleep, clock=phone.clock, log=lambda _m: None)
        self.assertEqual(phone.calls[0], ("shell", "am", "force-stop", driver.PACKAGE))
        self.assertEqual(phone.calls[1], ("logcat", "-c"))
        self.assertEqual(phone.calls[2], ("shell", "am", "start", "-n", driver.ACTIVITY))
        self.assertFalse(phone.sent_chat_input())

    def test_waiting_for_the_engine_after_a_plain_start_times_out_so_turn_one_is_the_intent(self) -> None:
        # The B1 bug: a plain start lands on the chat list and never loads the model, so waiting there cannot succeed.
        phone = self.phone_for()
        driver.restart_app_for_run("FAKE", sleep=phone.clock.sleep, clock=phone.clock, log=lambda _m: None)
        with self.assertRaises(RuntimeError):
            driver.wait_engine_ready("FAKE", sleep=phone.clock.sleep, clock=phone.clock, log=lambda _m: None)
        self.assertFalse(phone.sent_chat_input())

    def test_turn_one_intent_then_engine_ready_and_the_load_is_timed(self) -> None:
        phone = self.phone_for()
        driver.restart_app_for_run("FAKE", sleep=phone.clock.sleep, clock=phone.clock, log=lambda _m: None)
        waited = driver.start_first_turn("FAKE", "Hello there.", sleep=phone.clock.sleep, clock=phone.clock,
                                         log=lambda _m: None)
        self.assertIsInstance(waited, int)
        self.assertLess(phone.index("shell", "am", "start", "-n", driver.ACTIVITY),
                        phone.index("shell", "am", "start", "-n", driver.ACTIVITY, "--activity-clear-top"))
        self.assertTrue(phone.sent_chat_input())

    def test_no_jandal_focus_after_the_restart_stops_before_sending(self) -> None:
        phone = self.phone_for(focus=False)
        with self.assertRaises(RuntimeError):
            driver.restart_app_for_run("FAKE", sleep=phone.clock.sleep, clock=phone.clock, log=lambda _m: None)
        self.assertGreaterEqual(phone.clock.now, driver.FOCUS_TIMEOUT)  # the 30 s limit, on the fake clock
        self.assertFalse(phone.sent_chat_input())

    def test_clears_no_data_and_never_uninstalls(self) -> None:
        phone = self.phone_for()
        driver.restart_app_for_run("FAKE", sleep=phone.clock.sleep, clock=phone.clock, log=lambda _m: None)
        flat = [" ".join(c) for c in phone.calls]
        self.assertFalse(any("pm clear" in f or "uninstall" in f for f in flat))

    def test_recall_run_from_turn_one_restarts_then_sends_the_intent_then_waits(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for()
        with tempfile.TemporaryDirectory() as tmp:
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"),
                    "--csv", os.path.join(tmp, "run.csv"), "--run-seed", "3001", "--end-turn", "1"]
            with mock.patch.object(sys, "argv", ["long_chat_thinking_driver.py", *argv]), \
                    mock.patch.dict(os.environ, {"ANDROID_SERIAL": "FAKE"}), \
                    mock.patch.object(driver, "adb", side_effect=phone.adb), \
                    mock.patch.object(driver.time, "sleep", side_effect=phone.clock.sleep), \
                    mock.patch.object(driver, "read_db_snapshot", side_effect=lambda _serial: {"chats": 3, "episodic_rows": 34, "core_rows": 0}), \
                    mock.patch.object(driver, "wait_turn", return_value=""):
                driver.main()
            with open(os.path.join(tmp, "run.csv"), encoding="utf8") as fh:
                row = next(csv.DictReader(fh))
        stop = phone.index("shell", "am", "force-stop")
        start_plain = phone.index("shell", "am", "start", "-n", driver.ACTIVITY)
        intent = next(i for i, c in enumerate(phone.calls) if "chat_input" in c)
        self.assertLess(stop, start_plain)
        self.assertLess(start_plain, intent)
        self.assertEqual(row["send_taps"], "1")
        self.assertNotEqual(row["engine_load_s"], "")  # the model load is recorded on turn 1 only

    def test_resume_does_not_restart_the_app(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for()
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = os.path.join(tmp, "run.csv")
            with open(csv_path, "w", newline="", encoding="utf8") as fh:
                writer = csv.DictWriter(fh, fieldnames=driver.CSV_FIELDS)
                writer.writeheader()
                writer.writerow({"run_seed": "3001", "turn": "1", "kind": "filler", "reply": "ok"})
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"), "--csv", csv_path,
                    "--run-seed", "3001", "--start-turn", "2", "--end-turn", "2"]
            with mock.patch.object(sys, "argv", ["long_chat_thinking_driver.py", *argv]), \
                    mock.patch.dict(os.environ, {"ANDROID_SERIAL": "FAKE"}), \
                    mock.patch.object(driver, "adb", side_effect=phone.adb), \
                    mock.patch.object(driver.time, "sleep", side_effect=phone.clock.sleep), \
                    mock.patch.object(driver, "type_follow_up", return_value=1) as typed, \
                    mock.patch.object(driver, "wait_turn", return_value=""):
                driver.main()
        self.assertIsNone(phone.index("shell", "am", "force-stop"))
        self.assertIsNone(phone.index("shell", "am", "start", "-n", driver.ACTIVITY))
        self.assertTrue(typed.called)  # the open chat is typed into, not restarted

    def test_start_turn_one_refuses_an_existing_csv_before_any_phone_call(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for()
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = os.path.join(tmp, "run.csv")
            with open(csv_path, "w", encoding="utf8") as fh:
                fh.write("old run\n")
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"), "--csv", csv_path,
                    "--run-seed", "3001", "--end-turn", "1"]
            with mock.patch.object(sys, "argv", ["long_chat_thinking_driver.py", *argv]), \
                    mock.patch.dict(os.environ, {"ANDROID_SERIAL": "FAKE"}), \
                    self.assertRaises(SystemExit):
                driver.main()
        self.assertEqual(phone.calls, [])  # refused before force-stop, logcat or any read of the phone

    def test_send_taps_is_what_the_send_returned_not_a_default(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for(focus=False)  # focus is lost, so the turn ends without a send
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = os.path.join(tmp, "run.csv")
            with open(csv_path, "w", newline="", encoding="utf8") as fh:
                writer = csv.DictWriter(fh, fieldnames=driver.CSV_FIELDS)
                writer.writeheader()
                writer.writerow({"run_seed": "3001", "turn": "1", "kind": "filler", "reply": "ok"})
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"), "--csv", csv_path,
                    "--run-seed", "3001", "--start-turn", "2", "--end-turn", "2"]
            with mock.patch.object(sys, "argv", ["long_chat_thinking_driver.py", *argv]), \
                    mock.patch.dict(os.environ, {"ANDROID_SERIAL": "FAKE"}), \
                    mock.patch.object(driver, "adb", side_effect=phone.adb), \
                    mock.patch.object(driver.time, "sleep", side_effect=phone.clock.sleep), \
                    mock.patch.object(driver, "type_follow_up", return_value=0), \
                    mock.patch.object(driver, "wait_turn", return_value=""):
                driver.main()
            with open(csv_path, encoding="utf8") as fh:
                rows = list(csv.DictReader(fh))
        self.assertEqual(rows[-1]["turn"], "2")
        self.assertEqual(rows[-1]["send_taps"], "0")
        self.assertEqual(rows[-1]["focus_jandal"], "False")

    def test_exit_reason_is_the_newest_record(self) -> None:
        sample = (
            "ACTIVITY MANAGER PROCESS EXIT INFO\n"
            "    Historical Process Exit for uid=10864\n"
            "        ApplicationExitInfo #0:\n"
            "          timestamp=2026-12-22 17:00:29.390 pid=14467 realUid=10864\n"
            "          process=ai.jandal.assistant.debug reason=3 (LOW_MEMORY) subreason=0 (UNKNOWN) status=0\n"
            "        ApplicationExitInfo #1:\n"
            "          timestamp=2026-12-22 16:56:27.225 pid=23337\n"
        )
        reason = driver.parse_last_exit(sample)
        self.assertIn("LOW_MEMORY", reason)
        self.assertNotIn("16:56:27", reason)
        self.assertEqual(driver.parse_last_exit(""), "no exit record")

    def test_resume_stops_when_the_csv_header_differs(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for()
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = os.path.join(tmp, "run.csv")
            with open(csv_path, "w", encoding="utf8") as fh:
                fh.write("run_seed,turn,kind\n3001,1,filler\n")
            argv = ["--mode", "recall", "--out", os.path.join(tmp, "o.log"), "--csv", csv_path,
                    "--run-seed", "3001", "--start-turn", "2", "--end-turn", "2"]
            with mock.patch.object(sys, "argv", ["long_chat_thinking_driver.py", *argv]), \
                    mock.patch.dict(os.environ, {"ANDROID_SERIAL": "FAKE"}), \
                    mock.patch.object(driver, "adb", side_effect=phone.adb), self.assertRaises(SystemExit):
                driver.main()
        self.assertEqual(phone.calls, [])  # stopped before any phone call

    def test_the_dump_file_is_deleted_before_each_dump(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for()
        with mock.patch.object(driver, "adb", side_effect=phone.adb):
            driver.dump_ui("FAKE")
        self.assertLess(phone.index("shell", "rm", "-f", "/sdcard/jandal_ui.xml"),
                        phone.index("shell", "uiautomator", "dump", "/sdcard/jandal_ui.xml"))

    def test_an_unknown_ui_is_never_tapped(self) -> None:
        import unittest.mock as mock
        phone = self.phone_for()  # dumps return "" (no file): the UI is unknown
        with mock.patch.object(driver, "adb", side_effect=phone.adb):
            self.assertFalse(driver.tap_label("FAKE", ["new chat"]))
            with self.assertRaises(RuntimeError):
                driver.type_follow_up("FAKE", "Hello there.")
        self.assertFalse(any(c[:2] == ("shell", "input") for c in phone.calls))


if __name__ == "__main__":
    unittest.main()
