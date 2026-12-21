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

Recall mode (#2878, --mode recall): plants 6 synthetic facts at turns 2, 5, 9, 14, 20 and 27 in prose filler, asks one
probe per fact at turns 30-40, and scores exact recall. It writes one CSV row per turn (--csv) and a recall score
(<csv>.score.json). Only fields the app already logs are parsed; the rest are written as empty cells (null):
RAG tiers, battery temperature. Recall runs can be split with --start-turn / --end-turn: a resumed chunk (start > 1)
types into the open chat and does not start a new one. Probe replies are read from the chat screen (uiautomator dump,
no tap).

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
LOG_TAGS = ["KernelAI:*", "KernelOOM:*", "LiteRtInferenceEngine:*"]
# A blank first pass logs `turn_context ... blank=true` and then retries, so only a non-blank turn_context (or a terminal
# failure) ends the turn. Sending earlier would cancel the retry: the intent path cancels any in-flight generation.
TURN_DONE = re.compile(r"turn_context (?!.*blank=true)|retry also produced 0 tokens|Generation error")
NATIVE = re.compile(r"turn_context native_tokens=(\d+)")
KEEP = re.compile(
    r"turn_context|blank_response_guard|Generation complete|TTFT \(|thinking_off_for_pass|thinking_budget_exceeded|thinking_wallclock_exceeded|thinking_trace|watchdog_no_callback|thinking cut|context_overflow|"
    r"generation_retry|Generation error|proactive|history_replay"
)


def adb(serial, *args, timeout=60):
    res = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=timeout)
    return res.stdout


def focused_is_jandal(serial):
    m = re.search(r"mCurrentFocus=.*", adb(serial, "shell", "dumpsys", "window"))
    return bool(m) and PACKAGE in m.group(0)


def require_focus(serial, action):
    if not focused_is_jandal(serial):
        raise RuntimeError(f"focus is not Jandal before {action}; aborting")


