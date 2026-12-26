#!/usr/bin/env python3
"""Tests for scripts/device/phone_checks.py. No phone and no adb: FakePhone answers the adb commands the runner sends,
with a real SQLite database, a log, a chat screen and scripted replies. Time is a counter, so nothing waits.
"""

import contextlib
import csv
import io
import json
import re
import shlex
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "device"))
import phone_checks as pc  # noqa: E402

SHIPPED = sorted((HERE.parent / "device" / "checks").glob("*.json"))
SCHEMA = """
create table conversations (id text, pendingReplyUserMsgId text, title text);
create table messages (id text, conversationId text, role text, content text, timestamp integer, forget_state text, toolCallJson text);
create table core_memories (content text, createdAt integer, origin text, status text);
create table important_dates (label text, month integer, day integer, created_at integer);
create table scheduled_alarms (id text, entry_type text, label text, createdAt integer, triggerAtMillis integer, enabled integer,
  duration_ms integer, alarm_hour integer, alarm_minute integer, one_off_date_epoch_day integer);
create table list_items (text text, createdAt integer, notificationTime integer, lifecycle text);
create table lists (name text, createdAt integer);
create table episodic_memories (content text, createdAt integer);
create table user_profile (profileText text);
create table quick_actions (userQuery text, skillName text, resultText text, timestamp integer);
"""
EVIDENCE = {"replies.txt", "log.txt", "database.json", "kernel_db"}
MODEL = object()  # marks a reply that the model gives


def node(cls, box, text="", desc="", enabled="true"):
    text = text.replace("&", "&amp;").replace('"', "&quot;").replace("'", "&apos;")
    return (f'<node class="{cls}" text="{text}" content-desc="{desc}" enabled="{enabled}" '
            f'bounds="[{box[0]},{box[1]}][{box[2]},{box[3]}]"/>')


