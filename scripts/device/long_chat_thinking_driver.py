#!/usr/bin/env python3
"""Long-chat driver for #2419 (thinking-only turns near the context window).

Starts a new chat on the phone, then sends long digit-only turns (default 2,050 digits) through the debug
harness intent extra until the native token count reaches --target-native or --max-turns is hit.

Each intent send opens a NEW chat (the chat_input route has no conversation id, and submitInitialQueryIfNeeded resets
the native conversation), so intent turns never build a long chat. With --follow-ups N, only turn 1 goes through the
intent; the next N turns are typed into that chat's composer and sent with its Send button, so the history stays in
the KV cache and the low-room path (thinking_off_for_pass reason=lowRoom) can be reached. After each
turn it waits for `turn_context` (completed or blank turn) or the blank-response fallback, and writes the
filtered KernelAI / KernelOOM / LiteRtInferenceEngine lines to --out.

Debug build only (ai.jandal.assistant.debug). Stdlib only. The screen must be on. Before every tap or send the
driver checks that the focused window is Jandal, and aborts otherwise. Digits are random and hold no personal data.

Recall mode (#2878, --mode recall): plants 6 synthetic facts at turns 4, 6, 9, 14, 20 and 27 in prose filler, asks one
probe per fact, and scores exact recall. Two facts are asked long after they were told (turns 32 and 40, out of the
window); four are asked 10 turns after they were told (turns 19, 24, 30, 37), which is where the window should have
dropped them. Each probe row records window_first_turn and fact_in_window from the last replay selection, and the
score is split into in-window and out-of-window facts. It writes one CSV row per turn (--csv) and a score
(<csv>.score.json). Every reply is read from the chat screen (uiautomator dump, no tap): only the assistant bubble
below the sent text, never the title or the thinking panel. Only fields the app already logs are parsed; the rest are
written as empty cells (null). Recall runs can be split with --start-turn / --end-turn: a resumed chunk (start > 1)
types into the open chat and does not start a new one.

Example:
  ANDROID_SERIAL=<serial> python3 scripts/device/long_chat_thinking_driver.py --out <file> --max-turns 8
  ANDROID_SERIAL=<serial> python3 scripts/device/long_chat_thinking_driver.py --mode recall --out <file> --csv <file.csv>
"""
import argparse
import csv
import json
import os
import random
import re
import shlex
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from typing import Optional

PACKAGE = "ai.jandal.assistant.debug"
ACTIVITY = f"{PACKAGE}/com.kernel.ai.MainActivity"
TOKEN = uuid.uuid4().hex
LOG_TAGS = ["KernelAI:*", "KernelOOM:*", "LiteRtInferenceEngine:*", "NativeIntentHandler:*", "RagRepository:*"]
# A blank first pass logs `turn_context ... blank=true` and then retries, so only a non-blank turn_context (or a terminal
# failure) ends the turn. Sending earlier would cancel the retry: the intent path cancels any in-flight generation.
# llm_tools_assistant_reply is not in the list: the app logs it just before turn_context, so the native count would be lost.
TURN_DONE = re.compile(r"turn_context (?!.*blank=true)|retry also produced 0 tokens|no retry, showing |"
                       r"Deterministic NZ answer served locally|Generation error")
NATIVE = re.compile(r"turn_context native_tokens=(\d+)")
KEEP = re.compile(
    r"turn_context|blank_response_guard|Generation complete|TTFT \(|thinking_off_for_pass|thinking_plan |thinking_cap |thinking_budget_exceeded|thinking_wallclock_exceeded|thinking_trace|watchdog_no_callback|thinking cut|"
    r"generation_retry|Generation error|proactive|history_replay|CONV_REBUILD|LiteRT benchmark|Thinking tokens|"
    r"event_seq: tool_call|NativeIntentHandler\.handle|SaveMemorySkill|rag_trace"
)


def adb(serial, *args, timeout=60):
    res = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=timeout)
    return res.stdout


def focused_is_jandal(serial):
    m = re.search(r"mCurrentFocus=.*", adb(serial, "shell", "dumpsys", "window"))
    return bool(m) and PACKAGE in m.group(0)


def last_exit_reason(serial):
    """The newest exit record the system kept for Jandal (reason, timestamp, RSS), for the log when focus is lost."""
    return parse_last_exit(adb(serial, "shell", "dumpsys", "activity", "exit-info", PACKAGE))


def parse_last_exit(text):
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if "ApplicationExitInfo #0" in line:
            entry = [ln.strip() for ln in lines[i + 1:i + 3] if ln.strip()]
            return " | ".join(entry) if entry else "no exit record"
    return "no exit record"


def require_focus(serial, action):
    if not focused_is_jandal(serial):
        raise RuntimeError(f"focus is not Jandal before {action}; aborting")


def tap_label(serial, labels):
    """Tap the first node whose text or content-desc contains one of the labels. Returns True when tapped.

    An unknown UI (no dump) taps nothing.
    """
    require_focus(serial, "tap")
    nodes = dump_nodes(serial)
    if nodes is None:
        return False
    for node in nodes:
        blob = f"{node['text']} {node['desc']}".lower()
        if any(label in blob for label in labels) and node["center"]:
            adb(serial, "shell", "input", "tap", str(node["center"][0]), str(node["center"][1]))
            return True
    return False


def new_chat(serial):
    for labels in (["new chat"], ["new conversation"]):
        if tap_label(serial, labels):
            time.sleep(2)
            return True
    return False


ENGINE_READY = "Engine ready"
RESTART_READY_TIMEOUT = 300
FOCUS_TIMEOUT = 30


def restart_app_for_run(serial, sleep=None, clock=None, log=print):
    """Stops the app process, clears the log, starts the app (no chat yet) and waits for Jandal to take focus.

    Clears no data. The app's start screen is the chat list, which never loads the model, so the engine is only
    ready after the first chat intent (see start_first_turn). Each run starts from a fresh process, because the app
    ignores a chat_input intent whose text equals the last one it took in the same process.
    """
    sleep = sleep or time.sleep
    clock = clock or time.time
    adb(serial, "shell", "am", "force-stop", PACKAGE)
    sleep(2)
    adb(serial, "logcat", "-c")
    adb(serial, "shell", "am", "start", "-n", ACTIVITY)
    start = clock()
    while clock() - start < FOCUS_TIMEOUT:
        if focused_is_jandal(serial):
            log("app restarted; Jandal has focus")
            return
        sleep(2)
    raise RuntimeError(f"Jandal did not take focus within {FOCUS_TIMEOUT} s after the restart; nothing sent")


def wait_engine_ready(serial, sleep=None, clock=None, timeout=RESTART_READY_TIMEOUT, log=print):
    """Waits for the engine to report ready after the first chat intent. Returns the seconds waited (the model load)."""
    sleep = sleep or time.sleep
    clock = clock or time.time
    start = clock()
    while clock() - start < timeout:
        sleep(10)
        if ENGINE_READY in adb(serial, "logcat", "-d", "-s", "LiteRtInferenceEngine:*", timeout=120):
            waited = round(clock() - start)
            log(f"engine ready after {waited} s (model load, not counted in the turn)")
            return waited
    raise RuntimeError(f"engine not ready within {timeout} s after turn 1 was sent; stopping")


def start_first_turn(serial, text, sleep=None, clock=None, log=print):
    """Sends turn 1 as the chat intent (it opens the chat and loads the model), then waits for the engine.

    Returns the model load in seconds. The 200 s no-generation limit starts after this, in wait_turn.
    """
    send_text(serial, text)
    return wait_engine_ready(serial, sleep=sleep, clock=clock, log=log)


def send_text(serial, text):
    require_focus(serial, "send")
    script = f"mkdir -p files && printf %s {TOKEN} > files/adb_harness_token"
    adb(serial, "shell", "run-as", PACKAGE, "sh", "-c", shlex.quote(script))
    adb(serial, "shell", "am", "start", "-n", ACTIVITY, "--activity-clear-top", "--activity-single-top",
        "--es", "adb_harness_token", TOKEN, "--es", "chat_input", shlex.quote(text))


SEND_RETRY_POLLS = 8  # seconds to wait for the typed text to be taken before a tap counts as missed
PLACEHOLDERS = ("", "type a message", "message jandal\u2026", "message jandal...")


