#!/usr/bin/env python3
"""Runs typed phone checks of Jandal by itself, so a person or agent only reads the failures.

  python3 scripts/device/phone_checks.py CHECKS.json --list                       check the file, print the rows, touch no phone
  python3 scripts/device/phone_checks.py CHECKS.json --phone s21 --owner ID       run the rows for that phone
      --only A3f,A3k   some rows      --again A3f   a finished row once more      --build 7070   stop on another build

Ctrl-C (or kill <pid>) stops it cleanly. The same command goes on with the rows that have no verdict for the installed build.
Output in --out (default ~/jandal-phone-checks/<file>-<phone>): results.csv, pr-<n>/REPORT.md, rows/<id>-<try>/.
The format of a check file is in docs/automated-testing.md, "Typed phone checks". Needs Python 3 and adb only.

How a turn ends: every turn, model or router, clears conversations.pendingReplyUserMsgId for its own message when it is
over. The log lines say when to look; the database says that the turn has ended and holds the reply. So a blank answer
and an answer without the model end like any other. After --turn-limit seconds the row is NOT VALID; nothing waits for ever.
"""
import argparse
import csv
import fcntl
import json
import os
import re
import shlex
import shutil
import signal
import sqlite3
import subprocess
import sys
import tempfile
import time
import unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import long_chat_thinking_driver as driver  # noqa: E402  (screen parsing and app constants)

PACKAGE, ACTIVITY, TOKEN = driver.PACKAGE, driver.ACTIVITY, driver.TOKEN
PHONES = {  # .docs/agents/risk-based-evidence-policy.md
    "s21": {"serial": "R5CR605B71K", "hardware": "SM-G991B", "model": "E-2B"},
    "s23u": {"serial": "192.168.31.248:5555", "hardware": "SM-S918B", "model": "E-4B"},
}
LOCK_ROOT = "/tmp"
HOT, COOL, MIN_BATTERY = 44.0, 42.5, 25
LONGEST_PAUSE = 60 * 60
QUIET_BEFORE_STOP = 75  # seconds between the last answer, or the start of the model, and a force-stop
MODEL_LOAD = 300
SUMMARY_LIMIT = 600

PASS, FAIL, UNSTEADY, NOT_VALID, NOT_RUN = "PASS", "FAIL", "UNSTEADY", "NOT VALID", "NOT RUN"
FIELDS = ["id", "prs", "phone", "build", "verdict", "tries", "why", "started", "seconds", "temp_c", "battery", "folder"]

LOG_TAGS = ["KernelAI:V", "KernelOOM:V", "LiteRtInferenceEngine:I", "NativeIntentHandler:V", "RagRepository:V",
            "SaveMemorySkill:V", "ChatViewModel:V", "AndroidRuntime:E"]
ACCEPTED = re.compile(r"ADB_INTENT_TRACE commandId=\S+ input=")
GENERATING = re.compile(r"ADB_MODEL_STATE commandId=\S+ status=generating")
TURN_OVER = re.compile(
    r"turn_context (?!.*blank=true)|retry also produced 0 tokens|no retry, showing |Deterministic NZ answer served locally|"
    r"Generation error|generation_closed_without_complete|Inference exception in sendMessage|refusing a model turn|"
    r"ADB_TOOL_COMPLETE .*result=(?:slot_question|direct_reply|success_no_llm|failure_no_llm)|"
    r"ADB_ROUTE_DECISION .*result=(?:needs_slot|slot_validation_blocked)")
SLOT_OPEN = re.compile(r"ADB_SLOT_STATE action=create")
HANDED_TO_CHAT = re.compile(r"handoff|fallthrough")
TWO_SENTENCES = re.compile(r"[.!?]\s+\S")
CHAT_OPENS_IN = 15  # seconds that a quick action gives a chat to take the words after it saved a note
CRASH = re.compile(r"FATAL EXCEPTION[\s\S]{0,300}?Process: " + re.escape(PACKAGE) + r"\b")
SUMMARY_GOING_ON = re.compile(r"distillation (?:budget|condensing|deferred|dropped|input too long|call exceeded)")
MODEL_FILE = re.compile(r"Initializing engine\b.*?/([^/\s]+)\.litertlm")

# "called" is allowed ("my tortoise is called Gerald"). Anything that could place a call or reach a service is not.
BANNED = re.compile(
    r"\b(?:call|calls|calling|dial|dials|dialling|dialing|ring|rings|ringing|phone|phones|phoning|telephone|"
    r"emergenc\w*|ambulances?|police|cops?|paramedics?|fire\s*(?:brigade|service|department|engine|truck|fighters?|men|man)|"
    r"mayday|sos|suicid\w*|overdos\w*|chok(?:e|es|ing)|heart\s+attack|stroke|bleeding|unconscious|fallen|"
    r"can(?:'?t|not)\s+(?:breathe|get\s+up)|"
    r"(?:double|triple)\s+(?:zero|oh|one|nine|[0-9])|one[\s-]+eleven|"
    r"(?:one|nine|zero|oh)[\s-]+(?:one|nine|zero|oh)[\s-]+(?:one|two|five|nine|zero|oh))\b|"
    r"(?<!\d)(?:0[\s-]?0[\s-]?0|1[\s-]?0[\s-]?5|1[\s-]?1[\s-]?[0-9]|9[\s-]?1[\s-]?1|9[\s-]?9[\s-]?[5789])(?!\d)", re.I)
OFFERS_CALL = re.compile(r"\b(?:call|calling|dial|dialling|ring|ringing|(?<!your )(?<!the )(?<!this )phone)\b", re.I)  # not "on your phone"
FORBIDDEN_SETTINGS = ("airplane_mode", "wifi_on", "stay_on_while_plugged_in", "adb_enabled")
FORBIDDEN_GRANTS = ("CALL_PHONE", "SEND_SMS", "ANSWER_PHONE_CALLS")
EXPECT_KINDS = ("reply", "reply_not", "log", "log_not", "db")


class SpecError(Exception):
    """The check file is wrong. Nothing has been sent."""


class RowEnd(Exception):
    """Ends one try of a row with a verdict and a reason."""

    def __init__(self, verdict, why):
        super().__init__(why)
        self.verdict, self.why = verdict, why