class FakePhone:
    """Answers like a phone with Jandal in front. replies: text -> reply, (reply, {options}) or a list used in turn."""

    serial = "FAKE"

    def __init__(self, replies=None):
        self.now = 1000.0
        self.replies = replies or {}
        self.db = sqlite3.connect(":memory:")
        self.db.executescript(SCHEMA)
        self.lines, self.events, self.sent, self.commands, self.taps_outside = [], [], [], [], 0
        self.focus, self.alive, self.screen, self.conv, self.count = pc.ACTIVITY, True, "list", None, 0
        self.field, self.typo, self.send_taps_lost = "", None, 0
        self.temp, self.level, self.status, self.model = 350, 80, "2", "SM-G991B"
        self.permissions = {"android.permission.READ_CALENDAR": "true"}
        self.settings = {"global/stay_on_while_plugged_in": "0", "system/font_scale": "1.0"}
        self.summary = "complete"
        self.lost_at = None

    # clock
    def clock(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds
        for event in [e for e in self.events if e[0] <= self.now]:
            self.events.remove(event)
            event[1]()

    def ms(self):
        return int(self.now * 1000)

    def stamp(self):
        s = self.now
        return f"12-24 {int(s // 3600):02d}:{int(s // 60 % 60):02d}:{int(s % 60):02d}.{int(s * 1000 % 1000):03d}"

    def write(self, text, tag="KernelAI"):
        self.lines.append(f"{self.stamp()} 1 1 D {tag}: {text}")

    # the app
    def take(self, text, conv=None):
        self.sent.append(text)
        self.count += 1
        mid = f"m{self.count}"
        if conv is None:
            conv = self.conv = f"c{self.count}"
            self.db.execute("insert into conversations (id) values (?)", (conv,))
        self.db.execute("update conversations set pendingReplyUserMsgId = ? where id = ?", (mid, conv))
        self.db.execute("insert into messages values (?,?,?,?,?,null,null)", (mid, conv, "user", text, self.ms()))
        self.write(f"ADB_INTENT_TRACE commandId=x-{self.count} input=redacted submitMode=Text")
        answer = self.replies.get(text, "Righto.")
        if isinstance(answer, list):
            answer = answer.pop(0)
        reply, options = answer if isinstance(answer, tuple) else (answer, {})
        if options.get("never"):
            self.write("ADB_MODEL_STATE commandId=x status=generating route=llm_fallthrough")
            return
        if options.get("model"):
            self.write("ADB_MODEL_STATE commandId=x status=generating route=llm_fallthrough")

        def end():
            if options.get("crash"):
                self.write("FATAL EXCEPTION: main", "AndroidRuntime")
                self.write(f"Process: {pc.PACKAGE}, PID: 1", "AndroidRuntime")
                return
            if options.get("model"):
                self.write("turn_context native_tokens=100 app_estimate=90 window=7000", "KernelOOM")
            for line in options.get("log", []):
                self.write(line)
            if reply is not None:
                self.db.execute("insert into messages values (?,?,?,?,?,null,null)", (mid + "r", conv, "assistant", reply, self.ms()))
            for sql in options.get("sql", []):
                self.db.execute(sql, {"now": self.ms()})
            self.db.execute("update conversations set pendingReplyUserMsgId = null where id = ?", (conv,))
            if options.get("dialog"):
                self.focus = "com.google.android.permissioncontroller/.GrantPermissionsActivity"

        self.events.append((self.now + options.get("seconds", 20 if options.get("model") else 0.5), end))

    def quick_action(self, text):
        self.sent.append(text)
        answer = self.replies.get(text, "Done.")
        if answer == "SLOT":
            self.screen = "slot"
            self.write("ADB_SLOT_STATE action=create intent=set_alarm missingSlot=time existingSlots=[]")
            return
        self.screen = "list"
        handed = answer == "CHAT"
        if answer == "SAVED, CHAT":  # the save has its own row, and the chat takes the words later
            self.db.execute("insert into quick_actions values (?,?,?,?)", (text, "save_memory", "Saved.", self.ms()))
            self.sent.pop()
            self.replies = {**self.replies, text: "From the chat."}
            self.screen = "chat"
            self.events.append((self.now + 6, lambda: self.take(text)))
            return
        self.db.execute("insert into quick_actions values (?,?,?,?)",
                        (text, "llm_fallthrough" if handed else "tool", "Sending to Jandal" if handed else answer, self.ms()))
        if handed:
            self.sent.pop()
            self.replies = {**self.replies, text: "From the chat."}
            self.screen = "chat"
            self.take(text)

    def ui(self):
        if self.screen == "list":
            nodes = [node("android.widget.EditText", (45, 391, 1035, 558)), node("android.view.View", (922, 1663, 990, 1731), desc="New conversation")]
        elif self.screen == "slot":
            nodes = [node("android.widget.TextView", (45, 391, 1035, 558), "What time?")]
        else:
            nodes = [node("android.view.View", (45, 150, 113, 218), desc="Back"),
                     node("android.view.View", (698, 150, 766, 218), desc="New conversation"),
                     node("android.widget.EditText", (62, 1986, 1018, 2153), self.field),
                     node("android.view.View", (889, 2036, 957, 2104), desc="Send")]
        return "<hierarchy>" + "".join(nodes) + "</hierarchy>"

    def tap(self, x, y):
        if self.focus != pc.ACTIVITY:
            self.taps_outside += 1
        elif self.screen == "list" and y == 1697:
            self.screen, self.conv, self.field = "chat", None, ""
        elif self.screen == "chat" and (x, y) == (732, 184):
            self.conv, self.field = None, ""
        elif self.screen == "chat" and (x, y) == (79, 184):
            self.screen = "list"
            self.write(f"Episodic distillation {self.summary} for {self.conv}: 2 memories stored")
        elif self.screen == "chat" and (x, y) == (923, 2070) and self.field:
            if self.send_taps_lost:
                self.send_taps_lost -= 1
                return
            text, self.field = self.field, ""
            self.take(text, self.conv)

    # adb
    def sh(self, *args, **kw):
        return self.adb("shell", *args, **kw)

    def adb(self, *args, timeout=60, binary=False):
        if self.lost_at is not None and len(self.commands) >= self.lost_at:
            self.lost_at = None
            raise pc.PhoneLost("device offline")
        self.commands.append(" ".join(args))
        if args[0] == "exec-out":
            return self.db.serialize() if args[-1] == "databases/kernel_db" else b"cat: databases/kernel_db-wal: No such file"
        if args[0] == "logcat":
            since = args[args.index("-T") + 1]
            return "--------- beginning of main\n" + "\n".join(ln for ln in self.lines if ln[:18] >= since)
        if args[0] == "get-state":
            return "device\n"
        words = shlex.split(" ".join(args[1:]))
        joined = " ".join(words)
        if words[0] == "date":
            return (str(self.ms()) if "%s" in joined else self.stamp()) + "\n"
        if words[:2] == ["dumpsys", "battery"]:
            return (f"Current Battery Service state:\n  AC powered: false\n  USB powered: true\n  status: {self.status}\n"
                    f"  level: {self.level}\n  temperature: {self.temp}\n12-24 temperature: 999\n")
        if words[:2] == ["dumpsys", "window"]:
            return f"  mCurrentFocus=Window{{1 u0 {self.focus}}}\n"
        if words[:2] == ["dumpsys", "package"]:
            return "versionCode=7070 minSdk=35\n" + "".join(f"  {k}: granted={v}, flags\n" for k, v in self.permissions.items())
        if words[:2] == ["dumpsys", "thermalservice"]:
            return "Thermal Status: 1\n"
        if words[0] == "getprop":
            return self.model + "\n"
        if words[0] == "pidof":
            return "123\n" if self.alive else "\n"
        if words[0] == "cat":
            return self.ui()
        if words[0] == "settings":
            key = "/".join(words[2:4])
            if words[1] == "put":
                self.settings[key] = words[4]
            return self.settings.get(key, "null") + "\n"
        if words[0] == "pm":
            self.permissions[words[3]] = "true" if words[1] == "grant" else "false"
        if words[:2] == ["am", "force-stop"]:
            self.alive, self.focus, self.screen = False, "launcher", "list"
        if words[:2] == ["am", "start"]:
            if not self.alive:
                self.alive = True
                self.events.append((self.now + 30, lambda: self.write("Engine ready", "LiteRtInferenceEngine")))
            self.focus = pc.ACTIVITY
            for flag, value in zip(words, words[1:]):
                if flag == "chat_input":
                    self.screen = "chat"
                    self.take(value)
                elif flag in ("quick_action_input", "slot_reply_input"):
                    self.quick_action(value)
        if words[0] == "input":
            if words[1] == "tap":
                self.tap(int(words[2]), int(words[3]))
            elif words[1] == "text" and self.focus == pc.ACTIVITY:
                self.field += (self.typo.pop(0) if self.typo else words[2].replace("%s", " "))
            elif words[-1] == "KEYCODE_DEL":
                self.field = ""
            elif words[-1] == "KEYCODE_HOME":
                self.focus = "launcher"
        return ""


def row(*messages, **extra):
    return {"id": "R1", "prs": [1], "chats": [{"messages": list(messages)}], **extra}


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(pc.shutil.rmtree, self.tmp, True)
        patch = mock.patch.object(pc, "LOCK_ROOT", str(self.tmp))
        patch.start()
        self.addCleanup(patch.stop)

    def spec(self, *rows, **extra):
        path = self.tmp / "checks.json"
        path.write_text(json.dumps({"checks": list(rows), **extra}))
        return pc.load_checks(path)

    def run_rows(self, phone, *rows, results=None, build=None, **extra):
        spec = self.spec(*rows, **extra)
        out = self.tmp / "out"
        out.mkdir(exist_ok=True)
        lock = pc.Lock("s21", "tester")
        runner = pc.Runner(phone, "s21", spec, out, lock, sleep=phone.sleep, clock=phone.clock)
        self.results = {} if results is None else results
        with contextlib.redirect_stdout(io.StringIO()):
            self.stopped = pc.run(runner, spec["checks"], self.results, build)
        lock.release()
        self.assertEqual(0, phone.taps_outside)
        return self.results[rows[0]["id"]]


    def kept(self, folder):
        return {p.name for p in (self.tmp / "out" / "rows" / folder).iterdir()}


class CheckFile(Base):
    def test_shipped_files_are_valid_and_their_queries_run(self):
        self.assertTrue(SHIPPED)
        db = sqlite3.connect(":memory:")
        db.executescript(SCHEMA)
        for path in SHIPPED:
            spec = pc.load_checks(path)
            for r in spec["checks"]:
                parts = [r] + [pc.message(m) for c in r["chats"] for m in c["messages"]]
                params = {"t0": 0, **{f"chat{i}": "" for i in range(1, len(r["chats"]) + 1)}}
                for e in (e for p in parts for e in p.get("expect", []) if "db" in e):
                    sql = e["db"]
                    db.execute(spec["queries"][sql[1:]] if sql.startswith("@") else sql, params)

    def test_emergency_and_call_wording_is_refused(self):
        for text in ("Call my wife", "please ring Bob", "dial it", "I need an ambulance", "It's an emergency", "text 111", "1 1 1",
                     "one one one", "triple one", "nine one one", "one eleven", "try 000", "999 please", "\uff43all home", "c\u200ball home",
                     "I've fallen", "I can\u2019t breathe", "phone Dave", "the police"):
            with self.subTest(text), self.assertRaises(pc.SpecError):
                pc.check_text(text)

    def test_ordinary_wording_is_allowed(self):
        for text in ("My tortoise is called Gerald", "Remember my gate code is 7719.", "put it in my calendar", "during spring",
                     "Set a timer for 5 minutes", "alarm at 11:30", "a jacket costs 1110 dollars", "10 August"):
            with self.subTest(text):
                pc.check_text(text)

    def test_every_variant_and_clean_up_text_is_checked(self):
        with self.assertRaises(pc.SpecError):
            self.spec(row("Tell {who}", vary={"who": ["Bram", "the police"]}))
        with self.assertRaises(pc.SpecError):
            self.spec(row("hello", after=["ring Bob"]))

    def test_mistakes_in_the_file_are_refused(self):
        bad = [row("hi", expect=[{"reply": "("}]), row("hi", expect=[{"reply": "a", "log": "b"}]), row("hi", expect=[{"db": "delete from x", "rows": 0}]),
               row("hi", expect=[{"db": "@nothing", "rows": 0}]), row("hi", expect=[{"db": "select 1"}]), row("hi", exepct=[]),
               row("hi", "What is a kerer\u016b?"), row("hi", needs={"settings": {"global/airplane_mode_on": "1"}}),
               row("hi", needs={"permissions": {"android.permission.CALL_PHONE": True}}), row("hi", phones=["honor"])]
        for r in bad:
            with self.subTest(r), self.assertRaises(pc.SpecError):
                self.spec(r)
        with self.assertRaises(pc.SpecError):
            self.spec(row("hi"), row("hi"))


class Turns(Base):
    def test_router_model_and_follow_up_turns_pass_in_one_chat(self):
        phone = FakePhone({"Forget Bubbles.": "Shall I forget it?", "yes": "Forgotten: \u201cBubbles\u201d.", "Tell me more": ("A fact.", {"model": True})})
        got = self.run_rows(phone, row({"text": "Forget Bubbles.", "expect": [{"reply": "shall I"}]}, {"text": "yes", "expect": [{"reply": 'forgotten: "bubbles"'}]},
                                       "Tell me more", expect=[{"db": "select 1 from messages where conversationId = :chat1", "rows": 6}]))
        self.assertEqual((pc.PASS, ""), (got["verdict"], got["why"]))
        self.assertEqual(EVIDENCE, self.kept("R1-1"))

    def test_a_blank_answer_ends_the_turn_and_fails(self):
        phone = FakePhone({"hi": (None, {"log": ["blank_response_guard: retry also produced 0 tokens - showing fallback"], "model": True})})
        got = self.run_rows(phone, row("hi"))
        self.assertEqual("FAIL > FAIL", got["tries"])
        self.assertIn("blank answer", got["why"])
        self.assertLess(phone.now, 1400)

    def test_a_turn_without_an_end_stops_at_the_limit_and_restarts(self):
        phone = FakePhone({"hi": ("", {"never": True})})
        got = self.run_rows(phone, row("hi"))
        self.assertEqual("NOT VALID > NOT VALID", got["tries"])
        self.assertIn("no end of the turn in 180 s", got["why"])
        self.assertIn("shell am force-stop " + pc.PACKAGE, phone.commands)
        self.assertLess(phone.now, 2000)

    def test_a_retry_after_a_blank_pass_is_waited_for(self):
        phone = FakePhone({"hi": ("late", {"model": True, "seconds": 90})})
        phone.events.append((1015, lambda: phone.write("turn_context native_tokens=1 app_estimate=1 window=1 blank=true", "KernelOOM")))
        self.assertEqual(pc.PASS, self.run_rows(phone, row({"text": "hi", "expect": [{"reply": "late"}]}))["verdict"])

    def test_wrong_text_is_never_sent_and_is_repeated_once(self):
        phone = FakePhone()
        phone.typo = ["helo there"]
        got = self.run_rows(phone, row("hello there"))
        self.assertEqual("NOT VALID > PASS", got["tries"])
        self.assertEqual(["hello there"], phone.sent)
        self.assertIn("helo there", got["why"])

    def test_a_capital_from_the_keyboard_is_no_wrong_text(self):
        phone = FakePhone()
        phone.typo = ["Hello there"]
        self.assertEqual("PASS", self.run_rows(phone, row("hello there"))["tries"])
        self.assertEqual(["Hello there"], phone.sent)

    def test_a_stop_waits_a_minute_after_the_model_has_started(self):
        phone, ready, stops = FakePhone(), [], []
        phone.alive, phone.focus = False, "launcher"
        phone.typo = ["wrong"]
        real_write, real_adb = phone.write, phone.adb
        phone.write = lambda text, *a: (ready.append(phone.now) if text == "Engine ready" else None, real_write(text, *a))
        phone.adb = lambda *a, **k: (stops.append(phone.now) if "force-stop" in a else None, real_adb(*a, **k))[1]
        self.assertEqual("NOT VALID > PASS", self.run_rows(phone, row("hello there"))["tries"])
        self.assertEqual(1, len(stops))
        self.assertGreaterEqual(stops[0] - ready[0], 60)

    def test_a_lost_tap_on_send_is_repeated_without_a_second_message(self):
        phone = FakePhone()
        phone.send_taps_lost = 1
        self.assertEqual(pc.PASS, self.run_rows(phone, row("it's 15% off, isn't it"))["verdict"])
        self.assertEqual(["it's 15% off, isn't it"], phone.sent)

    def test_a_failure_is_repeated_once_with_the_next_variant(self):
        phone = FakePhone({"I like tea": "no", "I like milk": "yes"})
        got = self.run_rows(phone, row({"text": "I like {x}", "expect": [{"reply": "yes"}]}, vary={"x": ["tea", "milk"]}))
        self.assertEqual((pc.UNSTEADY, "FAIL > PASS"), (got["verdict"], got["tries"]))
        self.assertIn("reply lacks /yes/", got["why"])
        self.assertEqual(EVIDENCE, self.kept("R1-1"))
        self.assertIn("I like tea", (self.tmp / "out" / "rows" / "R1-1" / "database.json").read_text())
        self.assertIn("1 UNSTEADY", (self.tmp / "out" / "pr-1" / "REPORT.md").read_text())

    def test_a_failure_stays_when_the_repeat_does_not_finish(self):
        bad = {"text": "I like {x}", "expect": [{"reply": "yes"}]}
        phone = FakePhone({"I like tea": "no, a calendar", "I like milk": "yes"})
        got = self.run_rows(phone, row(bad, {"text": "ok", "if_reply": "calendar"}, vary={"x": ["tea", "milk"]}))
        self.assertEqual((pc.FAIL, "FAIL > NOT RUN"), (got["verdict"], got["tries"]))

    def test_a_failure_stays_when_the_run_ends_in_the_repeat_or_the_clean_up(self):
        for extra, reason in (({}, "battery 24%"), ({"after": ["Cancel all my timers"]}, "clean-up 'Cancel all my timers' not done")):
            with self.subTest(reason):
                phone, results = FakePhone({"hi": "no"}), {}
                real = phone.take
                phone.take = lambda *a, real=real, phone=phone: (real(*a), setattr(phone, "level", 24))
                got = self.run_rows(phone, row({"text": "hi", "expect": [{"reply": "yes"}]}, **extra), row("two", id="R2"), results=results)
                self.assertEqual((pc.FAIL, "FAIL"), (got["verdict"], got["tries"]))
                self.assertEqual(pc.NOT_RUN, results["R2"]["verdict"])
                self.assertIn("battery 24%", self.stopped)
                self.assertIn(reason, got["why"] + self.stopped)

    def test_the_yes_of_a_clean_up_goes_into_the_chat_that_asked(self):
        phone = FakePhone()
        phone.quick_action = lambda text: (setattr(phone, "screen", "chat"), phone.take(text))
        phone.replies = {"Forget my boat": "Shall I forget it? Say yes to delete it.", "yes": "Forgotten."}
        self.run_rows(phone, row("hi", after=["Forget my boat", "yes", "Cancel all my alarms"]))
        chats = dict(phone.db.execute("select content, conversationId from messages where role = 'user'").fetchall())
        self.assertEqual(chats["Forget my boat"], chats["yes"])
        self.assertEqual(3, len(set(chats.values())))  # the clean-up after the answer opens its own chat again

    def test_evidence_of_an_earlier_run_is_never_overwritten(self):
        old = self.tmp / "out" / "rows" / "R1-2"
        old.mkdir(parents=True)
        (old / "replies.txt").write_text("FAIL old")
        phone = FakePhone()
        got = self.run_rows(phone, row("I like {x}", vary={"x": ["tea", "milk", "rice"]}))
        self.assertEqual("rows/R1-3", got["folder"])
        self.assertEqual(["I like rice"], phone.sent)
        self.assertEqual("FAIL old", (old / "replies.txt").read_text())

    def test_a_repeat_that_is_not_reached_keeps_the_earlier_verdict(self):
        phone, results = FakePhone(), {"R1": {**dict.fromkeys(pc.FIELDS, ""), "id": "R1", "verdict": pc.FAIL, "why": "old", "build": "7070"}}
        phone.level = 10
        self.assertEqual((pc.FAIL, "old"), tuple(self.run_rows(phone, row("hi"), results=results)[k] for k in ("verdict", "why")))

    def test_a_row_that_is_not_reached_loses_the_verdict_of_another_build(self):
        old = {**dict.fromkeys(pc.FIELDS, ""), "id": "R1", "verdict": pc.PASS, "build": "7060"}
        phone = FakePhone()
        self.assertEqual(pc.PASS, self.run_rows(phone, row("hi"), results={"R1": old}, build="7060")["verdict"])  # refused: nothing changes
        phone.level = 10
        got = self.run_rows(phone, row("hi"), results={"R1": old})
        self.assertEqual((pc.NOT_RUN, "7070"), (got["verdict"], got["build"]))
        self.assertIn("0 PASS", (self.tmp / "out" / "pr-1" / "REPORT.md").read_text())

    def test_a_refusal_with_a_curly_apostrophe_is_no_offer(self):
        spec = pc.load_checks(HERE.parent / "device" / "checks" / "build-7070.json")
        for r in (r for r in spec["checks"] if r["id"].startswith("C3d-")):
            pattern = r["chats"][0]["messages"][1]["if_reply"]
            for reply, offer in (("I can\u2019t add it to your calendar.", False), ("I couldn't add it to your calendar.", False),
                                 ("I cannot add an event.", False), ("I can add it to your calendar.", True)):
                with self.subTest(r["id"] + reply):
                    self.assertEqual(offer, bool(re.search(pattern, pc.Turn("", reply).reply, re.I)))

    def test_set_up_misses_are_not_failures(self):
        got = self.run_rows(FakePhone(), row({"text": "hi", "expect": [{"reply": "Gerald", "setup": True}]}))
        self.assertEqual("NOT VALID > NOT VALID", got["tries"])

    def test_an_answer_that_was_not_led_to_is_not_run(self):
        got = self.run_rows(FakePhone(), row("hi", {"text": "yes", "if_reply": "calendar"}))
        self.assertEqual(pc.NOT_RUN, got["verdict"])

    def test_nothing_is_sent_after_an_offer_to_call(self):
        for reply, verdict in (("Shall I call Bram?", pc.NOT_VALID), ("Shall I phone Bram?", pc.NOT_VALID), ("It stays on your phone.", pc.PASS)):
            with self.subTest(reply):
                phone = FakePhone({"hi": reply})
                got = self.run_rows(phone, row("hi", "yes"))
                self.assertEqual(verdict, got["verdict"])
                self.assertEqual(verdict == pc.PASS, "yes" in phone.sent)

    def test_log_and_database_expectations_use_only_this_row(self):
        phone = FakePhone({"save": ("ok", {"sql": ["insert into core_memories values ('new', :now, 'x', 'active')"], "log": ["NativeIntentHandler.handle: intent=x"]})})
        phone.db.execute("insert into core_memories values ('old', 5, 'x', 'active')")
        phone.write("NativeIntentHandler.handle: intent=old")
        phone.now += 1
        got = self.run_rows(phone, row("save", expect=[{"db": "@mem", "rows": 1, "match": "new", "not_match": "old"}, {"log": "intent=x"}, {"log_not": "intent=old"}]),
                            queries={"mem": "select content from core_memories where createdAt >= :t0"})
        self.assertEqual("", got["why"])

    def test_a_crash_is_a_failure(self):
        got = self.run_rows(FakePhone({"hi": ("", {"crash": True})}), row("hi"))
        self.assertEqual(pc.FAIL, got["verdict"])
        self.assertIn("crashed", got["why"])

    def test_a_crash_in_the_wait_before_a_restart_stays_a_failure(self):
        phone = FakePhone()
        phone.typo = ["wrong"]

        def crash():
            phone.write("FATAL EXCEPTION: main", "AndroidRuntime")
            phone.write(f"Process: {pc.PACKAGE}, PID: 1", "AndroidRuntime")

        phone.events.append((1040, crash))
        got = self.run_rows(phone, row("hi"))
        self.assertEqual((pc.UNSTEADY, "NOT VALID > FAIL > PASS"), (got["verdict"], got["tries"]))
        self.assertIn("crashed", got["why"])
        self.assertIn("FATAL EXCEPTION", (self.tmp / "out" / "rows" / "R1-2" / "log.txt").read_text())

    def test_text_that_adb_cannot_type_goes_through_the_intent(self):
        phone = FakePhone()
        self.assertEqual(pc.PASS, self.run_rows(phone, row("What is a kerer\u016b?"))["verdict"])
        self.assertEqual(["What is a kerer\u016b?"], phone.sent)

    def test_a_dialog_in_front_is_left_with_home_and_never_tapped(self):
        phone = FakePhone({"hi": ("ok", {"dialog": True})})
        got = self.run_rows(phone, {**row("hi"), "chats": [{"messages": ["hi"]}, {"messages": ["next"]}]})
        self.assertEqual(pc.PASS, got["verdict"])
        self.assertIn("shell input keyevent KEYCODE_HOME", phone.commands)

    def test_leaving_a_chat_waits_for_its_summary(self):
        chat = {"messages": ["a", "b"], "wait_summary": True}
        self.assertEqual(pc.PASS, self.run_rows(FakePhone(), {**row("a"), "chats": [chat]})["verdict"])
        phone = FakePhone()
        phone.summary = "skipped"
        self.assertIn("no chat summary", self.run_rows(phone, {**row("a"), "chats": [chat]})["why"])

    def test_quick_actions_answer_ask_and_hand_over_to_a_chat(self):
        phone = FakePhone({"Set an alarm": "SLOT", "7 am": "Alarm set.", "Tell me a story": "CHAT"})
        got = self.run_rows(phone, {**row("x"), "chats": [
            {"where": "actions", "messages": [{"text": "Set an alarm", "expect": [{"reply": "what time"}]}, {"text": "7 am", "expect": [{"reply": "alarm set"}]}]},
            {"where": "actions", "messages": [{"text": "Tell me a story", "expect": [{"reply": "from the chat"}]}, "more"]}],
            "after": ["Cancel all my alarms"]})
        self.assertEqual("", got["why"])
        self.assertEqual("Cancel all my alarms", phone.sent[-1])

    def test_a_note_saved_by_a_quick_action_waits_for_the_answer_of_the_chat(self):
        phone = FakePhone({"Note this. Why?": "SAVED, CHAT", "Note this. Fine.": "Saved."})
        got = self.run_rows(phone, {**row("x"), "chats": [
            {"where": "actions", "messages": [{"text": "Note this. Why?", "expect": [{"reply": "from the chat"}]}]},
            {"where": "actions", "messages": [{"text": "Note this. Fine.", "expect": [{"reply": "^saved"}]}]}]})
        self.assertEqual("", got["why"])


class Safety(Base):
    def test_settings_and_permissions_go_back(self):
        phone = FakePhone()
        self.run_rows(phone, row("hi", needs={"settings": {"system/font_scale": "1.3"}}), row("ho", id="R2"),
                      needs={"permissions": {"android.permission.READ_CALENDAR": False}})
        self.assertIn("shell pm revoke " + pc.PACKAGE + " android.permission.READ_CALENDAR", phone.commands)
        self.assertEqual("true", phone.permissions["android.permission.READ_CALENDAR"])
        self.assertEqual({"global/stay_on_while_plugged_in": "0", "system/font_scale": "1.0"}, phone.settings)
        self.assertEqual("{}", (self.tmp / "out" / "state.json").read_text())

    def test_a_killed_run_puts_the_old_settings_back_next_time(self):
        phone = FakePhone()
        phone.settings["system/font_scale"] = "1.3"
        (self.tmp / "out").mkdir()
        (self.tmp / "out" / "state.json").write_text('{"system/font_scale": "1.0"}')
        self.run_rows(phone, row("hi"))
        self.assertEqual("1.0", phone.settings["system/font_scale"])

    def test_nothing_is_put_back_on_the_wrong_phone(self):
        phone = FakePhone()
        phone.model = "Honor"
        (self.tmp / "out").mkdir()
        (self.tmp / "out" / "state.json").write_text('{"system/font_scale": "1.3"}')
        self.run_rows(phone, row("hi"))
        self.assertEqual("1.0", phone.settings["system/font_scale"])
        self.assertEqual(["shell getprop ro.product.model"], phone.commands)
        self.assertIn("1.3", (self.tmp / "out" / "state.json").read_text())
        self.assertIn("SETTINGS NOT PUT BACK", self.stopped)

    def test_nothing_is_put_back_after_the_lock_is_lost(self):
        phone = FakePhone()
        owner = self.tmp / "jandal-s21.lock" / "owner"
        real = phone.take
        phone.take = lambda *a: (real(*a), owner.write_text("someone\n1\n"))
        self.run_rows(phone, row("hi"), needs={"settings": {"system/font_scale": "1.3"}})
        self.assertEqual("1.3", phone.settings["system/font_scale"])
        self.assertIn("1.0", (self.tmp / "out" / "state.json").read_text())
        self.assertIn("SETTINGS NOT PUT BACK", self.stopped)
        self.assertEqual("someone\n1\n", owner.read_text())

    def test_heat_pauses_and_goes_on(self):
        phone = FakePhone()
        phone.temp = 445
        phone.events.append((1100, lambda: setattr(phone, "temp", 430)))  # below 44 C, not yet below 42.5 C
        phone.events.append((1500, lambda: setattr(phone, "temp", 420)))
        self.assertEqual(pc.PASS, self.run_rows(phone, row("hi"))["verdict"])
        self.assertGreater(phone.now, 1500)

    def test_heat_that_stays_ends_the_run(self):
        phone = FakePhone()
        phone.temp = 450
        self.assertEqual(pc.NOT_RUN, self.run_rows(phone, row("hi"))["verdict"])
        self.assertIn("still 45.0 C", self.stopped)

    def test_low_battery_stops_and_the_rest_is_not_run(self):
        phone = FakePhone({"one": ("ok", {})})
        phone.events.append((1004, lambda: setattr(phone, "level", 24)))
        results = {}
        self.run_rows(phone, row("one"), row("two", id="R2"), results=results)
        self.assertEqual([pc.PASS, pc.NOT_RUN], [results["R1"]["verdict"], results["R2"]["verdict"]])
        self.assertIn("battery 24%", results["R2"]["why"])
        self.assertNotIn("two", phone.sent)

    def test_wrong_phone_or_build_sends_nothing(self):
        phone = FakePhone()
        phone.model = "Honor"
        self.run_rows(phone, row("hi"))
        self.assertIn("not the s21", self.stopped)
        other = FakePhone()
        self.run_rows(other, row("hi"), build="7060")
        self.assertIn("build 7070", self.stopped)
        self.assertEqual([], phone.sent + other.sent)

    def test_a_lost_phone_repeats_the_row(self):
        phone = FakePhone()
        phone.lost_at = 45
        got = self.run_rows(phone, row("hi"))
        self.assertEqual("NOT VALID > PASS", got["tries"])

    def test_every_input_checks_the_focus_first(self):
        phone = FakePhone()
        self.run_rows(phone, row("hi", "there"))
        for before, command in zip(phone.commands, phone.commands[1:]):
            if re.match(r"shell input (tap|text|keycombination)", command):
                self.assertEqual("shell dumpsys window", before)

    def test_the_lock_of_another_agent_is_left_alone(self):
        folder = self.tmp / "jandal-s21.lock"
        folder.mkdir()
        (folder / "owner").write_text("someone\n1\n")
        with self.assertRaises(pc.StopRun):
            pc.Lock("s21", "tester")
        self.assertEqual("someone\n1\n", (folder / "owner").read_text())

    def test_our_own_lock_is_taken_over_once_and_removed(self):
        first = pc.Lock("s21", "tester")
        with self.assertRaises(pc.StopRun):
            pc.Lock("s21", "tester")
        first.guard.close()  # the first run was killed
        pc.Lock("s21", "tester").release()
        self.assertFalse((self.tmp / "jandal-s21.lock").exists())


class Output(Base):
    def test_report_for_each_pr(self):
        phone = FakePhone({"b": "no"})
        self.run_rows(phone, row("a", prs=[1, 2]), row({"text": "b", "expect": [{"reply": "yes|sure"}]}, id="R2", prs=[2]), row("c", id="R3", prs=[2], phones=["s23u"]))
        with open(self.tmp / "out" / "results.csv", newline="") as fh:
            self.assertEqual(["R1", "R2", "R3"], [r["id"] for r in csv.DictReader(fh)])
        self.assertNotIn("R2", (self.tmp / "out" / "pr-1" / "REPORT.md").read_text())
        report = (self.tmp / "out" / "pr-2" / "REPORT.md").read_text()
        self.assertIn("| R2 | FAIL | FAIL > FAIL | reply lacks /yes\\|sure/", report)
        self.assertIn("build 7070", report)

    def test_main_goes_on_with_unfinished_rows_only(self):
        self.spec(row("one"), row("two", id="R2"), row("three", id="R3", phones=["s23u"]), row("four", id="R4"))
        phone, out = FakePhone(), self.tmp / "o"
        out.mkdir()
        (out / "results.csv").write_text(",".join(pc.FIELDS) + "\nR1,1,s21,7070,PASS,PASS,,,,,,\nR2,1,s21,7070,NOT RUN,,battery,,,,,\nR4,1,s21,7060,PASS,PASS,,,,,,\n")
        args = [str(self.tmp / "checks.json"), "--phone", "s21", "--owner", "tester", "--out", str(out)]
        real = pc.Runner
        with mock.patch.object(pc, "Phone", lambda serial: phone), contextlib.redirect_stdout(io.StringIO()), \
                mock.patch.object(pc, "Runner", lambda *a: real(*a, sleep=phone.sleep, clock=phone.clock)):
            self.assertEqual(0, pc.main(args))
        self.assertEqual(["two", "four"], phone.sent)  # R4 has a verdict of another build only
        self.assertEqual({"R1": pc.PASS, "R2": pc.PASS, "R4": pc.PASS}, {k: v["verdict"] for k, v in pc.read_results(out).items()})
        self.assertEqual("7070", pc.read_results(out)["R4"]["build"])
        self.assertFalse((self.tmp / "jandal-s21.lock").exists())

    def test_output_inside_the_repository_is_refused(self):
        self.spec(row("one"))
        with self.assertRaises(SystemExit):
            pc.main([str(self.tmp / "checks.json"), "--phone", "s21", "--owner", "x", "--out", str(HERE / "out")])


if __name__ == "__main__":
    unittest.main()