def send_button(nodes):
    """The Send node inside the composer: {"center", "enabled"}, or None when there is no composer or no Send node."""
    composers = [n["box"] for n in nodes if n["cls"] == "android.widget.EditText" and n["box"]]
    for n in nodes:
        if (n["text"] == "Send" or n["desc"] == "Send") and n["center"]:
            x, y = n["center"]
            if any(l <= x <= r and t <= y <= b for l, t, r, b in composers):
                return {"center": n["center"], "enabled": n["enabled"]}
    return None


def composer_text(nodes):
    for n in nodes:
        if n["cls"] == "android.widget.EditText":
            return _norm(n["text"])
    return None


def composer_empty(nodes):
    """True when the composer is on screen and holds nothing but its placeholder."""
    current = composer_text(nodes)
    return current is not None and current in PLACEHOLDERS


def bubble_count(nodes, sent_text):
    """How many chat bubbles above the composer hold exactly [sent_text]."""
    target = _norm(sent_text)
    composer_top = next((n["top"] for n in nodes if n["cls"] == "android.widget.EditText" and n["top"] is not None), None)
    if composer_top is None:
        return 0
    return sum(1 for n in nodes if n["cls"] != "android.widget.EditText" and n["top"] is not None
               and n["top"] < composer_top and _norm(n["text"]) == target)


def send_state(nodes, sent_text, before):
    """'accepted' when the composer is empty, or the matching bubbles went up from [before]. Otherwise 'pending'.

    Counting bubbles (not just finding the text) means a filler that repeats an earlier turn is not mistaken for this
    send. Nodes None (no dump) is pending: nothing is known.
    """
    if nodes is None:
        return "pending"
    if composer_empty(nodes):
        return "accepted"
    if bubble_count(nodes, sent_text) > before:
        return "accepted"
    return "pending"


def send_turn(text, dump, tap, sleep=time.sleep, polls=SEND_RETRY_POLLS, log=print):
    """Taps Send for the typed [text] and checks that the app took it. Returns the number of taps (1 or 2).

    Every decision uses a fresh dump. A tap is made only when a fresh dump shows an enabled Send inside the composer; an
    unknown UI (None) is never tapped. After a tap the check polls until the composer is empty or the matching bubbles
    go up. A missed tap is retried once, and not when the message is already taken. A second miss stops the run.
    """
    taps = 0
    before = None
    for attempt in (1, 2):
        nodes = dump()
        if before is None:
            if nodes is None:
                raise RuntimeError("UI unknown before the first send; nothing sent")
            before = bubble_count(nodes, text)
        elif attempt == 2:
            if nodes is None:
                raise RuntimeError("UI unknown before the retry; not tapping")
            if send_state(nodes, text, before) == "accepted":
                log("send attempt 2 skipped: the message is already taken (composer empty or bubble added)")
                return taps
        button = send_button(nodes) if nodes is not None else None
        for _ in range(5):  # Send may be disabled for a moment; poll before giving up
            if button and button["enabled"]:
                break
            sleep(1)
            nodes = dump()
            button = send_button(nodes) if nodes is not None else None
        if not (button and button["enabled"]):
            raise RuntimeError(f"Send is not enabled (attempt {attempt}); nothing sent")
        log(f"send attempt {attempt}: tap at {button['center'][0]},{button['center'][1]}")
        tap(button["center"])
        taps += 1
        for _ in range(polls):
            sleep(1)
            if send_state(dump(), text, before) == "accepted":
                log(f"send attempt {attempt}: accepted")
                return taps
        log(f"send attempt {attempt}: no effect after {polls} s")
    raise RuntimeError("Send did not take the message after two taps; stopping (possible app bug, see the dump)")


TYPE_PIECE = 250


def type_follow_up(serial, text):
    """Types [text] into the open chat's composer and taps Send. Text must be ASCII without quotes. Returns the taps."""
    require_focus(serial, "composer tap")
    nodes = dump_nodes(serial)
    if nodes is None:
        raise RuntimeError("UI unknown before typing; not tapping")
    fields = [n for n in nodes if n["cls"] == "android.widget.EditText" and n["center"]]
    if not fields:
        raise RuntimeError("no composer field on screen; aborting")
    adb(serial, "shell", "input", "tap", str(fields[-1]["center"][0]), str(fields[-1]["center"][1]))
    time.sleep(1)
    require_focus(serial, "typing")
    for attempt in range(3):  # the first letters can get lost while the keyboard opens: read the text back before sending
        if attempt:
            adb(serial, "shell", "input", "keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A")
            adb(serial, "shell", "input", "keyevent", "KEYCODE_DEL")
        # `input text` cuts a long text short (536 of 2,050 digits on an S23U), so long texts go in pieces.
        for start in range(0, len(text), TYPE_PIECE):
            adb(serial, "shell", "input", "text", shlex.quote(text[start:start + TYPE_PIECE].replace(" ", "%s")))
            if len(text) > TYPE_PIECE:
                require_focus(serial, "typing the next piece")
        time.sleep(1 if len(text) <= TYPE_PIECE else 3)
        typed = dump_nodes(serial)
        if typed is not None and composer_text(typed) == _norm(text):
            break
        require_focus(serial, "typing again")
    else:
        raise RuntimeError("the composer does not hold the text after three tries; nothing sent")

    def tap(center):
        require_focus(serial, "send tap")
        adb(serial, "shell", "input", "tap", str(center[0]), str(center[1]))

    return send_turn(text, lambda: dump_nodes(serial), tap, log=lambda m: print(f"  {m}", flush=True))


def app_answered(log):
    """The app gave a fixed reply of its own (a code that is not saved): routed, but no route line and no model."""
    return "stage=route_done" in log and not re.search(r"ADB_ROUTE_DECISION|ADB_MODEL_STATE|llm_tools_route|Generation complete", log)


def wait_turn(serial, timeout, no_generation_after=None):
    """Waits for the turn to end. With no_generation_after, gives up early when no generation line has appeared by then."""
    start = time.time()
    deadline = start + timeout
    log = ""
    while time.time() < deadline:
        time.sleep(15)
        log = adb(serial, "logcat", "-d", "-s", *LOG_TAGS, timeout=120)
        if TURN_DONE.search(log):
            break
        if time.time() - start > 45 and app_answered(log):
            break
        if no_generation_after and time.time() - start > no_generation_after and not re.search(r"turn_context|Generation complete", log):
            break
    return log


# ---- Recall mode (#2878). Pure helpers first (unit-tested in scripts/tests/test_long_chat_recall.py). ----

@dataclass(frozen=True)
class Fact:
    key: str
    plant_turn: int
    sentence: str
    probe: str
    expected: str
    fixed_probe_turn: Optional[int] = None  # only the two old facts have one


PLANT_TURNS = (4, 6, 9, 14, 20, 23)
# The two old facts keep fixed probe turns. The other four are asked on the first free turn after they leave the window.
FIXED_PROBE_TURNS = {"bench_rig": 32, "shed_gate": 40}
PLANNED_PROBES = 6
PLANNED_TURNS = 40

WORD_POOL = ("Larkspur", "Thistle", "Marrow", "Kestrel", "Fennel", "Ambergate", "Quillon", "Saltmarsh",
             "Haverly", "Corvin", "Mirelle", "Bramble", "Tallow", "Juniper", "Oriel")
NUMBER_WORDS = ("Seven", "Four", "Nine", "Two", "Eleven", "Three", "Six")
FIRST_NAMES = ("Tobias", "Marisol", "Ansel", "Greta", "Idris", "Noor", "Fenwick", "Lorna")
LAST_NAMES = ("Quillfeather", "Harrowgate", "Penhallow", "Vantongeren", "Ashdown", "Morrow", "Calloway", "Brisbane")
DRY_SUFFIXES = ("Dry", "Trial", "Pilot")


