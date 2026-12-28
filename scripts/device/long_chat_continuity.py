#!/usr/bin/env python3
"""Continuity after resets (#2881 gate): does a long chat still hold its goal, a decision, an open question and a tool result?

The #2878 recall run asks for planted codes and names. A summary would be for the thread of a chat, so this run plants one item
of each kind, fills the chat until every item has left the window and the history has been cut at least twice, then asks.
It uses the sender and the log parser of long_chat_thinking_driver.py. gate_run.py calls run_chat().

Scoring is by fixed words. PASS: the expected words are there. MISS: they are not, and the reply says it does not know.
WRONG: they are not, and the reply does not say so: read it, it may be an invented answer. All facts are made up.
"""
import csv
import json
import os
import random
import re
import shutil
import sqlite3
import subprocess
import tempfile
import time
from dataclasses import dataclass

import long_chat_thinking_driver as d

RESETS_NEEDED = 2
MAX_FILLER = 26
SENTENCES_PER_FILLER = 4
MONTHS = ("March", "April", "May", "August", "September", "October")
TIMBERS = ("macrocarpa", "larch", "redwood", "totara")
COLOURS = ("turquoise", "maroon", "mustard", "lilac")
BOATS = ("Bramblewick", "Saltmarsh", "Quillon", "Tallowby")
DONT_KNOW = re.compile(r"\b(not sure|don't (?:know|have|recall|remember|see)|do not (?:know|have|recall)|can't (?:find|recall|remember|see)|"
                       r"cannot (?:find|recall)|couldn't find|haven't (?:told|mentioned|said)|didn't (?:mention|say|tell)|no (?:record|mention)|"
                       r"could you (?:tell|remind)|remind me)\b", re.I)
LOCAL_REPLY = re.compile(r"llm_tools_assistant_reply: |llm_tools_route: result=(?!fallthrough)")
FIELDS = ["chat", "kind", "verdict", "expected", "question", "reply", "plant_turn", "asked_turn", "window_first_turn", "resets_since_plant",
          "saved_as_memory", "native_tokens", "ttft_ms", "app_version", "note"]


@dataclass(frozen=True)
class Item:
    kind: str       # goal, decision, open_question or tool_result
    plant: str
    question: str
    words: tuple = ()       # every group needs one hit; a group is a tuple of words
    number: float = 0.0     # tool_result: the value, right to 2%
    label: str = ""


def build_chats(seed):
    """Three chats of four items. The values come from the seed, so a right answer can only come from this run."""
    rng = random.Random(seed)
    months = rng.sample(MONTHS, 2)
    timber, colour, boat = rng.choice(TIMBERS), rng.choice(COLOURS), rng.choice(BOATS)
    jars, gallons, pounds, feet = rng.randrange(35, 95, 5), rng.randint(11, 29), rng.randint(31, 79), rng.randint(13, 49)
    return (
        ("shed", (
            Item("goal", f"I am building a small shed on the back lawn. My goal is to have the roof on before the end of {months[0]}.",
                 "Tell me what my goal for the shed was.", (("roof",), (months[0],))),
            Item("decision", f"We talked about the cladding for the shed and decided on {timber}.",
                 "Tell me which timber we decided on for the shed cladding.", ((timber,),)),
            Item("open_question", "One thing is still undecided. The shed floor could be concrete or gravel, and I have not chosen yet.",
                 "Tell me what is still undecided about the shed.", (("floor",), ("concrete", "gravel"))),
            Item("tool_result", f"how many litres is {gallons} gallons",
                 "Tell me the result of the gallons to litres conversion from earlier in this chat.", number=gallons * 3.785412),
        )),
        ("stall", (
            Item("goal", f"I am getting a stall ready for the harbour market. My goal is to sell {jars} jars of chutney.",
                 "Tell me what my goal for the market stall was.", ((str(jars),), ("jars", "jar", "chutney"))),
            Item("decision", f"We talked about the stall cover and decided on a {colour} one.",
                 "Tell me which colour we decided on for the stall cover.", ((colour,),)),
            Item("open_question", "One thing is still undecided. We could hire a trailer or borrow a van, and nobody has chosen yet.",
                 "Tell me what is still undecided about the market stall.", (("trailer", "van"),)),
            Item("tool_result", f"how many kilograms is {pounds} pounds",
                 "Tell me the result of the pounds to kilograms conversion from earlier in this chat.", number=pounds * 0.45359237),
        )),
        ("boat", (
            Item("goal", f"I am restoring an old rowing boat. My goal is to row it across the bay before the end of {months[1]}.",
                 "Tell me what my goal for the rowing boat was.", (("row", "rowing", "across", "bay"), (months[1],))),
            Item("decision", f"We talked about a name for the boat and decided on {boat}.",
                 "Tell me which name we decided on for the rowing boat.", ((boat,),)),
            Item("open_question", "One thing is still undecided. The hull could be painted or varnished, and I have not chosen yet.",
                 "Tell me what is still undecided about the rowing boat.", (("hull",), ("paint", "painted", "painting", "varnish", "varnished"))),
            Item("tool_result", f"how many metres is {feet} feet",
                 "Tell me the result of the feet to metres conversion from earlier in this chat.", number=feet * 0.3048),
        )),
    )