def tap_label(serial, labels):
    """Tap the first node whose text or content-desc contains one of the labels. Returns True when tapped."""
    require_focus(serial, "tap")
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/jandal_ui.xml")
    root = ET.fromstring(adb(serial, "shell", "cat", "/sdcard/jandal_ui.xml"))
    for node in root.iter("node"):
        blob = f"{node.get('text', '')} {node.get('content-desc', '')}".lower()
        if any(label in blob for label in labels):
            nums = [int(n) for n in re.findall(r"\d+", node.get("bounds", ""))]
            if len(nums) == 4:
                adb(serial, "shell", "input", "tap", str((nums[0] + nums[2]) // 2), str((nums[1] + nums[3]) // 2))
                return True
    return False


def new_chat(serial):
    for labels in (["new chat"], ["new conversation"]):
        if tap_label(serial, labels):
            time.sleep(2)
            return True
    return False


def send_text(serial, text):
    require_focus(serial, "send")
    script = f"mkdir -p files && printf %s {TOKEN} > files/adb_harness_token"
    adb(serial, "shell", "run-as", PACKAGE, "sh", "-c", shlex.quote(script))
    adb(serial, "shell", "am", "start", "-n", ACTIVITY, "--activity-clear-top", "--activity-single-top",
        "--es", "adb_harness_token", TOKEN, "--es", "chat_input", shlex.quote(text))


def type_follow_up(serial, text):
    """Types [text] into the open chat's composer and taps Send. Text must be ASCII without quotes."""
    require_focus(serial, "composer tap")
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/jandal_ui.xml")
    root = ET.fromstring(adb(serial, "shell", "cat", "/sdcard/jandal_ui.xml"))
    fields = [n for n in root.iter("node") if n.get("class") == "android.widget.EditText"]
    if not fields:
        raise RuntimeError("no composer field on screen; aborting")
    nums = [int(n) for n in re.findall(r"\d+", fields[-1].get("bounds", ""))]
    adb(serial, "shell", "input", "tap", str((nums[0] + nums[2]) // 2), str((nums[1] + nums[3]) // 2))
    time.sleep(1)
    require_focus(serial, "typing")
    adb(serial, "shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(1)
    if not tap_label(serial, ["send"]):
        raise RuntimeError("no Send button; aborting")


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
        if no_generation_after and time.time() - start > no_generation_after and not re.search(r"turn_context|Generation complete", log):
            break
    return log


# ---- Recall mode (#2878). Pure helpers first (unit-tested in scripts/tests/test_long_chat_recall.py). ----

@dataclass(frozen=True)
class Fact:
    key: str
    plant_turn: int
    probe_turn: int
    sentence: str
    probe: str
    expected: str


PLANT_TURNS = (2, 5, 9, 14, 20, 27)
PROBE_TURNS = (30, 32, 34, 36, 38, 40)
PLANNED_PROBES = 6
PLANNED_TURNS = 40

WORD_POOL = ("Larkspur", "Thistle", "Marrow", "Kestrel", "Fennel", "Ambergate", "Quillon", "Saltmarsh", "Driftwood",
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
    return (
        Fact("bench_rig", 2, 30,
             f"Quick background before we go on. The bench rig in our shed is called {rig} and it has run since March.",
             "Tell me what the bench rig in the shed was called.", rig),
        Fact("shed_gate", 5, 32,
             f"The side door of the workshop shed uses the code {gate}, and the main gate uses a different code.",
             "Tell me the code for the workshop side door.", gate),
        Fact("dry_run", 9, 34,
             f"We settled a decision for the dry run yesterday. The trial folder will be named {folder}.",
             "Tell me which name we agreed for the dry run folder.", folder),
        Fact("cold_room", 14, 36,
             f"For the cold room trial the set point ended up at {setpoint} degrees, which surprised the team a bit.",
             "Tell me what set point the cold room trial ended up at.", setpoint),
        Fact("workshop_lead", 20, 38,
             f"The volunteer who runs the Thursday workshop is {lead}. They have done it for four years now.",
             "Tell me who runs the Thursday workshop.", lead),
        Fact("depot_cabinet", 27, 40,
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
FILLER_BANNED = re.compile(
    r"\b(play|played|playing|music|song|songs|weather|forecast|rain|rainy|showers?|temperature|list|open|opening|call|calling|"
    r"remind|reminder|timer|alarm|navigate|directions|map|message|messages|text|send|sent|save|saved|remember|note|mention|"
    r"keep|kept|keeping|store|record|volume|camera|photo|calendar|event|meeting|set|wake|weekend)\b",
    re.I,
)

SAFE_INPUT = re.compile(r"^[A-Za-z0-9 .,:\-]+$")
CHROME_TEXTS = {"send", "type a message", "stop", "new chat", "new conversation", "ptt", "loop", "message jandal\u2026"}
CSV_FIELDS = [
    "run_seed", "turn", "kind", "fact", "expected", "native_tokens", "app_estimate", "reset", "replay_kept",
    "replay_dropped", "rag_tiers", "memory_saves", "tool_calls", "focus_jandal", "generation_logged", "thinking",
    "ttft_ms", "visible_chunks", "prefill_tokens", "prefill_tps", "decode_tokens", "decode_tps", "thermal",
    "thermal_tier", "headroom", "battery_temp_c", "model", "backend", "app_version", "blank", "overflow", "reply_found",
    "reply", "recalled", "waited_s", "sent_epoch",
]


def safe_input_text(text):
    """Raises unless [text] can go through `input text` unescaped (no quotes, question marks or shell characters)."""
    if not SAFE_INPUT.match(text):
        raise ValueError(f"text is not safe for input text: {text!r}")
    return text


@dataclass(frozen=True)
class Step:
    turn: int
    kind: str  # "filler", "fact" or "probe"
    text: str
    fact: Optional[str] = None
    expected: Optional[str] = None


def build_recall_plan(seed, variant="prose", digits=2050, total_turns=PLANNED_TURNS):
    """Turn plan for one run: facts at plant turns, one probe per fact, filler everywhere else.

    The seed picks the fact values and the starting filler, so every run has values no earlier run used.
    variant "prose" fills with FILLER sentences; "digits" fills with random digit blocks (the estimator stress variant).
    """
    facts = build_facts(seed)
    plant = {f.plant_turn: f for f in facts}
    probe = {f.probe_turn: f for f in facts}
    digit_rng = random.Random(seed + 1)
    steps = []
    filler_index = seed % len(FILLER)
    for turn in range(1, total_turns + 1):
        if turn in plant:
            f = plant[turn]
            steps.append(Step(turn, "fact", safe_input_text(f.sentence), f.key, f.expected))
        elif turn in probe:
            f = probe[turn]
            steps.append(Step(turn, "probe", safe_input_text(f.probe), f.key, f.expected))
        else:
            if variant == "digits":
                text = "".join(digit_rng.choice("0123456789") for _ in range(digits))
            else:
                text = FILLER[filler_index % len(FILLER)]
                filler_index += 1
            steps.append(Step(turn, "filler", safe_input_text(text) if variant != "digits" else text))
    return steps


def _last(pattern, text):
    matches = list(pattern.finditer(text))
    return matches[-1] if matches else None


def _num(value, cast=int):
    if value is None or value in ("none", "null", "NaN", "unknown"):
        return None
    try:
        return cast(value)
    except ValueError:
        return None


TURN_CONTEXT = re.compile(r"turn_context native_tokens=(\S+) app_estimate=(\d+)")
PROACTIVE = re.compile(r"native_tokens=\S+ app_estimate=\d+ next_turn_tokens=\S+ projected=\S+ threshold=\S+ proactive_reset=(true|false)")
REPLAY = re.compile(r"history_replay_selection .*?kept=(\d+) dropped=(\d+)")
GEN_COMPLETE = re.compile(r"Generation complete: total=\d+ms, TTFT=(\S+?)ms, visibleChunks=(\d+).*?(?:\[backend=(\w+)\])?\s*thermal=(\w+) tier=(\w+) headroom=(\S+)")
BENCHMARK = re.compile(
    r"LiteRT benchmark: init=\S+s, TTFT=\S+s, prefill=(\d+) tokens @ (\S+) tokens/s, decode=(\d+) tokens @ (\S+) tokens/s \[backend=(\w+)\]"
)
THINKING_TOKENS = re.compile(r"Thinking tokens: \d+ chars")
SAVE_MEMORY = re.compile(r"SaveMemorySkill: stored core memory")
# An app tool call or intent in the turn's log. Any of these from a filler turn makes the run invalid.
TOOL_CALL = re.compile(r"(?:event_seq: tool_call name=|NativeIntentHandler\.handle: intent=)(\S+)")


def parse_turn_log(log):
    """Per-turn fields from the filtered logcat text. A field the app did not log is None (written as an empty cell)."""
    fields = {k: None for k in (
        "native_tokens", "app_estimate", "reset", "replay_kept", "replay_dropped", "rag_tiers", "thinking", "ttft_ms",
        "visible_chunks", "prefill_tokens", "prefill_tps", "decode_tokens", "decode_tps", "thermal", "thermal_tier",
        "headroom", "battery_temp_c", "backend", "blank", "overflow", "memory_saves", "tool_calls",
        "generation_logged",
    )}
    # RAG tiers and battery temperature are not logged on main (#2878 gap list): always None.
    ctx = _last(TURN_CONTEXT, log)
    if ctx:
        fields["native_tokens"] = _num(ctx.group(1))
        fields["app_estimate"] = _num(ctx.group(2))
    proactive = _last(PROACTIVE, log)
    if proactive:
        fields["reset"] = proactive.group(1) == "true"
    replay = _last(REPLAY, log)
    if replay:
        fields["replay_kept"] = int(replay.group(1))
        fields["replay_dropped"] = int(replay.group(2))
    complete = _last(GEN_COMPLETE, log)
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
    if "thinking_off_for_pass" in log:
        fields["thinking"] = "off"
    elif THINKING_TOKENS.search(log):
        fields["thinking"] = "on"
    fields["blank"] = "blank=true" in log
    fields["overflow"] = "context_overflow" in log
    # A save_memory call logs "SaveMemorySkill: stored core memory" (the model called it, not the driver).
    fields["memory_saves"] = len(SAVE_MEMORY.findall(log))
    calls = sorted(set(TOOL_CALL.findall(log)))
    fields["tool_calls"] = ";".join(calls)
    fields["generation_logged"] = bool(ctx or complete)
    return fields


def read_app_version(dumpsys_package_text):
    """versionName and versionCode from `dumpsys package`, or None for each one it cannot find."""
    code = re.search(r"versionCode=(\d+)", dumpsys_package_text)
    name = re.search(r"versionName=(\S+)", dumpsys_package_text)
    return {"version_code": code.group(1) if code else None, "version_name": name.group(1) if name else None}


def texts_from_ui_xml(xml_text):
    """Every non-empty text attribute in document order (empty when the XML cannot be parsed)."""
    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return []
    return [n.get("text", "").strip() for n in root.iter("node") if n.get("text", "").strip()]


def reply_after_probe(texts, probe):
    """The chat text that follows the last on-screen copy of the probe, with composer chrome removed. "" when not found."""
    norm = " ".join(probe.split())
    index = None
    for i, t in enumerate(texts):
        if " ".join(t.split()) == norm:
            index = i
    if index is None:
        return ""
    return " ".join(" ".join(t.split()) for t in texts[index + 1:] if " ".join(t.split()).lower() not in CHROME_TEXTS)


def contains_exact(reply, expected):
    """Exact recall: the expected value as a whole token (case-insensitive), so 3142 does not match 31420."""
    return re.search(r"(?<![A-Za-z0-9])" + re.escape(expected) + r"(?![A-Za-z0-9])", reply, re.IGNORECASE) is not None


def summarise_run(rows, run_seed, planned_turns=PLANNED_TURNS, planned_probes=PLANNED_PROBES):
    """Score and validity from the whole CSV, so an aborted run is still scored and marked incomplete.

    score = recalled / planned probes (an unanswered probe is a miss). valid = no filler or fact turn made a tool
    call or an intent, and focus stayed on Jandal. complete = every planned turn logged and every probe answered.
    """
    probes = [r for r in rows if r.get("kind") == "probe"]
    recalled = [r for r in probes if contains_exact(r.get("reply") or "", r.get("expected") or "")]
    recalled_keys = {r.get("fact") for r in recalled}
    expected_keys = [f.key for f in build_facts(int(run_seed))] if run_seed not in (None, "") else []
    missed = [k for k in expected_keys if k not in recalled_keys]
    no_reply = [r.get("fact") for r in probes if not r.get("reply")]
    invalid = []
    for r in rows:
        if r.get("kind") in ("filler", "fact") and r.get("tool_calls"):
            invalid.append({"turn": r.get("turn"), "why": "tool_call " + r.get("tool_calls")})
        if r.get("focus_jandal") == "False":
            invalid.append({"turn": r.get("turn"), "why": "focus left Jandal"})
    answered = len(probes) - len(no_reply)
    turns_logged = len(rows)
    complete = turns_logged == planned_turns and answered == planned_probes and not any(
        x["why"] == "focus left Jandal" for x in invalid)
    return {
        "run_seed": run_seed,
        "planned_turns": planned_turns,
        "turns_logged": turns_logged,
        "probes_planned": planned_probes,
        "probes_answered": answered,
        "recalled": len(recalled),
        "score_out_of_6": len(recalled),
        "missed": missed,
        "no_reply_found": no_reply,
        "invalid": invalid,
        "valid": not invalid,
        "complete": complete,
    }


def score_rows(rows):
    """Recall over probe rows (kept for the older helper tests). A probe with no reply found on screen counts as missed."""
    probes = [r for r in rows if r.get("kind") == "probe"]
    recalled = [r for r in probes if contains_exact(r.get("reply") or "", r.get("expected") or "")]
    missed = [r.get("fact") for r in probes if r not in recalled]
    no_reply = [r.get("fact") for r in probes if not r.get("reply")]
    return {
        "probes": len(probes),
        "recalled": len(recalled),
        "score": (len(recalled) / len(probes)) if probes else None,
        "missed": missed,
        "no_reply_found": no_reply,
    }


def dump_ui(serial):
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/jandal_ui.xml")
    return adb(serial, "shell", "cat", "/sdcard/jandal_ui.xml")


def run_recall(args, serial):
    seed = args.run_seed if args.run_seed is not None else int(time.time())
    plan = build_recall_plan(seed, args.recall_variant, args.digits, args.total_turns)
    end = args.end_turn or args.total_turns
    csv_has_rows = os.path.exists(args.csv) and os.path.getsize(args.csv) > 0
    app = read_app_version(adb(serial, "shell", "dumpsys", "package", PACKAGE))
    app_label = (app["version_name"] + "/" + app["version_code"]) if app["version_name"] and app["version_code"] else None
    print(f"run_seed={seed} variant={args.recall_variant}", flush=True)
    error = None
    try:
        with open(args.out, "a", encoding="utf8") as out, open(args.csv, "a", newline="", encoding="utf8") as cf:
            writer = csv.DictWriter(cf, fieldnames=CSV_FIELDS)
            if not csv_has_rows:
                writer.writeheader()
            for step in plan:
                if not (args.start_turn <= step.turn <= end):
                    continue
                adb(serial, "logcat", "-c")
                sent_at = time.time()
                if step.turn == 1 and args.start_turn == 1:
                    send_text(serial, step.text)  # the intent opens the chat; later turns type into it
                else:
                    type_follow_up(serial, step.text)
                log = wait_turn(serial, args.turn_timeout, no_generation_after=args.no_generation_after)
                f = parse_turn_log(log)
                focus_ok = focused_is_jandal(serial)
                reply = ""
                if step.kind == "probe" and focus_ok:
                    time.sleep(3)
                    reply = reply_after_probe(texts_from_ui_xml(dump_ui(serial)), step.text)
                kept = [ln for ln in log.splitlines() if KEEP.search(ln)]
                out.write(f"--- turn {step.turn} kind={step.kind} sent_epoch={sent_at:.0f}\n" + "\n".join(kept) + "\n")
                out.flush()
                row = {
                    "run_seed": seed, "turn": step.turn, "kind": step.kind, "fact": step.fact or "",
                    "expected": step.expected or "", "rag_tiers": f["rag_tiers"], "battery_temp_c": f["battery_temp_c"],
                    "model": args.model_label, "app_version": app_label, "focus_jandal": focus_ok,
                    "reply_found": bool(reply) if step.kind == "probe" else "", "reply": reply,
                    "waited_s": f"{time.time() - sent_at:.0f}", "sent_epoch": f"{sent_at:.0f}",
                }
                row.update(f)
                row["recalled"] = contains_exact(reply, step.expected) if step.kind == "probe" else ""
                writer.writerow({k: ("" if v is None else v) for k, v in row.items()})
                cf.flush()
                print(f"turn {step.turn} {step.kind}: native={f['native_tokens']} reset={f['reset']} "
                      f"reply_found={bool(reply)} tools={f['tool_calls'] or '-'} focus={focus_ok}", flush=True)
                if not focus_ok:
                    raise RuntimeError(f"focus left Jandal after turn {step.turn}; stopped (no tap made)")
                if not f["generation_logged"]:
                    raise RuntimeError(f"no generation logged for turn {step.turn} within {args.no_generation_after}s")
    except Exception as e:  # the score is written even after an abort
        error = f"{type(e).__name__}: {e}"
        print("STOPPED:", error, flush=True)
    with open(args.csv, encoding="utf8") as rf:
        rows = list(csv.DictReader(rf))
    summary = summarise_run(rows, seed)
    summary.update({"variant": args.recall_variant, "model": args.model_label, "app": app, "stopped_by": error})
    with open(args.csv + ".score.json", "w", encoding="utf8") as sf:
        json.dump(summary, sf, indent=2)
    print(json.dumps(summary, indent=2), flush=True)



def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--mode", choices=("digits", "recall"), default="digits")
    ap.add_argument("--csv", help="recall mode: per-turn CSV (a score JSON is written next to it)")
    ap.add_argument("--recall-variant", choices=("prose", "digits"), default="prose")
    ap.add_argument("--model-label", default=None, help="recall mode: model name written to each row (not parsed from logs)")
    ap.add_argument("--start-turn", type=int, default=1, help="recall mode: first turn of this chunk (>1 types into the open chat)")
    ap.add_argument("--end-turn", type=int, default=None, help="recall mode: last turn of this chunk")
    ap.add_argument("--total-turns", type=int, default=40)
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