def build_facts(seed):
    """Six facts with values drawn from the run seed, so a recalled value can only come from this run.

    The shapes stay fixed: a two-word codename, a 4-digit code, a Word-Suffix folder name, a 2.dd set point,
    a first and last name, and a 5-digit code. Values are stored in the CSV and the score file (run_seed).
    """
    rng = random.Random(seed)
    words = rng.sample(WORD_POOL, 2)
    rig = f"{words[0]} {rng.choice(NUMBER_WORDS)}"
    gate = str(rng.randint(1000, 9999))
    folder = f"{words[1]}-{rng.choice(DRY_SUFFIXES)}"
    setpoint = f"2.{rng.randint(10, 99)}"
    lead = f"{rng.choice(FIRST_NAMES)} {rng.choice(LAST_NAMES)}"
    cabinet = str(rng.randint(10000, 99999))
    fx = FIXED_PROBE_TURNS
    return (
        Fact("bench_rig", 4,
             f"Quick background before we go on. The bench rig in our shed is called {rig} and it has run since March.",
             "Tell me what the bench rig in the shed was called.", rig, fx["bench_rig"]),
        Fact("shed_gate", 6,
             f"The side door of the workshop shed uses the code {gate}, and the main gate uses a different code.",
             "Tell me the code for the workshop side door.", gate, fx["shed_gate"]),
        Fact("dry_run", 9,
             f"We settled a decision for the dry run yesterday. The trial folder will be named {folder}.",
             "Tell me which name we agreed for the dry run folder.", folder),
        Fact("cold_room", 14,
             f"For the cold room trial the set point ended up at {setpoint} degrees, which surprised the team a bit.",
             "Tell me what set point the cold room trial ended up at.", setpoint),
        Fact("workshop_lead", 20,
             f"The volunteer who runs the Thursday workshop is {lead}. They have done it for four years now.",
             "Tell me who runs the Thursday workshop.", lead),
        Fact("depot_cabinet", 23,
             f"The spare key cabinet at the depot uses the code {cabinet}. The handover is next month.",
             "Tell me the code for the spare key cabinet at the depot.", cabinet),
    )


# Prose filler: ordinary chat. No phone actions: a filler that names media, weather, timers, lists, calls, messages,
# navigation or memory saves can open an app or a tool (#2878 pilot: "play" opened the media chooser, "rain" called
# get_weather). FILLER_BANNED is checked by the tests and must not match.
FILLER = (
    "I spent the morning on the back step with a cup of tea, watching the light move across the old fence.",
    "The air felt odd this week, warm at breakfast and then a cold wind by late afternoon, so I was always switching jumpers.",
    "My neighbour fixed his fence over the last few days using old cedar palings, and it looks far better than my cheap pine.",
    "I went for a long walk along the harbour and watched the tide go out, which always makes me slow down and think.",
    "I have been reading an old novel about a lighthouse keeper, and the slow pace suits my evenings quite well.",
    "The old radio in the kitchen still works if I wait for it to warm up, though the dial is crackly and it hums in the afternoon.",
    "I finally finished that jigsaw of a lighthouse, but two pieces from the sky were missing, so the corner stayed empty for a week.",
    "Cast iron pans get better with use in my experience, as long as I dry them well and never soak them for long.",
    "The museum exhibit on early clocks was lovely, especially the brass escapement models that ticked behind the glass.",
    "My train was delayed by twenty minutes near the river, so I read a whole chapter about the shifting channels of a delta.",
    "The footbridge behind our street sways a little in a strong gust, and I always walk across it a bit more carefully.",
    "The cafe down the road changed its coffee beans again, and the new ones have a sharper citrus flavour that takes getting used to.",
    "We spent the evening talking about old films and the soft grain they had before digital cameras, which I miss a little.",
    "I have been meaning to repaint the back porch, but the timing never works, so the timber has gone grey and the paint peels.",
    "The kids built a small raft from driftwood and it floated for almost a minute before the rope came loose and it drifted away.",
    "I read a long article once about octopus arms, and I still think their nerve endings must feel very strange.",
    "Walking through the old market this morning, I noticed the stalls have shifted and few of the original traders remain.",
    "Our heat pump hums quietly through the night, and I like the steady warmth it leaves in the house by morning.",
    "The hills behind the town were green after the spring downpour, and the streams ran fast enough to make the stones sing.",
    "I think a second instrument would suit my evenings, though I still enjoy the guitar most when the house is quiet.",
    "The bakery on the corner has started serving earlier on Saturdays, which is handy when I want fresh bread before the rest of the street wakes up.",
    "I like the library on the hill, which still smells of old paper, even though most of the shelves now hold computers.",
    "A friend gave me a young fig tree for the pot on the balcony, and I have been watering it every second morning since.",
    "The sea fog came in around noon and the whole harbour went quiet, with only the gulls and the slow knock of the moored boats.",
    "My grandmother had a tin of buttons in every drawer, and I still find one now and then when I tidy the spare room.",
    "The new hardware shop by the station has a wall of little wooden drawers, and I could spend an hour just looking at them.",
    "Last summer we rebuilt the garden wall by hand, one stone at a time, and the job took far longer than we planned.",
    "The school choir practised in the hall next door all afternoon, and their voices carried through the wall like a soft tide.",
    "I bought a secondhand bicycle from a man near the mill, and it rides smoothly despite the rusty bell that rings by itself.",
    "The orchard down the valley had a strong crop of apples this year, and the air smelled sweet all through the autumn.",
)

FILLER_BANNED = re.compile(
    r"\b(play|played|playing|music|song|songs|weather|forecast|rain|rainy|showers?|temperature|list|open|opening|call|calling|"
    r"remind|reminder|timer|alarm|navigate|directions|map|message|messages|text|send|sent|save|saved|remember|note|mention|"
    r"keep|kept|keeping|store|record|volume|camera|photo|calendar|event|meeting|set|wake|weekend)\b",
    re.I,
)
# Statements only: a question or a request to explain invites a lookup or a web tool (#2878 pilot: query_wikipedia).
FILLER_QUESTION = re.compile(r"\?|\b(explain|how|why|what|whether|could you|can you|do you|is it|are you|tell me)\b", re.I)

SAFE_INPUT = re.compile(r"^[A-Za-z0-9 .,:\-]+$")
CHROME_TEXTS = {"send", "type a message", "stop", "new chat", "new conversation", "ptt", "loop", "message jandal\u2026"}
THINKING_UI = ("thinking\u2026", "thinking...", "collapse thinking")
CSV_FIELDS = [
    "run_seed", "turn", "kind", "fact", "expected", "plant_turn", "probe_turn", "probe_reason", "probe_gap",
    "window_first_turn", "fact_in_window", "replay_reason", "replay_kept", "replay_dropped", "native_tokens",
    "opening_native_tokens", "app_estimate", "reset", "memory_saves", "tool_calls", "focus_jandal", "generation_logged", "send_taps", "engine_load_s",
    "thinking", "hidden_thinking_chars", "hidden_decode_tokens_est", "ttft_ms", "visible_chunks", "passes",
    "prefill_tokens", "prefill_tps", "decode_tokens", "decode_tps", "thermal", "thermal_tier", "headroom",
    "battery_temp_c", "rebuild_reason", "rag_status", "rag_core", "rag_cultural", "rag_distilled",
    "rag_distilled_other_chats", "rag_messages", "rag_within_distance", "rag_raw_message_hits", "rag_after_chat_filter",
    "rag_budget_dropped", "rag_injected_ids", "model", "backend", "app_version", "blank", "overflow", "reply_status",
    "reply", "echo_keys", "recalled", "waited_s", "sent_epoch",
]


def safe_input_text(text):
    """Raises unless [text] can go through `input text` unescaped (no quotes, question marks or shell characters)."""
    if not SAFE_INPUT.match(text):
        raise ValueError(f"text is not safe for input text: {text!r}")
    return text


class Scheduler:
    """Decides what each turn sends, from the state before it.

    A plant turn sends the fact's sentence. The two old facts are asked on their fixed turns. Every other fact is asked
    on the first free turn after the window start (the live window after the previous turn) passes its plant turn.
    Two due together: the older plant goes first. When the facts still unasked cannot all fit in the turns left, the
    oldest is asked now; its fact_in_window then says whether it is still in the window.
    """

    def __init__(self, facts, total_turns=PLANNED_TURNS, asked=None):
        self.facts = list(facts)
        self.total = total_turns
        self.asked = dict(asked or {})  # fact key -> turn it was asked

    def unasked(self):
        return [f for f in self.facts if f.key not in self.asked]

    def decide(self, turn, window_first):
        """(kind, fact key, reason). kind is fact (a plant turn), probe or filler. reason is fixed, dropped or forced for a probe."""
        for f in self.facts:
            if f.plant_turn == turn:
                return "fact", f.key, None
        for f in self.unasked():
            if f.fixed_probe_turn == turn:
                return "probe", f.key, "fixed"
        if turn in PLANT_TURNS or any(f.fixed_probe_turn == turn for f in self.facts):
            return "filler", None, None
        adaptive = [f for f in self.unasked() if f.fixed_probe_turn is None and f.plant_turn < turn]
        if window_first is not None:
            due = [f for f in adaptive if f.plant_turn < window_first]
            if due:
                return "probe", min(due, key=lambda f: f.plant_turn).key, "dropped"
        pending_fixed = [f for f in self.unasked() if f.fixed_probe_turn is not None]
        turns_left = self.total - turn + 1
        if adaptive and len(adaptive) + len(pending_fixed) >= turns_left:
            return "probe", min(adaptive, key=lambda f: f.plant_turn).key, "forced"
        return "filler", None, None