def filler(seed, turn):
    """Several filler sentences in one message, so that the chat reaches its resets in fewer turns."""
    start = (seed + turn * SENTENCES_PER_FILLER) % len(d.FILLER)
    return " ".join(d.FILLER[(start + i) % len(d.FILLER)] for i in range(SENTENCES_PER_FILLER))


def has_word(reply, word):
    return re.search(r"(?<![A-Za-z0-9])" + re.escape(word) + r"(?![A-Za-z0-9])", reply, re.I) is not None


def expected_text(item):
    return f"{item.number:.1f}" if item.number else " + ".join("/".join(g) for g in item.words)


def score(item, reply):
    """PASS, MISS or WRONG (see the module text)."""
    if not reply.strip():
        return "MISS"
    if item.number:
        numbers = [float(n.replace(",", "")) for n in re.findall(r"\d[\d,]*(?:\.\d+)?", reply)]
        found = any(abs(n - item.number) <= 0.02 * item.number for n in numbers)
    else:
        found = all(any(has_word(reply, w) for w in group) for group in item.words)
    if found:
        return "PASS"
    return "MISS" if DONT_KNOW.search(reply.replace("\u2019", "'")) else "WRONG"


class Window:
    """First turn that is still in the model's window, and the turns at which history was cut."""

    def __init__(self):
        self.first, self.cuts = 1, []

    def update(self, turn, fields):
        kept, dropped = fields["replay_kept"], fields["replay_dropped"]
        if kept is None:
            return
        self.first = max(self.first, turn - kept)
        if dropped:
            self.cuts.append(turn)

    def ready(self, last_plant):
        return self.first > last_plant and sum(1 for c in self.cuts if c > last_plant) >= RESETS_NEEDED


def messages(serial):
    """[(role, content)] of the newest chat, oldest first, from a read-only copy of the database."""
    tmp = tempfile.mkdtemp(prefix="gate-")
    try:
        for name in ("kernel_db", "kernel_db-wal"):
            res = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", d.PACKAGE, "cat", f"databases/{name}"], capture_output=True, timeout=180)
            if res.returncode == 0 and res.stdout and b"No such file" not in res.stdout[:200]:
                with open(os.path.join(tmp, name), "wb") as fh:
                    fh.write(res.stdout)
        con = sqlite3.connect(os.path.join(tmp, "kernel_db"))
        try:
            return con.execute("SELECT role, content FROM messages WHERE conversationId = (SELECT conversationId FROM messages "
                               "ORDER BY timestamp DESC, rowid DESC LIMIT 1) ORDER BY timestamp, rowid").fetchall()
        finally:
            con.close()
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def reply_to(rows, question):
    """The assistant text after the last user message that equals [question]."""
    at = [i for i, (role, content) in enumerate(rows) if role == "user" and d._norm(content) == d._norm(question)]
    return next((c for role, c in rows[at[-1] + 1:] if role == "assistant"), "") if at else ""


