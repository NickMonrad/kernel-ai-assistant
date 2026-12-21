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


def wait_turn(serial, timeout):
    deadline = time.time() + timeout
    log = ""
    while time.time() < deadline:
        time.sleep(15)
        log = adb(serial, "logcat", "-d", "-s", *LOG_TAGS, timeout=120)
        if TURN_DONE.search(log):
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


# Synthetic facts only: made-up names, numbers and decisions. Written as ordinary chat, never "remember that". Wording
# avoids keep/save/note/mention: the model calls save_memory on those (#2878 run 1 saved fact 6 that way).
# Typed through `input text`, so only letters, digits, spaces and . , : - are used (checked by safe_input_text).
FACTS = (
    Fact("bench_rig", 2, 30,
         "Quick background before we go on. The bench rig in our shed is called Larkspur Seven and it has run since March.",
         "Tell me what the bench rig in the shed was called.", "Larkspur Seven"),
    Fact("shed_gate", 5, 32,
         "The side door of the workshop shed uses the code 3142, and the main gate uses a different code.",
         "Tell me the code for the workshop side door.", "3142"),
    Fact("dry_run", 9, 34,
         "We settled a decision for the dry run yesterday. The trial folder will be named Bramble-Dry and nothing else.",
         "Tell me which name we agreed for the dry run folder.", "Bramble-Dry"),
    Fact("cold_room", 14, 36,
         "For the cold room trial the set point ended up at 2.75 degrees, which surprised the team a bit.",
         "Tell me what set point the cold room trial ended up at.", "2.75"),
    Fact("workshop_lead", 20, 38,
         "The volunteer who runs the Thursday workshop is Tobias Quillfeather. He has done it for four years now.",
         "Tell me who runs the Thursday workshop.", "Tobias Quillfeather"),
    Fact("depot_cabinet", 27, 40,
         "The spare key cabinet at the depot uses the code 60218. The handover is next month.",
         "Tell me the code for the spare key cabinet at the depot.", "60218"),
)

# Prose filler: ordinary chat, with no phone actions (alarms, reminders, calls, messages, lists) and no memory saves.
FILLER = (
    "I have been reading about how old stone bridges shed wind loads, and the trade between stiffness and flexibility is more interesting than I expected.",
    "Honestly the weather has been strange this week, warm in the morning and then a cold wind by late afternoon, so I end up changing layers.",
    "Could you explain in plain words why bread rises better in a warm kitchen than in a cold one, and what the yeast is actually doing.",
    "My neighbour fixed his fence over the weekend using old cedar palings, and it looks much better than the cheap pine I used last year.",
    "When you write a short story, how do you decide how much to show the reader and how much to leave to their imagination.",
    "I went for a long walk along the harbour and watched the tide go out, which always makes me think about how slowly the coast changes.",
    "What is a good way to start learning the basics of birdwatching without buying a lot of expensive gear at the beginning.",
    "The old radio in the kitchen still works if you wait for it to warm up, though the dial is a bit crackly now and it hums in the afternoon.",
    "Can you give me a simple way to think about the difference between a process and a thread when someone explains it to a new programmer.",
    "I finally finished that jigsaw of a lighthouse, but two pieces from the sky were missing so the corner stayed empty for a week.",
    "Some people say cast iron pans get better with use, but I think that only works if you dry them well and do not soak them for long.",
    "The museum exhibit on early clocks was lovely, especially the brass escapement models that you could watch ticking through the glass.",
    "Do you think a small garden can feed a family of four in summer if the soil is poor, or is it better to buy most of the vegetables.",
    "My train was delayed by twenty minutes near the river, so I read a whole chapter of a book about river deltas and their shifting channels.",
    "I am trying to understand why some bridges sway in the wind but do not fall, and whether damping devices make a large difference in practice.",
    "The cafe down the road changed its coffee beans again, and the new ones have a sharper citrus flavour that takes some getting used to.",
    "How do ocean currents affect the climate of coastal towns, and why do some towns on the same latitude feel so different in winter.",
    "We spent the evening talking about old films, the way lighting was done before digital cameras, and how the grain gave them a warm look.",
    "I have been meaning to repaint the back porch but the weather never cooperates, so the timber has gone grey and the paint peels in strips.",
    "What makes a good opening line in an essay, and is it better to start with a question or with a plain statement of the main point.",
    "The kids built a small raft from driftwood and it floated for almost a minute before the rope came loose and it drifted out to sea.",
    "I read that octopuses can taste with their arms, which sounds unlikely, but the research on their nerve endings is quite detailed.",
    "Walking through the old market this morning, I noticed how the stalls have shifted over the years and how few of the original traders remain.",
    "Explain how a heat pump moves warmth from outside air into a house, even when it is quite cold outside in the middle of winter.",
    "The hills behind the town were green after the rain, and the streams were running fast enough that the footbridge felt a little shaky underfoot.",
    "Is it worth learning a second instrument if you already play the guitar well, or would it be better to go deeper with the first one.",
    "The bakery on the corner has started opening earlier on weekends, which is handy when you want fresh bread before the rest of the street wakes up.",
    "I was thinking about how libraries used to be the main place to find information, and how that role has changed in the last twenty years.",
    "A friend asked me how to care for a young fig tree in a pot, so I explained watering, sunlight and when to repot it in the spring.",
    "The sea fog came in around noon and the whole harbour went quiet, with only the sound of the gulls and the slow knock of the moored boats.",
)