def filler_text(seed, turn, variant="prose", digits=2050):
    """The filler for one turn. Prose cycles the sentences from the seed; digits is the estimator stress variant."""
    if variant == "digits":
        rng = random.Random(seed * 1000 + turn)
        return "".join(rng.choice("0123456789") for _ in range(digits))
    return FILLER[(seed + turn) % len(FILLER)]


def _last(pattern, text):
    matches = list(pattern.finditer(text))
    return matches[-1] if matches else None


def _first(pattern, text):
    m = pattern.search(text)
    return m


def _num(value, cast=int):
    if value is None or value in ("none", "null", "NaN", "unknown"):
        return None
    try:
        return cast(value)
    except ValueError:
        return None


def _flag(value):
    return str(value) == "True"


def _int_or_none(value):
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


TURN_CONTEXT = re.compile(r"turn_context native_tokens=(\S+) app_estimate=(\d+)")
# Start of a turn: the count the app opens the turn with. It must equal the previous turn's end count (turn_context).
OPENING = re.compile(r"native_tokens=(\S+) app_estimate=\d+ next_turn_tokens=\S+ projected=\S+ threshold=\S+ proactive_reset=(true|false)")
REPLAY_ALL = re.compile(r"history_replay_selection reason=(\S+) mode=\S+ tier=\S+ budget=\S+ kept=(\d+) dropped=(\d+)")
GEN_COMPLETE = re.compile(r"Generation complete: total=\d+ms, TTFT=(\S+?)ms, visibleChunks=(\d+).*?(?:\[backend=(\w+)\])?\s*thermal=(\w+) tier=(\w+) headroom=(\S+)")
BENCHMARK = re.compile(
    r"LiteRT benchmark: init=\S+s, TTFT=\S+s, prefill=(\d+) tokens @ (\S+) tokens/s, decode=(\d+) tokens @ (\S+) tokens/s \[backend=(\w+)\]"
)
THINKING_CHARS = re.compile(r"Thinking tokens: (\d+) chars")
# The app logs thinking as characters, not tokens. hidden_decode_tokens_est is an estimate from the timing lines.
REBUILD = re.compile(r"CONV_REBUILD count=\d+ reason=(\S+)")
# Overflow has no marker of its own in the app. It shows as a replay with reason=overflowRecovery, or as a generation error.
OVERFLOW = re.compile(r"history_replay_selection reason=overflowRecovery|Generation error")
SAVE_MEMORY = re.compile(r"SaveMemorySkill: stored core memory")
# An app tool call or intent in the turn's log. Any of these from a filler turn makes the run invalid.
TOOL_CALL = re.compile(r"(?:event_seq: tool_call name=|NativeIntentHandler\.handle: intent=)(\S+)")
RAG_TRACE = re.compile(
    r"rag_trace status=(\S+) core=(\d+) cultural=(\d+) distilled=(\d+) distilled_other_chats=(\d+) messages=(\d+) "
    r"within_distance=(\d+) raw_message_hits=(\d+) after_chat_filter=(\d+) budget_dropped=(\d+) injected_message_ids=(\S+)"
)


def parse_rag_trace(log):
    """The last rag_trace line of the turn. No line gives status not_run and empty counts, never zeros."""
    m = _last(RAG_TRACE, log)
    if not m:
        return {"rag_status": "not_run", "rag_core": None, "rag_cultural": None, "rag_distilled": None,
                "rag_distilled_other_chats": None, "rag_messages": None, "rag_within_distance": None,
                "rag_raw_message_hits": None, "rag_after_chat_filter": None, "rag_budget_dropped": None,
                "rag_injected_ids": None}
    ids = "" if m.group(11) == "none" else m.group(11)
    return {"rag_status": m.group(1), "rag_core": int(m.group(2)), "rag_cultural": int(m.group(3)),
            "rag_distilled": int(m.group(4)), "rag_distilled_other_chats": int(m.group(5)),
            "rag_messages": int(m.group(6)), "rag_within_distance": int(m.group(7)),
            "rag_raw_message_hits": int(m.group(8)), "rag_after_chat_filter": int(m.group(9)),
            "rag_budget_dropped": int(m.group(10)), "rag_injected_ids": ids}


def parse_turn_log(log):
    """Per-turn fields from the filtered logcat text. A field the app did not log is None (written as an empty cell)."""
    fields = {k: None for k in (
        "native_tokens", "opening_native_tokens", "app_estimate", "reset", "replay_reason", "replay_kept",
        "replay_dropped", "thinking", "ttft_ms", "visible_chunks", "passes", "prefill_tokens", "prefill_tps",
        "decode_tokens", "decode_tps", "thermal", "thermal_tier", "headroom", "backend", "blank", "overflow",
        "memory_saves", "tool_calls", "generation_logged", "hidden_thinking_chars", "hidden_decode_tokens_est",
        "rebuild_reason", "battery_temp_c",
    )}
    replays = list(REPLAY_ALL.finditer(log))  # every full rebuild moves the window
    if replays:
        last = replays[-1]
        fields["replay_reason"] = last.group(1)
        fields["replay_kept"] = int(last.group(2))
        fields["replay_dropped"] = int(last.group(3))
    ctx = _last(TURN_CONTEXT, log)  # end of turn
    if ctx:
        fields["native_tokens"] = _num(ctx.group(1))
        fields["app_estimate"] = _num(ctx.group(2))
    opening = _first(OPENING, log)  # start of turn: the first line of the turn
    if opening:
        fields["opening_native_tokens"] = _num(opening.group(1))
        fields["reset"] = opening.group(2) == "true"
    completes = list(GEN_COMPLETE.finditer(log))
    fields["passes"] = len(completes)
    complete = completes[-1] if completes else None
    if complete:
        # The app writes TTFT=-1 when no visible token arrived (firstTokenMs starts at -1). That is null here, not a time.
        ttft = _num(complete.group(1))
        fields["ttft_ms"] = ttft if ttft is not None and ttft >= 0 else None
        fields["visible_chunks"] = int(complete.group(2))
        fields["backend"] = complete.group(3)
        fields["thermal"] = complete.group(4)
        fields["thermal_tier"] = complete.group(5)
        fields["headroom"] = _num(complete.group(6), float)
    bench = _last(BENCHMARK, log)
    if bench:
        fields["prefill_tokens"] = int(bench.group(1))
        fields["prefill_tps"] = _num(bench.group(2), float)
        fields["decode_tokens"] = int(bench.group(3))
        fields["decode_tps"] = _num(bench.group(4), float)
        fields["backend"] = fields["backend"] or bench.group(5)
    fields["hidden_decode_tokens_est"] = hidden_decode_tokens_est(
        fields["ttft_ms"], fields["passes"], fields["prefill_tokens"], fields["prefill_tps"], fields["decode_tps"])
    # thinking=off means the app asked for thinking off on that pass (thinking_off_for_pass), not that no thinking happened.
    if "thinking_off_for_pass" in log:
        fields["thinking"] = "off"
    thinking = _last(THINKING_CHARS, log)
    if thinking:
        fields["thinking"] = fields["thinking"] or "on"
        fields["hidden_thinking_chars"] = int(thinking.group(1))
    rebuild = _last(REBUILD, log)
    if rebuild:
        fields["rebuild_reason"] = rebuild.group(1)
    fields["blank"] = "blank=true" in log
    fields["overflow"] = bool(OVERFLOW.search(log))
    # A save_memory call logs "SaveMemorySkill: stored core memory" (the model called it, not the driver).
    fields["memory_saves"] = len(SAVE_MEMORY.findall(log))
    calls = sorted(set(TOOL_CALL.findall(log)))
    fields["tool_calls"] = ";".join(calls)
    fields["generation_logged"] = bool(ctx or complete)
    fields.update(parse_rag_trace(log))
    return fields