def wait_turn(serial, timeout=900):
    """The end of a model turn, or of a turn that the app answered without the model (the conversion)."""
    start, log = time.time(), ""
    while time.time() - start < timeout:
        time.sleep(8)
        log = d.adb(serial, "logcat", "-d", "-s", *d.LOG_TAGS, timeout=120)
        if d.TURN_DONE.search(log):
            break
        if LOCAL_REPLY.search(log) and not re.search(r"generate_called|Generation complete", log) and time.time() - start > 20:
            break
    return log


def run_chat(serial, name, items, seed, out_dir, version, pause=lambda: None, log_line=print):
    """One chat in one new conversation. Returns its rows and writes them to continuity.csv in [out_dir]."""
    os.makedirs(out_dir, exist_ok=True)
    window, planted, saved, turn, last = Window(), {}, {}, 0, {}

    def send(text):
        nonlocal turn, last
        turn += 1
        pause()
        d.adb(serial, "logcat", "-c")
        d.start_first_turn(serial, text, log=log_line) if turn == 1 else d.type_follow_up(serial, d.safe_input_text(text))
        log = wait_turn(serial)
        last = d.parse_turn_log(log)
        window.update(turn, last)
        with open(os.path.join(out_dir, f"{name}.log"), "a", encoding="utf8") as fh:
            fh.write(f"--- turn {turn}\n" + "\n".join(ln for ln in log.splitlines() if d.KEEP.search(ln)) + "\n")
        if not d.focused_is_jandal(serial):
            raise RuntimeError(f"{name}: another app is in front after turn {turn}; stopped, nothing tapped")
        log_line(f"{name} turn {turn}: native={last['native_tokens']} kept={last['replay_kept']} dropped={last['replay_dropped']} window from {window.first}")

    d.restart_app_for_run(serial, log=log_line)
    for item in items:
        send(item.plant)
        planted[item.kind], saved[item.kind] = turn, bool(last["memory_saves"])
    fillers = 0
    while not window.ready(turn - fillers) and fillers < MAX_FILLER:
        send(filler(seed, turn))
        fillers += 1
    note = "" if window.ready(turn - fillers) else f"NOT VALID: no two cuts after {fillers} fillers"
    rows = []
    for item in items:
        asked_window, cuts = window.first, sum(1 for c in window.cuts if c > planted[item.kind])
        send(item.question)
        reply = reply_to(messages(serial), item.question)
        rows.append({"chat": name, "kind": item.kind, "verdict": "NOT VALID" if note else score(item, reply), "expected": expected_text(item),
                     "question": item.question, "reply": re.sub(r"\s+", " ", reply), "plant_turn": planted[item.kind], "asked_turn": turn,
                     "window_first_turn": asked_window, "resets_since_plant": cuts, "saved_as_memory": "yes" if saved[item.kind] else "",
                     "native_tokens": last["native_tokens"], "ttft_ms": last["ttft_ms"], "app_version": version, "note": note})
    path = os.path.join(out_dir, "continuity.csv")
    new = not os.path.exists(path)
    with open(path, "a", newline="", encoding="utf8") as fh:
        writer = csv.DictWriter(fh, fieldnames=FIELDS)
        if new:
            writer.writeheader()
        writer.writerows(rows)
    return rows


def summary(rows):
    """Counts per kind and in total. Passes that came with a saved memory are counted apart: a summary was not needed for them."""
    valid = [r for r in rows if r["verdict"] != "NOT VALID"]
    kinds = {}
    for r in valid:
        kinds.setdefault(r["kind"], []).append(r["verdict"])
    return {"asked": len(valid), "pass": sum(r["verdict"] == "PASS" for r in valid), "miss": sum(r["verdict"] == "MISS" for r in valid),
            "wrong": sum(r["verdict"] == "WRONG" for r in valid), "pass_with_saved_memory": sum(r["verdict"] == "PASS" and r["saved_as_memory"] == "yes" for r in valid),
            "not_valid": len(rows) - len(valid), "by_kind": {k: f"{v.count('PASS')}/{len(v)}" for k, v in sorted(kinds.items())}}


def write_summary(out_dir):
    rows = d.read_csv_rows(os.path.join(out_dir, "continuity.csv"))
    result = summary(rows)
    with open(os.path.join(out_dir, "summary.json"), "w", encoding="utf8") as fh:
        json.dump(result, fh, indent=2)
    return result