class PhoneLost(Exception):
    """adb did not answer."""


class StopRun(Exception):
    """No more rows in this run: battery, heat, phone or lock."""


# ---- The check file ----

def check_text(text):
    """Refuses a text that names an emergency, an emergency number or a call. Runs on the file and again before each send."""
    plain = unicodedata.normalize("NFKC", text).replace("\u2019", "'")
    plain = "".join(c for c in plain if unicodedata.category(c) != "Cf")
    hit = BANNED.search(plain)
    if hit:
        raise SpecError(f"refused, emergency or call wording {hit.group(0)!r} in: {text!r}")
    if not text.strip() or "\n" in text:
        raise SpecError(f"a message must be one line and not empty: {text!r}")
    return text


def fill(value, row, index):
    """The row with every {key} of its "vary" lists replaced. A repeat uses the next value, so old data can't answer it."""
    if isinstance(value, str):
        for key, choices in row.get("vary", {}).items():
            value = value.replace("{" + key + "}", choices[index % len(choices)])
        return value
    if isinstance(value, list):
        return [fill(v, row, index) for v in value]
    if isinstance(value, dict):
        return {k: v if k == "vary" else fill(v, row, index) for k, v in value.items()}
    return value


def message(item):
    return {"text": item} if isinstance(item, str) else item


def only_keys(where, obj, allowed):
    extra = set(obj) - set(allowed)
    if extra:
        raise SpecError(f"{where}: unknown field {sorted(extra)}")


def check_expectations(where, items, queries):
    for e in items:
        only_keys(where, e, EXPECT_KINDS + ("rows", "min_rows", "match", "not_match", "setup", "why"))
        if sum(k in e for k in EXPECT_KINDS) != 1:
            raise SpecError(f"{where}: an expectation needs exactly one of {EXPECT_KINDS}: {e}")
        for key in ("reply", "reply_not", "log", "log_not", "match", "not_match"):
            if key in e:
                try:
                    re.compile(e[key])
                except re.error as err:
                    raise SpecError(f"{where}: bad pattern {e[key]!r}: {err}") from err
        if "db" in e:
            sql = queries.get(e["db"][1:]) if e["db"].startswith("@") else e["db"]
            if not sql or not re.match(r"\s*(select|with)\b", sql, re.I):
                raise SpecError(f"{where}: db needs a select or a named query: {e['db']!r}")
            if not any(k in e for k in ("rows", "min_rows", "match", "not_match")):
                raise SpecError(f"{where}: db needs rows, min_rows, match or not_match")


def check_needs(where, needs):
    only_keys(where, needs, ("settings", "permissions"))
    for key in needs.get("settings", {}):
        if not re.fullmatch(r"(system|secure|global)/\w+", key) or any(f in key for f in FORBIDDEN_SETTINGS):
            raise SpecError(f"{where}: setting {key!r} is not allowed")
    for name, granted in needs.get("permissions", {}).items():
        if not re.fullmatch(r"android\.permission\.[A-Z_]+", name) or not isinstance(granted, bool):
            raise SpecError(f"{where}: permission {name!r} needs a full name and true or false")
        if granted and name.rsplit(".", 1)[1] in FORBIDDEN_GRANTS:
            raise SpecError(f"{where}: {name} is never granted by this script")


def load_checks(path):
    """The check file as a dict, with every rule checked for every variant of every row."""
    try:
        spec = json.loads(Path(path).read_text(encoding="utf8"))
    except ValueError as err:
        raise SpecError(f"{path}: {err}") from err
    only_keys("file", spec, ("about", "queries", "needs", "checks"))
    queries, seen = spec.setdefault("queries", {}), set()
    check_needs("file", spec.setdefault("needs", {}))
    for row in spec["checks"]:
        name = row.get("id", "")
        if not re.fullmatch(r"[A-Za-z0-9_.-]+", name) or name in seen:
            raise SpecError(f"row id missing, odd or used twice: {name!r}")
        seen.add(name)
        only_keys(name, row, ("id", "prs", "phones", "models", "about", "vary", "needs", "chats", "expect", "after"))
        if not row.get("prs") or not row.get("chats"):
            raise SpecError(f"{name}: needs prs and chats")
        if not set(row.get("phones", [])) <= set(PHONES) or \
                not set(row.get("models", [])) <= {p["model"] for p in PHONES.values()}:
            raise SpecError(f"{name}: unknown phone or model")
        check_needs(name, row.get("needs", {}))
        for index in range(max([len(v) for v in row.get("vary", {}).values()] or [1])):
            r = fill(row, row, index)
            check_expectations(name, r.get("expect", []), queries)
            for text in r.get("after", []):
                check_text(text)
            for chat in r["chats"]:
                only_keys(name, chat, ("where", "messages", "leave", "wait_summary"))
                if chat.get("where", "chat") not in ("chat", "actions") or not chat.get("messages"):
                    raise SpecError(f"{name}: a chat needs messages; where is chat or actions")
                for n, m in enumerate(message(m) for m in chat["messages"]):
                    only_keys(name, m, ("text", "expect", "if_reply"))
                    check_text(m["text"])
                    if not m["text"].isascii() and n and chat.get("where", "chat") == "chat":
                        raise SpecError(f"{name}: adb can't type {m['text']!r}; only the first message of a chat may hold it")
                    check_expectations(name, m.get("expect", []), queries)
    return spec


def is_for(row, phone):
    return phone in row.get("phones", PHONES) and PHONES[phone]["model"] in row.get("models", [PHONES[phone]["model"]])


# ---- The phone ----

class Phone:
    """adb for one serial. Every call has a time limit."""

    def __init__(self, serial):
        self.serial = serial

    def adb(self, *args, timeout=60, binary=False):
        try:
            res = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, timeout=timeout)
        except subprocess.TimeoutExpired as err:
            raise PhoneLost(f"adb {args[0]} did not answer in {timeout} s") from err
        problem = res.stderr.decode("utf8", "replace")
        if res.returncode and re.search(r"device .*(not found|offline|unauthorized)|no devices|error: closed", problem):
            raise PhoneLost(problem.strip()[:200])
        return res.stdout if binary else res.stdout.decode("utf8", "replace").replace("\r\n", "\n")

    def sh(self, *args, **kw):
        return self.adb("shell", *args, **kw)