def hidden_decode_tokens_est(ttft_ms, passes, prefill_tokens, prefill_tps, decode_tps):
    """(TTFT - prefill time) x decode rate: the decode tokens the hidden thinking would take. Empty unless the turn had
    one pass and every input is logged. (ttft/1000 - prefill_tokens/prefill_tps) * decode_tps."""
    if passes != 1 or ttft_ms is None or not prefill_tokens or not prefill_tps or decode_tps is None:
        return None
    return round((ttft_ms / 1000 - prefill_tokens / prefill_tps) * decode_tps, 1)


def read_app_version(dumpsys_package_text):
    """versionName and versionCode from `dumpsys package`, or None for each one it cannot find."""
    code = re.search(r"versionCode=(\d+)", dumpsys_package_text)
    name = re.search(r"versionName=(\S+)", dumpsys_package_text)
    return {"version_code": code.group(1) if code else None, "version_name": name.group(1) if name else None}


def ui_nodes(xml_text):
    """Every UI node in document order with its text, content-desc, resource id, class and vertical bounds.

    Empty when the XML cannot be parsed.
    """
    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return []
    out = []
    for n in root.iter("node"):
        nums = [int(x) for x in re.findall(r"\d+", n.get("bounds", ""))]
        top, bottom = (nums[1], nums[3]) if len(nums) == 4 else (None, None)
        out.append({
            "text": " ".join(n.get("text", "").split()),
            "desc": n.get("content-desc", ""),
            "rid": n.get("resource-id", ""),
            "cls": n.get("class", ""),
            "clickable": n.get("clickable", "false") == "true",
            "enabled": n.get("enabled", "true") == "true",
            "center": ((nums[0] + nums[2]) // 2, (nums[1] + nums[3]) // 2) if len(nums) == 4 else None,
            "box": tuple(nums) if len(nums) == 4 else None,
            "top": top,
            "bottom": bottom,
        })
    return out


def screen_is_thinking(nodes):
    """True while a thinking indicator is on screen. The reply is unread until it is gone."""
    for n in nodes:
        blob = f"{n['text']} {n['desc']}".lower()
        if any(marker in blob for marker in THINKING_UI):
            return True
    return False


# Nodes with these words in their id or description are the chat title, toolbar or a thinking panel, never the reply.
NOT_REPLY_MARKERS = ("title", "thinking", "toolbar", "app_bar", "subtitle", "header", "drawer")


def _norm(text):
    return " ".join(text.split()).lower()


def assistant_reply(nodes, sent_text):
    """The assistant's reply bubble for [sent_text].

    The reply is the text below the last on-screen copy of the sent text and above the composer, with the chat title,
    toolbar, thinking panels and composer chrome left out. "" when the sent text or the composer is not on screen, and
    "" while a thinking indicator is on screen (the reply is unread then). A node whose whole text is "Thinking" is
    dropped; a reply that starts with the word is kept. Limit: a thinking body with no id, description or label cannot
    be told apart from the reply on screen.
    """
    if screen_is_thinking(nodes):
        return ""
    target = _norm(sent_text)
    index = None
    for i, n in enumerate(nodes):
        if n["text"] and _norm(n["text"]) == target:
            index = i
    if index is None or nodes[index]["bottom"] is None:
        return ""
    sent_bottom = nodes[index]["bottom"]
    composer_top = None
    for n in nodes[index + 1:]:
        if n["cls"] == "android.widget.EditText" and n["top"] is not None:
            composer_top = n["top"]
            break
    if composer_top is None:
        return ""
    parts = []
    for n in nodes[index + 1:]:
        if n["cls"] == "android.widget.EditText" or n["top"] is None:
            continue
        if n["top"] < sent_bottom or n["bottom"] > composer_top:
            continue
        blob = (n["rid"] + " " + n["desc"]).lower()
        if any(marker in blob for marker in NOT_REPLY_MARKERS):
            continue
        text = n["text"]
        if not text or _norm(text) in CHROME_TEXTS or _norm(text) == "thinking":
            continue
        if _norm(text).startswith("updating knowledge base"):
            continue  # a status line the app shows while it updates memory, not a reply
        parts.append(text)
    return " ".join(parts)


def contains_exact(reply, expected):
    """Exact recall: the expected value as a whole token (case-insensitive), so 3142 does not match 31420."""
    return re.search(r"(?<![A-Za-z0-9])" + re.escape(expected) + r"(?![A-Za-z0-9])", reply, re.IGNORECASE) is not None


def is_recalled(reply, expected, other_values=()):
    """Recall passes only when the expected value is the answer.

    The value must appear as a whole token, and the reply must not name a rival: another code of the same shape, or
    another fact's value from this run. A hedge that holds two codes therefore fails.
    """
    if not contains_exact(reply, expected):
        return False
    if expected.isdigit():
        rivals = [t for t in re.findall(r"(?<![\w.])\d+(?!\w|\.\d)", reply) if len(t) == len(expected) and t != expected]
    elif re.fullmatch(r"\d+\.\d+", expected):
        rivals = [t for t in re.findall(r"\d+\.\d+", reply) if t != expected]
    else:
        rivals = []
    if rivals:
        return False
    return not any(other != expected and contains_exact(reply, other) for other in other_values)


def echo_keys(reply, turn, facts, probe_key=None):
    """Fact keys whose value a reply repeats at this turn: planted before it, and not the probe that asks for it.

    [facts] maps key to (plant turn, expected value).
    """
    keys = []
    for key, (plant_turn, expected) in facts.items():
        if plant_turn < turn and key != probe_key and contains_exact(reply, expected):
            keys.append(key)
    return keys


class WindowTracker:
    """The first turn the model can still see. A window-changing replay at turn T that keeps `kept` turns starts the
    window at T - kept. Before any such replay the window starts at turn 1."""

    def __init__(self):
        self.first = 1

    def update(self, turn, replaced, kept):
        if replaced:
            self.first = (turn - kept) if kept is not None else None
        return self.first


def fact_in_window(plant_turn, first):
    """True or False from the window start, or None when the window start is unknown."""
    if first is None:
        return None
    return plant_turn >= first


def tracker_from_rows(rows):
    """The window tracker after the given rows (for resume, and for scoring a CSV)."""
    tracker = WindowTracker()
    for r in sorted(rows, key=lambda x: _int_or_none(x.get("turn")) or 0):
        replaced = bool(r.get("replay_reason")) and r.get("replay_kept") not in (None, "")
        tracker.update(_int_or_none(r.get("turn")) or 0, replaced, _int_or_none(r.get("replay_kept")))
    return tracker


def annotate_rows(rows):
    """Adds window_first_turn and fact_in_window to every probe row, from the replay columns of the rows.

    Plant turns come from the fact rows in the same run, so old CSVs score with their own plant turns.
    """
    plant = {r.get("fact"): _int_or_none(r.get("turn")) for r in rows if r.get("kind") == "fact"}
    tracker = WindowTracker()
    for r in sorted(rows, key=lambda x: _int_or_none(x.get("turn")) or 0):
        turn = _int_or_none(r.get("turn")) or 0
        replaced = bool(r.get("replay_reason")) and r.get("replay_kept") not in (None, "")
        first = tracker.update(turn, replaced, _int_or_none(r.get("replay_kept")))
        r["window_first_turn"] = "" if first is None else str(first)
        if r.get("kind") == "probe":
            value = fact_in_window(plant.get(r.get("fact"), 0), first)
            r["fact_in_window"] = "" if value is None else str(value)
    return rows


def summarise_run(rows, run_seed, planned_turns=PLANNED_TURNS, planned_probes=PLANNED_PROBES):
    """Score and validity from the whole CSV, so an aborted run is still scored and marked incomplete.

    score = recalled / planned probes (an unanswered probe is a miss). valid = no contamination: no filler or fact turn
    made a tool call, no memory was saved, no overflow, every row has the run's seed, no duplicate or missing turn, no
    turn without generation, no focus loss, and the opening native count equals the previous turn's end count.
    complete = every planned turn logged, every probe answered and focus never lost.
    """
    rows = annotate_rows([dict(r) for r in rows])
    rows.sort(key=lambda r: _int_or_none(r.get("turn")) or 0)
    seed_values = {f.key: f.expected for f in build_facts(int(run_seed))} if run_seed not in (None, "") else {}
    plant = {r.get("fact"): _int_or_none(r.get("turn")) for r in rows if r.get("kind") == "fact"}
    facts_for_echo = {k: (plant.get(k, 0), v) for k, v in seed_values.items()}
    probes = [r for r in rows if r.get("kind") == "probe"]
    recalled = []
    for r in probes:
        others = [v for k, v in seed_values.items() if k != r.get("fact")]
        if is_recalled(r.get("reply") or "", r.get("expected") or "", others):
            recalled.append(r)
    recalled_keys = {r.get("fact") for r in recalled}
    expected_keys = list(seed_values) or [r.get("fact") for r in probes]
    missed = [k for k in expected_keys if k not in recalled_keys]
    no_reply = [r.get("fact") for r in probes if not r.get("reply")]
    out_probes = [r for r in probes if r.get("fact_in_window") == "False"]
    in_probes = [r for r in probes if r.get("fact_in_window") == "True"]
    out_recalled = [r for r in out_probes if r in recalled]
    in_recalled = [r for r in in_probes if r in recalled]
    gaps = {r.get("fact"): _int_or_none(r.get("probe_gap")) for r in probes}
    dropped_8_15 = [
        r.get("fact") for r in probes
        if r.get("fact_in_window") == "False" and 8 <= (_int_or_none(r.get("probe_gap")) or 0) <= 15
    ]
    probe_tool_calls = [{"fact": r.get("fact"), "tools": r.get("tool_calls")} for r in probes if r.get("tool_calls")]
    echoes = []
    for r in rows:
        if r.get("kind") not in ("filler", "fact", "probe"):
            continue
        keys = echo_keys(r.get("reply") or "", _int_or_none(r.get("turn")) or 0, facts_for_echo,
                         r.get("fact") if r.get("kind") == "probe" else None)
        if keys:
            echoes.append({"turn": r.get("turn"), "keys": keys})
    unread = [r.get("turn") for r in rows if r.get("kind") in ("filler", "fact") and not r.get("reply")]
    rag_not_run = [r.get("turn") for r in rows if r.get("rag_status") == "not_run"]

    invalid = []

    def bad(turn, why):
        invalid.append({"turn": turn, "why": why})

    turns = [_int_or_none(r.get("turn")) for r in rows]
    if len(set(turns)) != len(turns):
        bad("", "duplicate turns")
    missing = sorted(set(range(1, planned_turns + 1)) - set(turns))
    if missing:
        bad("", f"missing turns {missing[:10]}")
    for r in rows:
        turn = r.get("turn")
        if r.get("run_seed") not in (None, "", str(run_seed)):
            bad(turn, f"seed mismatch ({r.get('run_seed')})")
        if r.get("kind") in ("filler", "fact") and r.get("tool_calls"):
            bad(turn, "tool_call " + r.get("tool_calls"))
        if r.get("focus_jandal") == "False":
            bad(turn, "focus left Jandal")
        if _int_or_none(r.get("memory_saves")):
            bad(turn, f"memory save ({r.get('memory_saves')})")
        if _flag(r.get("overflow")):
            bad(turn, "overflow")
        if r.get("generation_logged") == "False":
            bad(turn, "no generation logged")
    chat_checked = 0
    # Old CSVs have no opening column at all: the check cannot run on them. Otherwise every turn after the first must
    # open with a number that equals the previous turn's end count. A new or reopened chat opens with "none", so it fails.
    if any("opening_native_tokens" in r for r in rows):
        for prev, cur in zip(rows, rows[1:]):
            turn = cur.get("turn")
            before = _int_or_none(prev.get("native_tokens"))
            opening = _int_or_none(cur.get("opening_native_tokens"))
            if opening is None:
                bad(turn, "no opening native_tokens (new or reopened chat, or line missing)")
                continue
            if before is None:
                bad(turn, "previous turn has no end native_tokens, so the chat cannot be checked")
                continue
            chat_checked += 1
            if opening != before:
                bad(turn, f"opening native_tokens {opening} differs from the previous end count {before} (chat changed?)")

    answered = len(probes) - len(no_reply)
    focus_lost = any(x["why"] == "focus left Jandal" for x in invalid)
    complete = len(rows) == planned_turns and answered == planned_probes and not focus_lost
    return {
        "run_seed": run_seed,
        "planned_turns": planned_turns,
        "turns_logged": len(rows),
        "probes_planned": planned_probes,
        "probes_answered": answered,
        "recalled": len(recalled),
        "score_out_of_6": len(recalled),
        "score_out_of_window": f"{len(out_recalled)}/{len(out_probes)}",
        "score_in_window": f"{len(in_recalled)}/{len(in_probes)}",
        "probe_gap_turns": gaps,
        "asked_8_to_15_turns_after_planting_and_dropped": dropped_8_15,
        "missed": missed,
        "no_reply_found": no_reply,
        "replies_unread_filler_fact": unread,
        "rag_not_run_turns": rag_not_run,
        "chat_boundaries_checked": chat_checked,
        "probe_tool_calls": probe_tool_calls,
        "echoes": echoes,
        "invalid": invalid,
        "valid": not invalid,
        "complete": complete,
    }


def db_counts(sqlite_path):
    """Chats, episodic rows, core rows and the message rows (id, role, content) of a copied Room database."""
    import sqlite3

    counts = {"chats": None, "episodic_rows": None, "core_rows": None, "messages": {}}
    try:
        con = sqlite3.connect(sqlite_path)
        try:
            for name, table in (("chats", "conversations"), ("episodic_rows", "episodic_memories"), ("core_rows", "core_memories")):
                counts[name] = con.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0]
            counts["messages"] = {row[0]: (row[1], row[2]) for row in con.execute("SELECT id, role, content FROM messages")}
        finally:
            con.close()
    except sqlite3.Error as e:
        counts["error"] = str(e)
    return counts