SAFE_INPUT = re.compile(r"^[A-Za-z0-9 .,:\-]+$")
CHROME_TEXTS = {"send", "type a message", "stop", "new chat", "new conversation", "ptt", "loop", "message jandal\u2026"}
CSV_FIELDS = [
    "turn", "kind", "fact", "expected", "native_tokens", "app_estimate", "reset", "replay_kept", "replay_dropped",
    "rag_tiers", "memory_saves", "thinking", "ttft_ms", "prefill_tokens", "prefill_tps", "decode_tokens", "decode_tps", "thermal",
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


def build_recall_plan(variant="prose", digits=2050, rng=None, total_turns=40):
    """Turn plan: facts at plant turns, one probe per fact at probe turns, filler everywhere else.

    variant "prose" fills with FILLER sentences; "digits" fills with random digit blocks (the estimator stress variant).
    """
    rng = rng or random.Random(2878)
    plant = {f.plant_turn: f for f in FACTS}
    probe = {f.probe_turn: f for f in FACTS}
    steps = []
    filler_index = 0
    for turn in range(1, total_turns + 1):
        if turn in plant:
            f = plant[turn]
            steps.append(Step(turn, "fact", safe_input_text(f.sentence), f.key, f.expected))
        elif turn in probe:
            f = probe[turn]
            steps.append(Step(turn, "probe", safe_input_text(f.probe), f.key, f.expected))
        else:
            if variant == "digits":
                text = "".join(rng.choice("0123456789") for _ in range(digits))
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
GEN_COMPLETE = re.compile(r"Generation complete: total=\d+ms, TTFT=(\S+?)ms.*?(?:\[backend=(\w+)\])?\s*thermal=(\w+) tier=(\w+) headroom=(\S+)")
BENCHMARK = re.compile(
    r"LiteRT benchmark: init=\S+s, TTFT=\S+s, prefill=(\d+) tokens @ (\S+) tokens/s, decode=(\d+) tokens @ (\S+) tokens/s \[backend=(\w+)\]"
)
THINKING_TOKENS = re.compile(r"Thinking tokens: \d+ chars")
SAVE_MEMORY = re.compile(r"SaveMemorySkill: stored core memory")


def parse_turn_log(log):
    """Per-turn fields from the filtered logcat text. A field the app did not log is None (written as an empty cell)."""
    fields = {k: None for k in (
        "native_tokens", "app_estimate", "reset", "replay_kept", "replay_dropped", "rag_tiers", "thinking", "ttft_ms",
        "prefill_tokens", "prefill_tps", "decode_tokens", "decode_tps", "thermal", "thermal_tier", "headroom",
        "battery_temp_c", "backend", "blank", "overflow", "memory_saves",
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
        fields["ttft_ms"] = _num(complete.group(1))
        fields["backend"] = complete.group(2)
        fields["thermal"] = complete.group(3)
        fields["thermal_tier"] = complete.group(4)
        fields["headroom"] = _num(complete.group(5), float)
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
    # A save_memory call logs "SaveMemorySkill: stored core memory" (the model called it, not the driver).
    fields["memory_saves"] = len(SAVE_MEMORY.findall(log))
    fields["blank"] = "blank=true" in log
    fields["overflow"] = "context_overflow" in log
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


def score_rows(rows):
    """Recall over probe rows. A probe with no reply found on screen counts as missed."""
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


def run_recall(args, serial):
    plan = build_recall_plan(args.recall_variant, args.digits, random.Random(2878), args.total_turns)
    end = args.end_turn or args.total_turns
    csv_has_rows = os.path.exists(args.csv) and os.path.getsize(args.csv) > 0
    app = read_app_version(adb(serial, "shell", "dumpsys", "package", PACKAGE))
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
            log = wait_turn(serial, args.turn_timeout)
            reply = ""
            if step.kind == "probe":
                time.sleep(3)
                reply = reply_after_probe(texts_from_ui_xml(dump_ui(serial)), step.text)
            kept = [ln for ln in log.splitlines() if KEEP.search(ln)]
            out.write(f"--- turn {step.turn} kind={step.kind} sent_epoch={sent_at:.0f}\n" + "\n".join(kept) + "\n")
            out.flush()
            f = parse_turn_log(log)
            row = {
                "turn": step.turn, "kind": step.kind, "fact": step.fact or "", "expected": step.expected or "",
                "rag_tiers": f["rag_tiers"], "battery_temp_c": f["battery_temp_c"],
                "model": args.model_label, "app_version": app["version_name"] + "/" + app["version_code"]
                if app["version_name"] and app["version_code"] else None,
                "reply_found": bool(reply) if step.kind == "probe" else "",
                "reply": reply, "waited_s": f"{time.time() - sent_at:.0f}", "sent_epoch": f"{sent_at:.0f}",
            }
            row.update({k: v for k, v in f.items() if k not in row})
            row["recalled"] = contains_exact(reply, step.expected) if step.kind == "probe" else ""
            writer.writerow({k: ("" if v is None else v) for k, v in row.items()})
            cf.flush()
            print(f"turn {step.turn} {step.kind}: native={f['native_tokens']} reset={f['reset']} reply_found={bool(reply)}", flush=True)
    with open(args.csv, encoding="utf8") as rf:
        rows = list(csv.DictReader(rf))
    summary = score_rows(rows)
    summary["turns_logged"] = len(rows)
    summary["variant"] = args.recall_variant
    summary["model"] = args.model_label
    summary["app"] = app
    with open(args.csv + ".score.json", "w", encoding="utf8") as sf:
        json.dump(summary, sf, indent=2)
    print(json.dumps(summary, indent=2), flush=True)


def dump_ui(serial):
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/jandal_ui.xml")
    return adb(serial, "shell", "cat", "/sdcard/jandal_ui.xml")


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