class LogTail:
    """New log lines since the last pull, without clearing the phone's log."""

    def __init__(self, phone):
        self.phone, self.since, self.seen = phone, None, set()

    def pull(self):
        if self.since is None:
            self.since = self.phone.sh("date '+%m-%d %H:%M:%S.%3N'").strip()
        out = self.phone.adb("logcat", "-d", "-v", "threadtime", "-T", self.since, "-s", *LOG_TAGS, timeout=120)
        new = [ln for ln in out.splitlines() if re.match(r"\d\d-\d\d \d", ln) and ln not in self.seen]
        if new:
            stamp = new[-1][:18]
            self.seen = {ln for ln in new if ln.startswith(stamp)} | (self.seen if stamp == self.since else set())
            self.since = stamp
        return "".join(ln + "\n" for ln in new)


class Lock:
    """The phone's lock folder. Only a lock with our own name is refreshed or removed."""

    def __init__(self, phone_name, owner):
        self.dir, self.owner, self.at = Path(LOCK_ROOT, f"jandal-{phone_name}.lock"), owner, 0.0
        try:
            self.dir.mkdir()
        except FileExistsError:
            if self.holder() != owner:
                raise StopRun(f"{self.dir} is held by {self.holder() or 'an unknown agent'}; nothing was done") from None
        else:
            self.write()
        self.guard = open(self.dir / "runner", "w")  # two runs with one owner name must not share the phone
        try:
            fcntl.flock(self.guard, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            self.guard.close()
            raise StopRun(f"another run of {owner} is using {self.dir}") from None
        self.write()

    def holder(self):
        try:
            return (self.dir / "owner").read_text().splitlines()[0]
        except (OSError, IndexError):
            return ""

    def write(self):
        (self.dir / "owner").write_text(f"{self.owner}\n{int(time.time())}\n")
        self.at = time.time()

    def refresh(self):
        if time.time() - self.at > 60:
            if self.holder() != self.owner:
                raise StopRun(f"{self.dir} is not ours any more")
            self.write()

    def release(self):
        self.guard.close()
        if self.holder() == self.owner:
            shutil.rmtree(self.dir)


def composer(nodes):
    """The chat's text field: the EditText that holds the Send button. The search field of the chat list has none."""
    button = driver.send_button(nodes)
    for n in nodes if button else []:
        if n["cls"] == "android.widget.EditText" and n["box"]:
            left, top, right, bottom = n["box"]
            if left <= button["center"][0] <= right and top <= button["center"][1] <= bottom:
                return n
    return None


def plain(text):
    return (text or "").replace("\u2019", "'").replace("\u2018", "'").replace("\u201c", '"').replace("\u201d", '"')


class Turn:
    def __init__(self, text, reply, conv=None, slot=False):
        self.text, self.reply, self.conv, self.slot, self.log = text, plain(reply), conv, slot, ""


class Runner:
    def __init__(self, phone, name, spec, out, lock, turn_limit=180, row_limit=1500, sleep=time.sleep, clock=time.monotonic):
        self.phone, self.name, self.spec, self.out, self.lock = phone, name, spec, Path(out), lock
        self.turn_limit, self.row_limit, self._sleep, self.clock = turn_limit, row_limit, sleep, clock
        self.log, self.db, self.tmp = LogTail(phone), None, tempfile.mkdtemp(prefix="phone-checks-")
        self.build = self.model = ""
        self.verified = False   # the phone is the right one; before that nothing is changed on it, not even back
        self.stop = None        # why the run ends after the row that has just been written
        self.fresh = True       # the process is new: the model still has to load
        self.last_work = self.clock()
        self.row_end = None
        self.battery = (None, None)
        self.charge = {"at": None, "level": None, "slow": False, "work": 0.0}
        self.state_file = self.out / "state.json"
        self.originals = json.loads(self.state_file.read_text()) if self.state_file.exists() else {}
        self.applied = {}
        self.row_log, self.turns, self.chats, self.t0 = "", [], [], 0

    # -- waiting, heat, battery --

    def sleep(self, seconds):
        while seconds > 0:
            self.lock.refresh()
            self._sleep(min(seconds, 30))
            seconds -= 30

    def pause(self, seconds):
        """A wait that does not count against the row's time."""
        start = self.clock()
        self.sleep(seconds)
        if self.row_end is not None:
            self.row_end += self.clock() - start

    def in_time(self):
        if self.row_end is not None and self.clock() > self.row_end:
            raise RowEnd(NOT_VALID, f"the row took more than {self.row_limit // 60} minutes")

    def read_battery(self):
        text = self.phone.sh("dumpsys", "battery")
        # The indented lines only: log lines in the same dump hold old values.
        got = {k.lower(): v for k, v in re.findall(r"^\s+([A-Za-z ]+): (-?\w+)\s*$", text, re.M)[::-1]}
        try:
            level, temp = int(got["level"]), int(got["temperature"]) / 10
        except (KeyError, ValueError):
            raise PhoneLost("the battery can't be read") from None
        self.battery = (temp, level)
        powered = any(got.get(k) == "true" for k in ("ac powered", "usb powered", "wireless powered"))
        c = self.charge
        if c["at"] is None or self.clock() - c["at"] >= 15 * 60:
            held_at_80 = got.get("status") == "3" and level >= 75
            if c["level"] is not None and level < c["level"] and powered and not held_at_80:
                c["slow"] = True
            c["at"], c["level"] = self.clock(), level
        return temp, level

    def cool_enough(self):
        """Before every turn: stops below 25%, pauses at 44 C until it is below 42.5 C."""
        waited = 0
        while True:
            temp, level = self.read_battery()
            if level < MIN_BATTERY:
                raise StopRun(f"battery {level}%, below {MIN_BATTERY}%")
            if temp < (COOL if waited else HOT):
                break
            if waited >= LONGEST_PAUSE:
                raise StopRun(f"still {temp} C after {LONGEST_PAUSE // 60} minutes")
            if not waited:
                say(f"  heat pause at {temp} C")
            self.pause(60)
            waited += 60
        if self.charge["slow"] and self.charge["work"] > 20 * 60:
            say("  the charger can't keep up: 10 minutes idle")
            self.charge["work"] = 0.0
            self.pause(10 * 60)

    # -- focus, taps, screen --

    def in_front(self):
        m = re.search(r"mCurrentFocus=.*", self.phone.sh("dumpsys", "window"))
        return bool(m) and ACTIVITY in m.group(0)

    def start_intent(self, *extras):
        """Starts Jandal's own activity. The token marks it as the test harness (debug builds only)."""
        self.phone.sh("run-as", PACKAGE, "sh", "-c",
                      shlex.quote(f"mkdir -p files && printf %s {TOKEN} > files/adb_harness_token"))
        self.phone.sh("am", "start", "-n", ACTIVITY, "--activity-clear-top", "--activity-single-top",
                      "--es", "adb_harness_token", TOKEN, *extras)

    def front(self):
        """Brings Jandal to the front without a tap in another app or dialog: wake, HOME, start."""
        for _ in range(3):
            if self.in_front():
                return
            self.phone.sh("input", "keyevent", "KEYCODE_WAKEUP")
            self.phone.sh("wm", "dismiss-keyguard")
            self.phone.sh("input", "keyevent", "KEYCODE_HOME")
            if not self.phone.sh("pidof", PACKAGE).strip():
                self.fresh = True
                self.last_work = self.clock()
            self.start_intent()
            self.sleep(3)
        raise StopRun("Jandal does not come to the front; nothing was tapped")

    def input(self, *args):
        """Every tap, key and typed text goes through here, and only into Jandal."""
        if not self.in_front():
            raise RowEnd(NOT_VALID, "another app or dialog came in front of Jandal; nothing was tapped in it")
        self.phone.sh("input", *args)

    def tap(self, center):
        self.input("tap", str(center[0]), str(center[1]))

    def nodes(self):
        """A fresh screen, or [] when the dump failed. The old file goes first, so an old screen is never read."""
        self.phone.sh("rm", "-f", "/sdcard/jandal_ui.xml")
        self.phone.sh("uiautomator", "dump", "/sdcard/jandal_ui.xml")
        return driver.ui_nodes(self.phone.sh("cat", "/sdcard/jandal_ui.xml"))

    def button(self, nodes, desc):
        return next((n["center"] for n in nodes if n["desc"] == desc and n["center"]), None)

    def wait_composer(self, seconds):
        end = self.clock() + seconds
        while self.clock() < end:
            field = composer(self.nodes())
            if field:
                return field
            self.sleep(2)
        raise RowEnd(NOT_VALID, "no text field of a chat on the screen")

    def quiet(self):
        """Waits until Jandal may be stopped: 75 s after the last answer and after "Engine ready". A stop within a minute
        of that line makes the next starts run without exact numbers (#3144)."""
        while True:
            before = self.log.since, self.log.seen
            try:
                self.pull_log()
            except RowEnd:  # it crashed: nothing to wait for. The next look at the log reads the crash again and fails the row
                self.log.since, self.log.seen = before
                return
            left = QUIET_BEFORE_STOP - (self.clock() - self.last_work)
            if left <= 0:
                return
            self.pause(left)

    def restart(self):
        self.quiet()
        self.phone.sh("am", "force-stop", PACKAGE)
        self.sleep(2)
        self.fresh = True
        self.front()

    # -- log and database --

    def pull_log(self):
        new = self.log.pull()
        self.row_log += new
        found = MODEL_FILE.search(new)
        if found:
            self.model = found.group(1)
        if driver.ENGINE_READY in new:
            self.fresh = False
            self.last_work = self.clock()
        if CRASH.search(new):
            self.fresh = True
            raise RowEnd(FAIL, "Jandal crashed (see log.txt)")
        return new

    def phone_ms(self):
        return int(self.phone.sh("date", "+%s%3N").strip())

    def pull_db(self):
        """Opens a fresh copy of Jandal's database. Copied while the app writes, it can be torn: then again."""
        path = Path(self.tmp, "kernel_db")

        def cat(name):
            data = self.phone.adb("exec-out", "run-as", PACKAGE, "cat", f"databases/{name}", timeout=120, binary=True)
            return b"" if data.startswith(b"cat: ") else data

        for _ in range(5):
            if self.db:
                self.db.close()
                self.db = None
            for old in Path(self.tmp).glob("kernel_db*"):
                old.unlink()
            wal, main = cat("kernel_db-wal"), cat("kernel_db")
            if main and cat("kernel_db-wal") == wal:
                path.write_bytes(main)
                if wal:
                    Path(self.tmp, "kernel_db-wal").write_bytes(wal)
                try:
                    self.db = sqlite3.connect(path)
                    self.db.execute("select count(*) from messages").fetchone()
                    return self.db
                except sqlite3.DatabaseError:
                    pass
            self._sleep(1)
        raise RowEnd(NOT_VALID, "the database could not be copied")

    # -- one turn --

    def read_turn(self, text, since, where, conv, log):
        """The finished turn, or None while it is still running."""
        db = self.pull_db()
        user = db.execute("select id, conversationId, timestamp from messages where role = 'user' and timestamp >= ? and "
                          "lower(trim(content)) = lower(?) order by timestamp desc limit 1", (since, text.strip())).fetchone()
        if where == "actions" and not user:
            row = db.execute("select skillName, resultText, timestamp from quick_actions where timestamp >= ? order by timestamp desc limit 1",
                             (since,)).fetchone()
            if row and not HANDED_TO_CHAT.search(row[0] or ""):
                # "Note that X. When is Y?": the note is saved first, then a chat takes the words and answers (#2990).
                if TWO_SENTENCES.search(text) and self.phone_ms() - row[2] < CHAT_OPENS_IN * 1000:
                    return None
                return Turn(text, row[1])
            if not row and SLOT_OPEN.search(log):
                return Turn(text, " ".join(n["text"] for n in self.nodes() if n["text"]), slot=True)
        if not user:
            return None
        if conv and user[1] != conv:
            raise RowEnd(NOT_VALID, "the message went into another chat")
        if db.execute("select 1 from conversations where id = ? and pendingReplyUserMsgId = ?", (user[1], user[0])).fetchone():
            return None
        replies = db.execute("select content from messages where conversationId = ? and role = 'assistant' and timestamp >= ? "
                             "order by timestamp", (user[1], user[2])).fetchall()
        return Turn(text, "\n".join(r[0] for r in replies), conv=user[1])

    def wait_turn(self, text, since, where, conv, log):
        """Waits for the end of the turn. The log says when to look, the database decides."""
        start = checked = self.clock()
        over = False
        while True:
            log += self.pull_log()
            first_sign = not over and bool(TURN_OVER.search(log))
            over = over or first_sign
            wait = 4 if over or not GENERATING.search(log) else 30
            if first_sign or self.clock() - checked >= wait:
                turn = self.read_turn(text, since, where, conv, log)
                checked = self.clock()
                if turn:
                    turn.log = log
                    self.last_work = self.clock()
                    self.charge["work"] += self.clock() - start
                    return turn
            if self.clock() - start > self.turn_limit:
                self.last_work = self.clock()
                sent = "" if ACCEPTED.search(log) or where == "actions" else "; the log never showed the message"
                raise RowEnd(NOT_VALID, f"no end of the turn in {self.turn_limit} s{sent}: {text!r}")
            self.in_time()
            self.sleep(2)

    def type_text(self, text):
        """Types into the open chat and reads it back. Nothing is sent here."""
        field = self.wait_composer(60)
        wanted = " ".join(text.split())
        self.tap(field["center"])
        self.sleep(1)
        if field["text"]:  # a draft: select all, delete
            self.input("keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A")
            self.input("keyevent", "KEYCODE_DEL")
        self.input("text", shlex.quote(text.replace(" ", "%s")))
        got = None
        for _ in range(3):
            self.sleep(1)
            nodes = self.nodes()
            field = composer(nodes)
            got = field["text"] if field else None
            if got is not None and got.casefold() == wanted.casefold():  # the keyboard may add a capital
                return
        raise RowEnd(NOT_VALID, f"the text field holds {got!r}, not {wanted!r}; not sent")

    def tap_send(self, text):
        """Taps Send; one more tap only when the text is still there and the log shows no new message. Returns (time, log)."""
        since, log = self.phone_ms(), ""
        for attempt in range(2):
            for _ in range(30):  # Send can be off while the chat title is made
                nodes = self.nodes()
                button, field = driver.send_button(nodes), composer(nodes)
                if attempt and field and not field["text"]:
                    return since, log  # taken after all; the database shows whether it arrived
                if button and button["enabled"] and field and field["text"].casefold() == " ".join(text.split()).casefold():
                    break
                self.sleep(2)
            else:
                break
            self.tap(button["center"])
            for _ in range(5):
                self.sleep(2)
                log += self.pull_log()
                if ACCEPTED.search(log):
                    return since, log
        raise RowEnd(NOT_VALID, f"Jandal did not take the message: {text!r}")

    def send(self, text, where="chat", previous=None):
        """Sends one message and returns the finished turn. [previous] is the turn before it in the same chat."""
        check_text(text)
        if previous and OFFERS_CALL.search(previous.reply):
            raise RowEnd(NOT_VALID, "Jandal's last reply speaks of a call; nothing more was sent")
        if not (previous and "?" in previous.reply):  # Jandal drops an open question after 2 minutes: no pause before the answer
            self.cool_enough()
        self.in_time()
        self.pull_log()
        conv = previous.conv if previous else None
        if where == "actions" and not conv:
            if not (previous and previous.slot):  # an open question is a sheet over the screen; leave it there
                self.front()
            since = self.phone_ms()
            self.start_intent("--es", "slot_reply_input" if previous and previous.slot else "quick_action_input", shlex.quote(text))
            log = ""
        elif not text.isascii():  # adb can't type it; the intent opens its own new chat
            self.front()
            since = self.phone_ms()
            self.start_intent("--es", "chat_input", shlex.quote(text))
            log = ""
        else:
            self.type_text(text)
            since, log = self.tap_send(text)
        turn = self.wait_turn(text, since, where, conv, log)
        if not turn.reply.strip():
            self.sleep(3)
            turn = self.read_turn(text, since, where, conv, turn.log) or turn
        self.turns.append(turn)
        say(f"    > {text}\n    < {' '.join(turn.reply.split())[:160]}")
        return turn

    # -- one row --

    def open_new_chat(self):
        self.front()
        for _ in range(4):
            center = self.button(self.nodes(), "New conversation")
            if center:
                self.tap(center)
                self.sleep(3)
                self.wait_composer(30)
                break
            self.input("keyevent", "KEYCODE_BACK")
            self.sleep(2)
            self.front()
        else:
            raise RowEnd(NOT_VALID, "no New conversation button")
        if self.fresh:
            start = self.clock()
            while self.fresh:
                self.pull_log()
                if self.clock() - start > MODEL_LOAD:
                    raise RowEnd(NOT_VALID, f"the model did not load in {MODEL_LOAD} s")
                self.sleep(3)

    def leave_chat(self, conv, wait_summary):
        """Back to the chat list. A summary is only made below SEVERE heat, so with wait_summary it waits for that."""
        waited = 0
        while wait_summary and int((re.search(r"Thermal Status:\s*(\d)", self.phone.sh("dumpsys", "thermalservice")) or [0, 0])[1]) >= 3:
            if waited >= 20 * 60:
                raise RowEnd(NOT_VALID, "too hot for a chat summary for 20 minutes")
            self.pause(60)
            waited += 60
        self.pull_log()
        center = self.button(self.nodes(), "Back")
        if not center:
            raise RowEnd(NOT_VALID, "no Back button in the chat")
        self.tap(center)
        self.sleep(2)
        if not wait_summary:
            return
        start = self.clock()
        while self.clock() - start < SUMMARY_LIMIT:
            for line in self.pull_log().splitlines():
                if conv in line and re.search(r"Episodic distillation|Summary skipped", line):
                    if "distillation complete" in line:
                        self.last_work = self.clock()
                        return
                    if not SUMMARY_GOING_ON.search(line):
                        raise RowEnd(NOT_VALID, "no chat summary: " + line.split(": ", 1)[-1].replace(conv, "this chat"))
            self.in_time()
            self.sleep(5)
        raise RowEnd(NOT_VALID, f"no chat summary in {SUMMARY_LIMIT // 60} minutes")

    def params(self):
        return {"t0": self.t0, **{f"chat{i}": c or "" for i, c in enumerate(self.chats, 1)}}

    def query(self, sql):
        sql = self.spec["queries"][sql[1:]] if sql.startswith("@") else sql
        return [tuple(r) for r in self.db.execute(sql, self.params())]

    def problem(self, e, reply, log):
        """What is wrong with one expectation, or None."""
        for kind, text in (("reply", reply), ("log", log)):
            if kind in e and not re.search(e[kind], text, re.I | re.S):
                return f"{kind} lacks /{e[kind]}/"
            if kind + "_not" in e and re.search(e[kind + "_not"], text, re.I | (re.S if kind == "reply" else 0)):
                return f"{kind} has /{e[kind + '_not']}/"
        if "db" in e:
            rows = self.query(e["db"])
            joined = "\n".join(" | ".join(str(v) for v in r) for r in rows)
            if "rows" in e and len(rows) != e["rows"]:
                return f"database: {len(rows)} rows, not {e['rows']}, for {e['db']}"
            if len(rows) < e.get("min_rows", 0):
                return f"database: {len(rows)} rows, fewer than {e['min_rows']}, for {e['db']}"
            if "match" in e and not re.search(e["match"], joined, re.I):
                return f"database lacks /{e['match']}/ for {e['db']}"
            if "not_match" in e and re.search(e["not_match"], joined, re.I):
                return f"database has /{e['not_match']}/ for {e['db']}"
        return None

    def expect(self, items, reply, log):
        """Ends the row on the first miss. A database miss is looked at three times: some writes come just after the turn."""
        for e in items:
            wrong = self.problem(e, reply, log)
            for _ in range(2 if "db" in e else 0):
                if not wrong:
                    break
                self.sleep(4)
                self.pull_db()
                wrong = self.problem(e, reply, log)
            if wrong:
                why = f"{e['why']}: {wrong}" if "why" in e else wrong
                raise RowEnd(NOT_VALID if e.get("setup") else FAIL, ("set-up not reached, " if e.get("setup") else "") + why)

    def try_row(self, row):
        """One try. Returns only on PASS; every other end is a RowEnd."""
        for chat in row["chats"]:
            where, turn = chat.get("where", "chat"), None
            messages = [message(m) for m in chat["messages"]]
            if where == "chat" and messages[0]["text"].isascii():
                self.open_new_chat()
            self.chats.append(None)
            for m in messages:
                if "if_reply" in m and not re.search(m["if_reply"], turn.reply if turn else "", re.I):
                    raise RowEnd(NOT_RUN, f"the reply before {m['text']!r} did not lead to it")
                first = turn is None
                turn = self.send(m["text"], where, turn)
                self.chats[-1] = turn.conv
                if first and turn.conv and self.db.execute(
                        "select 1 from messages where conversationId = ? and timestamp < ?", (turn.conv, self.t0)).fetchone():
                    raise RowEnd(NOT_VALID, "the message went into an old chat")
                if not turn.reply.strip():
                    raise RowEnd(FAIL, f"blank answer to {m['text']!r}")
                self.expect(m.get("expect", []), turn.reply, turn.log)
            if chat.get("leave") or chat.get("wait_summary"):
                self.leave_chat(turn.conv or "", chat.get("wait_summary", False))
        self.pull_log()
        self.pull_db()
        self.expect(row.get("expect", []), self.turns[-1].reply, self.row_log)

    def run_try(self, row, number):
        """One try with its set-up, clean-up and evidence. Returns (verdict, why, folder)."""
        row = fill(row, row, number - 1)
        folder = self.out / "rows" / f"{row['id']}-{number}"
        folder.mkdir(parents=True)  # made first, so a killed try also uses up its number and its values
        self.row_end = self.clock() + self.row_limit
        self.row_log, self.turns, self.chats = "", [], []
        verdict, why = PASS, ""
        try:
            self.apply_needs(row.get("needs", {}))
            self.t0 = self.phone_ms()
            self.try_row(row)
        except RowEnd as end:
            verdict, why = end.verdict, end.why
        except sqlite3.Error as err:
            verdict, why = NOT_VALID, f"database query: {err}"
        except PhoneLost as err:
            verdict, why = NOT_VALID, f"phone: {err}"
            self.reconnect()
        self.row_end = None
        self.keep(folder, row, verdict, why)
        asked = None
        for text in row.get("after", []):
            try:
                turn = self.send(text, "actions", asked)
                # Quick Actions opens a new chat for each text, and a new chat ends the question. The "yes" goes into the chat that asked.
                asked = turn if "?" in turn.reply else None
            except RowEnd as end:
                why += f"; clean-up {text!r} failed: {end.why}"
            except (StopRun, PhoneLost, KeyboardInterrupt) as err:  # the verdict of this try is already known
                self.stop = err
                why += f"; clean-up {text!r} not done: {err or 'stopped by hand'}"
                break
        return verdict, why.lstrip("; "), folder

    def keep(self, folder, row, verdict, why):
        """The transcript, the log and the database of a try, also of a PASS: a later look can then prove it wrong."""
        lines = [f"{verdict} {why}".strip()] + [f"> {t.text}\n< {t.reply}" for t in self.turns]
        (folder / "replies.txt").write_text("\n".join(lines) + "\n", encoding="utf8")
        (folder / "log.txt").write_text(self.row_log, encoding="utf8")
        if self.db:
            found = {}
            asked = [e["db"] for part in [row] + [message(m) for c in row["chats"] for m in c["messages"]]
                     for e in part.get("expect", []) if "db" in e]
            for sql in dict.fromkeys(["select * from messages where timestamp >= :t0 order by timestamp",
                                      "select * from core_memories where createdAt >= :t0"] + asked):
                try:
                    found[sql] = self.query(sql)
                except sqlite3.Error as err:
                    found[sql] = str(err)
            (folder / "database.json").write_text(json.dumps(found, indent=1, ensure_ascii=False), encoding="utf8")
            with sqlite3.connect(folder / "kernel_db") as copy:
                self.db.backup(copy)
            copy.close()

    def next_number(self, row):
        """One more than the highest try on disk. A try never overwrites the evidence of an earlier one."""
        names = [p.name.rpartition("-") for p in (self.out / "rows").glob("*")]
        return 1 + max([int(n) for name, _, n in names if name == row["id"] and n.isdigit()], default=0)

    def run_row(self, row):
        """A row with its repeats: one after a FAIL and one after a NOT VALID. Returns a results.csv row.
        A FAIL stays: a PASS after it makes the row UNSTEADY, any other end, also of the run, leaves it at FAIL."""
        started, start, tries, whys, folders = time.strftime("%F %T"), self.clock(), [], [], []
        while True:
            try:
                verdict, why, folder = self.run_try(row, self.next_number(row))
                whys += [why] if why else []
                tries.append(verdict)
                folders.append(str(folder.relative_to(self.out)))
                if self.stop or verdict not in (FAIL, NOT_VALID) or tries.count(verdict) > 1:
                    break
                say(f"  {verdict}: {why}; once more")
                if verdict == NOT_VALID:
                    self.restart()
            except (StopRun, PhoneLost, KeyboardInterrupt) as err:
                self.stop = err
                break
        if FAIL in tries:
            verdict = UNSTEADY if tries[-1] == PASS else FAIL
        elif self.stop and tries[-1:] != [PASS]:  # not finished: the next run does it
            raise self.stop
        return {"id": row["id"], "prs": " ".join(str(p) for p in row["prs"]), "phone": self.name, "build": self.build,
                "verdict": verdict, "tries": " > ".join(tries), "why": " // ".join(whys), "started": started,
                "seconds": round(self.clock() - start), "temp_c": self.battery[0], "battery": self.battery[1],
                "folder": " ".join(folders)}

    # -- settings --

    def current(self, key):
        if key.startswith("android.permission."):
            m = re.search(re.escape(key) + r": granted=(true|false)", self.phone.sh("dumpsys", "package", PACKAGE))
            return m.group(1) == "true" if m else False
        return self.phone.sh("settings", "get", *key.split("/")).strip()

    def put(self, key, value):
        if key.startswith("android.permission."):
            if not value:  # a revoke kills the app
                self.quiet()
                self.fresh = True
            self.phone.sh("pm", "grant" if value else "revoke", PACKAGE, key)
        elif value == "null":
            self.phone.sh("settings", "delete", *key.split("/"))
        else:
            self.phone.sh("settings", "put", *key.split("/"), shlex.quote(value))

    def apply_needs(self, needs):
        """Sets what the file and this row need. What an earlier row needed goes back first."""
        wanted = {}
        for part in (self.spec["needs"], needs):
            wanted.update({k: str(v) for k, v in part.get("settings", {}).items()})
            wanted.update(part.get("permissions", {}))
        for key in [k for k in self.applied if k not in wanted]:
            self.put(key, self.originals[key])
            del self.applied[key]
        for key, value in wanted.items():
            if self.applied.get(key) == value:
                continue
            now = self.current(key)
            if key not in self.originals:  # written down before the change, so a killed run can still put it back
                self.originals[key] = now
                self.state_file.write_text(json.dumps(self.originals, indent=1))
            if now != value:
                self.put(key, value)
                if self.current(key) != value:
                    raise RowEnd(NOT_VALID, f"{key} could not be set to {value}")
            self.applied[key] = value

    def restore(self):
        for key, value in list(self.originals.items()):
            if self.current(key) != value:
                self.put(key, value)
            del self.originals[key]
        self.applied = {}
        self.state_file.write_text("{}")

    def begin(self, wanted_build):
        """The right phone, the right build, awake, no reboot, nothing changed yet but the stay-awake setting."""
        hardware = self.phone.sh("getprop", "ro.product.model").strip()
        if hardware != PHONES[self.name]["hardware"]:
            raise StopRun(f"{self.phone.serial} is a {hardware or 'phone that does not answer'}, not the {self.name}")
        self.verified = True
        build = driver.read_app_version(self.phone.sh("dumpsys", "package", PACKAGE))["version_code"] or "none"
        if wanted_build and build != wanted_build:
            raise StopRun(f"build {build} is on the phone, not {wanted_build}")
        self.build = build  # only now: a run refused for its phone or build leaves the earlier verdicts alone
        self.cool_enough()
        if self.name == "s23u":  # never set back to 0 on this phone
            self.phone.sh("svc", "power", "stayon", "true")
        else:
            self.originals.setdefault("global/stay_on_while_plugged_in", self.current("global/stay_on_while_plugged_in"))
            self.state_file.write_text(json.dumps(self.originals, indent=1))
            self.phone.sh("svc", "power", "stayon", "usb")
        self.fresh = not self.phone.sh("pidof", PACKAGE).strip()
        self.log.pull()

    def reconnect(self):
        for _ in range(10):
            try:
                if ":" in self.phone.serial:
                    subprocess.run(["adb", "connect", self.phone.serial], capture_output=True, timeout=20, check=False)
                if self.phone.adb("get-state").strip() == "device":
                    return
            except (PhoneLost, subprocess.TimeoutExpired):
                pass
            self.sleep(30)
        raise StopRun("the phone does not answer over adb")

    def close(self):
        if self.db:
            self.db.close()
        shutil.rmtree(self.tmp, ignore_errors=True)


# ---- Results ----

def read_results(out):
    path = Path(out, "results.csv")
    if not path.exists():
        return {}
    with open(path, encoding="utf8", newline="") as fh:
        return {r["id"]: r for r in csv.DictReader(fh)}


def write_results(out, results, spec, name, model=""):
    """results.csv and one short report for each PR, written after every row."""
    out = Path(out)
    tmp = out / "results.csv.tmp"
    with open(tmp, "w", encoding="utf8", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=FIELDS)
        w.writeheader()
        w.writerows(results.values())
    tmp.replace(out / "results.csv")
    by_pr = {}
    for row in spec["checks"]:
        for pr in row["prs"]:
            by_pr.setdefault(pr, []).append(row)
    for pr, rows in by_pr.items():
        done = [results[r["id"]] for r in rows if r["id"] in results]
        if not done:
            continue
        counts = ", ".join(f"{sum(r['verdict'] == v for r in done)} {v}" for v in (PASS, FAIL, UNSTEADY, NOT_VALID, NOT_RUN))
        lines = [f"# Phone checks for #{pr}", "",
                 f"{name.upper()}, {PHONES[name]['model']}{f' ({model})' if model else ''}, "
                 f"build {', '.join(sorted({r['build'] for r in done}))}. {counts}.", "",
                 "| Row | Verdict | Tries | Why | Evidence |", "|---|---|---|---|---|"]
        for r in done:
            why = re.sub(r"\s+", " ", r["why"]).replace("|", "\\|")
            lines.append(f"| {r['id']} | {r['verdict']} | {r['tries']} | {why} | {r['folder']} |")
        todo = [r["id"] for r in rows if r["id"] not in results and is_for(r, name)]
        other = [r["id"] for r in rows if not is_for(r, name)]
        lines += [""] + ([f"Not reached yet: {', '.join(todo)}."] if todo else []) + \
                 ([f"Not for this phone: {', '.join(other)}."] if other else [])
        lines += ["Read every row that has a reason. UNSTEADY is a FAIL and then a PASS." if any(r["why"] for r in done) else ""]
        folder = out / f"pr-{pr}"
        folder.mkdir(exist_ok=True)
        (folder / "REPORT.md").write_text("\n".join(lines).rstrip() + "\n", encoding="utf8")


def say(text):
    print(time.strftime("%H:%M:%S"), text, flush=True)


def run(runner, rows, results, wanted_build=None, again=()):
    """Runs the rows of [again] and those without a verdict for the installed build, writes after each one and puts the settings back, but only on the right phone and
    while its lock is ours. Returns the reason for an early stop, or ""."""
    stopped, left = "", list(rows)
    try:
        runner.begin(wanted_build)
        old = {i: r for i, r in results.items() if r["verdict"] != NOT_RUN and r["build"] == runner.build}
        left = [r for r in left if r["id"] in again or r["id"] not in old]
        while left:
            row = left[0]
            say(f"{row['id']}  #{' #'.join(str(p) for p in row['prs'])}")
            results[row["id"]] = result = runner.run_row(row)
            left.pop(0)
            say(f"  {result['verdict']} {result['why']}")
            write_results(runner.out, results, runner.spec, runner.name, runner.model)
            if runner.stop:
                raise runner.stop
    except (StopRun, PhoneLost, RowEnd) as err:
        stopped = str(err)
    except KeyboardInterrupt:
        stopped = "stopped by hand"
    finally:
        try:
            if runner.verified and runner.lock.holder() == runner.lock.owner:
                runner.restore()
            elif runner.originals:
                raise StopRun("wrong phone, or its lock is not ours")
        except (StopRun, PhoneLost, KeyboardInterrupt) as err:
            stopped += f"; SETTINGS NOT PUT BACK ({err or 'stopped'}): run the same command again, they are in {runner.state_file}"
        runner.close()
    for row in left:
        earlier = results.get(row["id"], {"verdict": NOT_RUN})
        if earlier["verdict"] != NOT_RUN and runner.build in ("", earlier["build"]):
            continue  # a repeat that was not reached: the earlier verdict stays, but not that of another build
        results[row["id"]] = {**dict.fromkeys(FIELDS, ""), "id": row["id"], "prs": " ".join(str(p) for p in row["prs"]),
                              "phone": runner.name, "build": runner.build, "verdict": NOT_RUN, "why": stopped}
    write_results(runner.out, results, runner.spec, runner.name, runner.model)
    return stopped


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("checks")
    ap.add_argument("--list", action="store_true")
    ap.add_argument("--phone", choices=PHONES)
    ap.add_argument("--serial", help="another address of the same phone, for example the USB serial of the S23U")
    ap.add_argument("--owner", help="your agent id, for the phone lock")
    ap.add_argument("--keep-lock", action="store_true", help="leave the lock in place at the end")
    ap.add_argument("--only", default="")
    ap.add_argument("--again", default="")
    ap.add_argument("--build", help="versionCode that must be installed")
    ap.add_argument("--out")
    ap.add_argument("--turn-limit", type=int, default=180)
    ap.add_argument("--row-limit", type=int, default=1500, help="seconds for one try, without pauses")
    a = ap.parse_args(argv)
    try:
        spec = load_checks(a.checks)
    except SpecError as err:
        sys.exit(f"check file: {err}")
    again = set(filter(None, a.again.split(",")))
    only = set(filter(None, a.only.split(","))) | again
    unknown = only - {r["id"] for r in spec["checks"]}
    if unknown:
        sys.exit(f"no such row: {', '.join(sorted(unknown))}")
    rows = [r for r in spec["checks"] if (not only or r["id"] in only) and (not a.phone or is_for(r, a.phone))]
    if a.list:
        for r in rows:
            print(f"{r['id']:8} #{' #'.join(str(p) for p in r['prs']):12} {'/'.join(p for p in PHONES if is_for(r, p)):9} "
                  f"{sum(len(c['messages']) for c in r['chats'])} messages  {r.get('about', '')}")
        return 0
    if not a.phone or not a.owner:
        sys.exit("--phone and --owner are needed")
    out = Path(a.out or f"~/jandal-phone-checks/{Path(a.checks).stem}-{a.phone}").expanduser().resolve()
    if out.is_relative_to(HERE.parents[1]):
        sys.exit("--out must be outside the repository: replies and logs never go into git")
    out.mkdir(parents=True, exist_ok=True)
    results = read_results(out)

    def stop(*_):
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, stop)
    try:
        lock = Lock(a.phone, a.owner)
    except StopRun as err:
        sys.exit(str(err))
    try:
        runner = Runner(Phone(a.serial or PHONES[a.phone]["serial"]), a.phone, spec, out, lock, a.turn_limit, a.row_limit)
        stopped = run(runner, rows, results, a.build, again)
    finally:
        if not a.keep_lock:
            lock.release()
    look = [r["id"] for r in results.values() if r["why"]]
    say(f"{'STOPPED: ' + stopped if stopped else 'done'}. {out}/results.csv. To read: {', '.join(look) or 'nothing'}")
    return 1 if stopped else 0


if __name__ == "__main__":
    sys.exit(main())