def read_db_snapshot(serial):
    """Copies kernel_db (with -wal and -shm) through run-as into a temporary folder, counts it on the host, and deletes
    the copy. The device file is only read."""
    import shutil
    import tempfile

    tmp = tempfile.mkdtemp(prefix="jandal-db-")
    try:
        for suffix in ("", "-wal", "-shm"):
            res = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", PACKAGE, "cat", f"databases/kernel_db{suffix}"],
                                 capture_output=True, timeout=120)
            if res.returncode == 0 and res.stdout:
                with open(os.path.join(tmp, "kernel_db" + suffix), "wb") as fh:
                    fh.write(res.stdout)
        return db_counts(os.path.join(tmp, "kernel_db"))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# Database preflight (#2878). A run starts only on a clean database: no chats, episodic rows or core memories left by an
# earlier run. A crowded run (--allow-seeded-chats) may keep only the seeder's chats (ids starting "debugseed-") and the
# episodic rows that belong to them. Vectors are not checked; start_state.json says so.
SEED_ID_PREFIX = "debugseed-"


def pull_db_copy(serial, tmp):
    """Stops Jandal, then copies kernel_db and its -wal/-shm through run-as into tmp. Refuses when a listed file is
    missing from the copy or its size differs, so a stale or partial copy is never read."""
    adb(serial, "shell", "am", "force-stop", PACKAGE)
    listing = adb(serial, "shell", "run-as", PACKAGE, "ls", "-l", "databases")
    sizes = {}
    for line in listing.splitlines():
        parts = line.split()
        if len(parts) >= 5 and parts[-1].startswith("kernel_db"):
            sizes[parts[-1]] = int(parts[4]) if parts[4].isdigit() else None
    if "kernel_db" not in sizes:
        raise SystemExit("database copy: kernel_db is not on the phone (no data yet, or run-as failed); not starting")
    for name, size in sizes.items():
        res = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", PACKAGE, "cat", f"databases/{name}"],
                             capture_output=True, timeout=120)
        if res.returncode != 0:
            raise SystemExit(f"database copy: could not read {name} through run-as; not starting")
        if size is not None and len(res.stdout) != size:
            raise SystemExit(f"database copy: {name} copied {len(res.stdout)} bytes, listed {size}; not starting")
        with open(os.path.join(tmp, name), "wb") as fh:
            fh.write(res.stdout)
    return os.path.join(tmp, "kernel_db")


def guard_rows(db_file, allow_seeded):
    """Returns the rows that block a start: (reason, count) pairs. Counts only, no chat text."""
    import sqlite3

    try:
        con = sqlite3.connect(db_file)
        try:
            chats = [r[0] for r in con.execute("SELECT id FROM conversations")]
            messages = con.execute("SELECT COUNT(*) FROM messages").fetchone()[0]
            episodic = [r[0] for r in con.execute("SELECT conversationId FROM episodic_memories")]
            core = con.execute("SELECT COUNT(*) FROM core_memories").fetchone()[0]
            con.execute("SELECT COUNT(*) FROM sqlite_master").fetchone()  # fails on a file that is not a database
        finally:
            con.close()
    except sqlite3.Error as e:
        raise SystemExit(f"database copy unreadable ({e}); not starting")
    seeded = {c for c in chats if c.startswith(SEED_ID_PREFIX)}
    if allow_seeded:
        blocked = [("chats not from the seeder", sum(1 for c in chats if c not in seeded)),
                   ("episodic rows not from the seeder", sum(1 for c in episodic if c not in seeded))]
    else:
        blocked = [("chats", len(chats)), ("episodic rows", len(episodic))]
    blocked.append(("core memories", core))
    return [(name, n) for name, n in blocked if n], {"messages": messages, "chats": len(chats), "seeded_chats": len(seeded)}


def db_preflight(serial, allow_seeded):
    """Refuses to start on a database with leftovers. Returns the start-state fields that record the check."""
    import shutil
    import tempfile

    tmp = tempfile.mkdtemp(prefix="jandal-preflight-")
    try:
        blocked, info = guard_rows(pull_db_copy(serial, tmp), allow_seeded)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    if blocked:
        raise SystemExit("preflight: database not clean (" + ", ".join(f"{n} {name}" for name, n in blocked)
                         + "); not starting. Clear the test chats and memories, then rerun.")
    return dict(info, override_allow_seeded_chats=bool(allow_seeded), vectors_checked=False)


def rag_joins(rows, messages, facts):
    """Per probe: was the fact's own message injected by RAG since the last window reset, and was an echo of its value.

    own message: the user message whose text is the fact's sentence. echo: an injected message (not the own one) that
    contains the expected value. "not_run" when a turn in the range has no rag_trace line and nothing was seen.
    """
    by_key = {f.key: f for f in facts}
    own_id = {}
    for mid, (role, content) in messages.items():
        for key, f in by_key.items():
            if role == "user" and " ".join((content or "").split()) == " ".join(f.sentence.split()):
                own_id.setdefault(key, mid)
    ordered = sorted(rows, key=lambda r: _int_or_none(r.get("turn")) or 0)
    out = []
    for probe in (r for r in ordered if r.get("kind") == "probe"):
        turn = _int_or_none(probe.get("turn")) or 0
        since = 1
        for r in ordered:
            t = _int_or_none(r.get("turn")) or 0
            if t <= turn and r.get("replay_reason") and r.get("replay_kept") not in (None, ""):
                since = t
        in_range = [r for r in ordered if since <= (_int_or_none(r.get("turn")) or 0) <= turn]
        key = probe.get("fact")
        mid = own_id.get(key)
        expected = by_key[key].expected if key in by_key else ""
        own_seen, echo_seen, all_run = False, False, True
        for r in in_range:
            if r.get("rag_status") == "not_run":
                all_run = False
                continue
            ids = [] if not r.get("rag_injected_ids") else r["rag_injected_ids"].split(",")
            if mid and mid in ids:
                own_seen = True
            for other in ids:
                if other != mid and other in messages and contains_exact(messages[other][1] or "", expected):
                    echo_seen = True
        out.append({
            "fact": key,
            "probe_turn": turn,
            "since_turn": since,
            "own_message_id": mid,
            "own_message_injected": True if own_seen else ("not_run" if not all_run else False),
            "echo_injected": True if echo_seen else ("not_run" if not all_run else False),
        })
    return out


def battery_temp_c(dumpsys_battery_text):
    """Battery temperature in degrees C from `dumpsys battery` (tenths of a degree), or None."""
    m = re.search(r"temperature:\s*(-?\d+)", dumpsys_battery_text)
    return round(int(m.group(1)) / 10, 1) if m else None


def dump_ui(serial):
    """The UI XML for this moment. The old dump file is deleted first, so a failed dump gives "" (unknown), never a stale screen."""
    adb(serial, "shell", "rm", "-f", "/sdcard/jandal_ui.xml")
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/jandal_ui.xml")
    return adb(serial, "shell", "cat", "/sdcard/jandal_ui.xml")


def dump_nodes(serial):
    """Nodes from a fresh dump, or None when the dump is unknown (no file or not XML). Never a reason to tap."""
    raw = dump_ui(serial)
    try:
        ET.fromstring(raw)
    except ET.ParseError:
        return None
    return ui_nodes(raw)


def read_csv_rows(path):
    if not os.path.exists(path) or os.path.getsize(path) == 0:
        return []
    with open(path, encoding="utf8") as fh:
        return list(csv.DictReader(fh))


def run_recall(args, serial):
    if args.start_turn == 1 and os.path.exists(args.csv):
        raise SystemExit(f"start turn 1: {args.csv} already exists; not starting (use a new --csv path)")
    preflight = db_preflight(serial, args.allow_seeded_chats) if args.start_turn == 1 else None
    seed = args.run_seed if args.run_seed is not None else int(time.time())
    facts = build_facts(seed)
    fact_map = {f.key: f for f in facts}
    fact_turns = {k: (f.plant_turn, f.expected) for k, f in fact_map.items()}
    end = args.end_turn or args.total_turns
    state_dir = args.state_dir or os.path.join(os.path.dirname(os.path.abspath(args.csv)), "state")
    os.makedirs(state_dir, exist_ok=True)
    prior = [r for r in read_csv_rows(args.csv) if (_int_or_none(r.get("turn")) or 0) < args.start_turn]
    if args.start_turn > 1 and len(prior) != args.start_turn - 1:
        raise SystemExit(f"resume from turn {args.start_turn} needs rows 1..{args.start_turn - 1} in {args.csv}; found {len(prior)}")
    if args.start_turn > 1 and os.path.exists(args.csv):
        with open(args.csv, encoding="utf8") as fh:
            header = next(csv.reader(fh), [])
        if header != CSV_FIELDS:
            raise SystemExit(f"resume: the header of {args.csv} differs from CSV_FIELDS; not resuming (start a new run)")
    scheduler = Scheduler(facts, args.total_turns, asked={r["fact"]: int(r["turn"]) for r in prior if r.get("kind") == "probe"})
    tracker = tracker_from_rows(prior)
    csv_has_rows = os.path.exists(args.csv) and os.path.getsize(args.csv) > 0
    if args.start_turn == 1:
        restart_app_for_run(serial, log=lambda m: print(m, flush=True))
    app = read_app_version(adb(serial, "shell", "dumpsys", "package", PACKAGE))
    app_label = (app["version_name"] + "/" + app["version_code"]) if app["version_name"] and app["version_code"] else None
    start_path = os.path.join(state_dir, "start_state.json")
    if args.start_turn == 1:
        start_state = read_db_snapshot(serial)
        start_state.pop("messages", None)
        start_state.update(preflight)
        with open(start_path, "w", encoding="utf8") as fh:
            json.dump(start_state, fh, indent=2)
    else:
        start_state = json.load(open(start_path, encoding="utf8")) if os.path.exists(start_path) else None
    print(f"run_seed={seed} variant={args.recall_variant} start_state={start_state}", flush=True)
    error = None
    try:
        with open(args.out, "a", encoding="utf8") as out, open(args.csv, "a", newline="", encoding="utf8") as cf:
            writer = csv.DictWriter(cf, fieldnames=CSV_FIELDS)
            if not csv_has_rows:
                writer.writeheader()
            for turn in range(args.start_turn, end + 1):
                kind, key, reason = scheduler.decide(turn, tracker.first)
                if kind == "fact":
                    text = fact_map[key].sentence
                elif kind == "probe":
                    text = fact_map[key].probe
                else:
                    text = filler_text(seed, turn, args.recall_variant, args.digits)
                if kind == "probe":
                    scheduler.asked[key] = turn
                adb(serial, "logcat", "-c")
                sent_at = time.time()
                send_taps = ""  # set only once something was sent; stays empty if nothing was
                engine_load_s = ""
                if turn == 1 and args.start_turn == 1:
                    # The intent opens the chat and loads the model; the model load is timed apart from the turn.
                    engine_load_s = start_first_turn(serial, text, log=lambda m: print(m, flush=True))
                    send_taps = 1  # the intent is the send
                else:
                    send_taps = type_follow_up(serial, safe_input_text(text) if args.recall_variant != "digits" else text)
                log = wait_turn(serial, args.turn_timeout, no_generation_after=args.no_generation_after)
                f = parse_turn_log(log)
                focus_ok = focused_is_jandal(serial)
                replaced = bool(f["replay_reason"]) and f["replay_kept"] is not None
                first = tracker.update(turn, replaced, f["replay_kept"])
                reply, reply_status = "", "not_found"
                if focus_ok:
                    nodes = []
                    for _ in range(4):  # a thinking indicator on screen means the reply is still unread
                        time.sleep(3)
                        nodes = ui_nodes(dump_ui(serial))
                        if not screen_is_thinking(nodes):
                            break
                        time.sleep(5)
                    if screen_is_thinking(nodes):
                        reply_status = "thinking_on_screen"
                    else:
                        reply = assistant_reply(nodes, text) if args.recall_variant != "digits" else ""
                        reply_status = "ok" if reply else "not_found"
                plant_turn = fact_turns[key][0] if key else None
                in_window = fact_in_window(plant_turn, first) if kind == "probe" else None
                kept = [ln for ln in log.splitlines() if KEEP.search(ln)]
                out.write(f"--- turn {turn} kind={kind} sent_epoch={sent_at:.0f}\n" + "\n".join(kept) + "\n")
                out.flush()
                battery = subprocess.run(["adb", "-s", serial, "shell", "dumpsys", "battery"], capture_output=True,
                                         text=True, timeout=60).stdout
                row = {
                    "run_seed": seed, "turn": turn, "kind": kind, "fact": key or "",
                    "expected": fact_map[key].expected if key else "", "plant_turn": plant_turn if plant_turn is not None else "",
                    "probe_turn": turn if kind == "probe" else "", "probe_reason": reason or "",
                    "probe_gap": (turn - plant_turn) if kind == "probe" else "",
                    "window_first_turn": "" if first is None else first,
                    "fact_in_window": "" if in_window is None else in_window,
                    "battery_temp_c": battery_temp_c(battery),
                    "model": args.model_label, "app_version": app_label, "focus_jandal": focus_ok,
                    "reply_status": reply_status, "send_taps": send_taps, "engine_load_s": engine_load_s, "reply": reply,
                    "echo_keys": ";".join(echo_keys(reply, turn, fact_turns, key if kind == "probe" else None)),
                    "waited_s": f"{time.time() - sent_at:.0f}", "sent_epoch": f"{sent_at:.0f}",
                }
                row.update({k: v for k, v in f.items() if k not in ("battery_temp_c",)})
                row["recalled"] = (is_recalled(reply, fact_map[key].expected, [v for k, (_, v) in fact_turns.items() if k != key])
                                   if kind == "probe" else "")
                writer.writerow({k: ("" if v is None else v) for k, v in row.items()})
                cf.flush()
                print(f"turn {turn} {kind}: native={f['native_tokens']} open={f['opening_native_tokens']} reset={f['reset']} "
                      f"reply={reply_status} rag={f['rag_status']} tools={f['tool_calls'] or '-'} focus={focus_ok}", flush=True)
                if not focus_ok:
                    print(f"last exit reason: {last_exit_reason(serial)}", flush=True)
                    raise RuntimeError(f"focus left Jandal after turn {turn}; stopped (no tap made)")
                if not f["generation_logged"] and app_answered(log) and kind != "probe":
                    print(f"turn {turn}: the app answered by itself, without the model; going on", flush=True)
                elif not f["generation_logged"]:
                    raise RuntimeError(f"no generation logged for turn {turn} within {args.no_generation_after}s")
    except Exception as e:  # the score is written even after an abort
        error = f"{type(e).__name__}: {e}"
        print("STOPPED:", error, flush=True)
    end_snapshot = read_db_snapshot(serial)
    messages = end_snapshot.pop("messages", {})
    rows = read_csv_rows(args.csv)
    summary = summarise_run(rows, seed)
    summary.update({"variant": args.recall_variant, "model": args.model_label, "app": app, "stopped_by": error,
                    "start_state": start_state, "end_state": end_snapshot,
                    "rag_joins": rag_joins(rows, messages, facts)})
    with open(args.csv + ".score.json", "w", encoding="utf8") as sf:
        json.dump(summary, sf, indent=2)
    print(json.dumps(summary, indent=2), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--mode", choices=("digits", "recall"), default="digits")
    ap.add_argument("--csv", help="recall mode: per-turn CSV (a score JSON is written next to it)")
    ap.add_argument("--state-dir", default=None, help="recall mode: where start_state.json is kept (default: state/ next to --csv)")
    ap.add_argument("--recall-variant", choices=("prose", "digits"), default="prose")
    ap.add_argument("--model-label", default=None, help="recall mode: model name written to each row (not parsed from logs)")
    ap.add_argument("--start-turn", type=int, default=1, help="recall mode: first turn of this chunk (>1 types into the open chat)")
    ap.add_argument("--end-turn", type=int, default=None, help="recall mode: last turn of this chunk")
    ap.add_argument("--total-turns", type=int, default=40)
    ap.add_argument("--allow-seeded-chats", action="store_true",
                    help="recall mode: the preflight ignores the seeded 'Seed ...' chats (crowded runs only)")
    ap.add_argument("--run-seed", type=int, default=None, help="recall mode: seed for the fact values (default: time)")
    ap.add_argument("--no-generation-after", type=int, default=200, help="recall mode: stop a turn with no generation log after this many s")
    ap.add_argument("--digits", type=int, default=2050)
    ap.add_argument("--target-native", type=int, default=6900)
    ap.add_argument("--max-turns", type=int, default=8)
    ap.add_argument("--turn-timeout", type=int, default=900)
    ap.add_argument("--follow-ups", type=int, default=0, help="typed follow-ups after an intent turn 1 (same chat)")
    ap.add_argument("--follow-up-text", default="Thanks. Which digit appears most often in that number")
    args = ap.parse_args()
    serial = os.environ.get("ANDROID_SERIAL") or os.environ.get("ADB_SERIAL")
    if not serial:
        sys.exit("set ANDROID_SERIAL")
    if args.mode == "recall":
        if not args.csv:
            sys.exit("--mode recall needs --csv")
        run_recall(args, serial)
        return
    rng = random.Random(2419)
    with open(args.out, "w", encoding="utf8") as out:
        # The intent opens its own chat, so a follow-up run skips the New chat tap (it only leaves an empty row).
        if args.follow_ups == 0:
            out.write(f"new_chat_tapped={new_chat(serial)}\n")
        turns = 1 + args.follow_ups if args.follow_ups else args.max_turns
        for turn in range(1, turns + 1):
            text = "".join(rng.choice("0123456789") for _ in range(args.digits))
            adb(serial, "logcat", "-c")
            sent_at = time.time()
            if args.follow_ups and turn > 1:
                type_follow_up(serial, args.follow_up_text)
            else:
                send_text(serial, text)
            log = wait_turn(serial, args.turn_timeout)
            kept = [ln for ln in log.splitlines() if KEEP.search(ln)]
            out.write(f"--- turn {turn} digits={args.digits} sent_epoch={sent_at:.0f} waited_s={time.time() - sent_at:.0f}\n")
            out.write("\n".join(kept) + "\n")
            out.flush()
            natives = [int(m.group(1)) for m in NATIVE.finditer(log)]
            last = natives[-1] if natives else None
            print(f"turn {turn}: last native={last} kept_lines={len(kept)}", flush=True)
            if last is not None and last >= args.target_native:
                break
        out.write("--- end\n")


if __name__ == "__main__":
    main()
