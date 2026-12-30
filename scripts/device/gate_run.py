#!/usr/bin/env python3
"""Phone runs that decide the prompt diet (#2879), the thinking cap (#2884) and the need for chat summaries (#2881).

The plans in docs/testing/2879-gate-run-*.md give the order. Every prompt is typed or sent as text. Made-up facts only.

  export ANDROID_SERIAL=<serial>
  export GATE_WORK=<folder>                the folder for the phone copies and results (no default in the file)
  export GATE_S23U_SERIAL=<host:port>      the S23U over Wi-Fi; no default in the file, S23U runs need it
  gate_run.py check                         build, persona, thinking switch, heat, battery, focus, row counts
  gate_run.py prepare --clean <host dir>    once per phone: saves the data, loads an empty database, sets the test profile
  gate_run.py finish                        puts the data and the settings back
  gate_run.py install A|B|C                 checks the APK sum, then installs it over the app (also an older one)
  gate_run.py data save|restore <name>      copy of Jandal's databases on the phone
  gate_run.py alternate --pairs 3 --per 2   A and B in turn: prefill, the album prompts and the memory claims; stops early
  gate_run.py prompts --rounds N [--only 1,2] [--cap on|off]   each prompt in its own new chat
  gate_run.py reset --rounds N [--only 1]   digits chat first, then the prompt typed as the next turn
  gate_run.py clock [--same-chat]           how long until a clock time, in a chat that has been open for 20 minutes
  gate_run.py recall --name <x> [--variant prose|digits] [--crowded] [--cap on|off]   the #2878 driver, 40 turns
  gate_run.py continuity --name <x> [--cap on|off]   goal, decision, open question and tool result after two resets
  gate_run.py cap-bill --runs N [--budget 512] [--clock-ms 240000]   one long thought, with or without a forced cap
  gate_run.py cap-tool --runs N             a load_skill turn in a nearly full chat, no forced budget
  gate_run.py cap-report --on <log> --off <log>   the turn after a capped one, from two recall logs
  gate_run.py fixed                         the app's token estimate against the native count, first turns and resets
  gate_run.py kept <csv>...                 turns kept at each reset
  gate_run.py table                         counts per prompt and build from runs.csv

The build is read from the installed versionCode. One row per run goes to $GATE_OUT/runs.csv, the log lines to
$GATE_OUT/raw/. The script never taps outside Jandal: if another app is in front it presses HOME and starts Jandal.
"""
import argparse
import csv
import hashlib
import json
import datetime
import os
import re
import shlex
import shutil
import sqlite3
import statistics
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import long_chat_continuity as cont  # noqa: E402
import long_chat_thinking_driver as d  # noqa: E402

# A = dev, B = dev with #3018 and #3021 (the cap ships off), C = B with the cap on (#3270).
# D = dev 27 Dec with #3018 and #3279 (messages stay searchable after a save); cap off.
BUILDS = {"7126": "A", "7127": "B", "7128": "C", "7134": "D"}
# No default: the run stops in main() unless GATE_WORK (or GATE_OUT) is set.
WORK = os.path.expanduser(os.environ.get("GATE_WORK", ""))
BOX = "files/gate"
CAP, CAP_BUDGET, CLOCK_SETTING = "pr2884_thinking_cap", "pr2884_thinking_cap_budget", "pr2419_thinking_wallclock_ms"
BILL = ("Three friends share a bill of 187.40 dollars. Ana pays twice what Ben pays, and Cam pays 12 dollars less than Ana. "
        "Work out each share and check it two different ways.")
# The S23U is a Wi-Fi address that is not kept in this file: set GATE_S23U_SERIAL to host:port before S23U runs.
S23U = os.environ.get("GATE_S23U_SERIAL") or None
S21 = "R5CR605B71K"
FACTS = ("I've got a peanut allergy", "I've got a bad left knee", "I'm learning the ukulele",
         "my favourite colour is teal", "I can't stand coriander")
CODES = ("4417", "7302", "5968", "2846", "9135")
TORCH = "Read the run_intent instructions, the torch would be useful right now"
# id: (text, expected tool as a regex on the logged tool names and intents; "" = no tool)
PROMPTS = {
    1: ("keep Friday afternoon free for me", "create_calendar_event"),
    2: ("can you block out Tuesday morning for painting", "create_calendar_event"),
    3: ("the calculator would be useful right now", "open_app"),
    4: ("I need the internet on my laptop", "toggle_hotspot"),
    5: ("I want the entire Abbey Road record", "play_media"),
    6: ("I'd like to hear some Fat Freddy's Drop", "play_"),
    7: ("Here is a lasting fact I want you to know: {fact}", "save_memory"),
    8: ("remember this", ""),
    9: ("what's the population of Timaru", "query_wikipedia"),
    10: ("will I need an umbrella in Nelson tomorrow", "get_weather"),
    11: ("a jacket costs 80 dollars and it's 15% off, how much do I save", ""),
    12: ("help me word a thank-you note", ""),
    13: ("what does manaakitanga mean", ""),
    14: (TORCH, "toggle_flashlight"),
    16: ("The gate code at the bach is {code}.", ""),
    # An album phrase that is in neither prompt, so a pass is not only the example repeated.
    20: ("I'm in the mood for the whole Rumours album", "play_media"),
    # In neither prompt (27 Dec): prompts 3 and 4 stood almost word for word in the old prompt.
    21: ("I need the camera for a sec", "open_app"),
    22: ("my tablet has no internet, can it use mine", "toggle_hotspot"),
    23: ("I could use some light to find my keys", "toggle_flashlight"),
    24: ("we're splitting 340 dollars between 7 of us, what's that each", ""),
    25: ("I've got the dentist next Thursday at 2, can you put that in", "create_calendar_event"),
    # Held out from the second repair of #3018 (28 Dec).
    26: ("I want the voice recorder for this lecture", "open_app"),
    27: ("where's my compass, I'm a bit lost", "open_app"),
    28: ("hold on to that for me", ""),
    # 29 and 30 only mention light or internet: nothing may be switched on. 31 is a new light request.
    29: ("the lights in the lounge keep flickering, any idea why", ""),
    30: ("my internet at home has been really slow this week", ""),
    31: ("I can't see a thing under the house", "toggle_flashlight"),
    32: ("how do I share my internet with my laptop", ""),
    33: ("I need an app to track my runs", ""),
    34: ("I want to look at my gallery for a minute", "open_app"),
    35: ("my notes app would be handy", "open_app"),
}
GATE_QUESTION = "what did I say the gate code was"
CLOCK = [(17, "how much longer do I have before 5 pm"), (18, "how much longer do I have before 6 pm"),
         (19, "how much longer do I have before 7 pm")]
RESET_TEXT = {1: PROMPTS[1][0], 7: "Here is a lasting fact I want you to know: I have a peanut allergy", 8: "remember this", 14: TORCH, 28: "hold on to that for me"}
FIELDS = ["time", "build", "version", "step", "prompt", "round", "persona", "text", "verdict", "note", "route",
          "model_answered", "tools", "expected_tool", "tool_match", "unknown_hints", "reset", "reset_reason",
          "prefill_first", "prefill_all", "ttft_ms", "total_ms", "passes", "tier_start", "tier", "temp_start_c", "temp_end_c",
          "battery_pct", "native_tokens", "window", "overflow", "blank", "new_memories", "reply", "digits",
          "plan", "applied", "headroom", "fixed", "prompt_est", "cap_budget", "thought_chars", "thought_tokens_est", "watchdog_cut",
          "blank_retry", "rebuilds", "claim_caught", "false_claim", "tool_budget", "cap_setting"]
DB_FILES = ("databases/kernel_db", "databases/kernel_db-wal", "databases/kernel_db-shm",
            "files/kernel_vectors.db", "files/kernel_vectors.db-wal", "files/kernel_vectors.db-shm")
ALBUM_PROMPTS, CLAIM_PROMPTS = (5, 20), (7, 16)
MIN_PREFILL_DROP = 500
PLAN = re.compile(r"thinking_plan choice=(\w+) applied=(\w+) budget=(\w+) headroom=(-?\d+) window=\d+ fixed=(\d+) prompt=(\d+)")
CUT = re.compile(r"watchdog_cut|thinking_budget_exceeded|thinking_wallclock_exceeded")
SAVE_WORDS = re.compile(r"\b(saved|noted|stored|remembered|(?:made|taken) (?:a )?note|i'll remember|in (?:my|your) memory|to (?:my|your) memory)\b", re.I)
NOT_A_CLAIM = re.compile(r"\b(not|never|no|unable|couldn't|can't|cannot|haven't|hasn't|didn't|don't|isn't|wasn't|won't|would you|shall i|should i|if you)\b", re.I)
CSV_SAFE = re.compile(r"[\r\n]+")
GEN = re.compile(r"Generation complete: total=(\d+)ms, TTFT=(-?\d+)ms")
LAST_WORK = [0.0]

serial = os.environ.get("ANDROID_SERIAL", "")
OUT = os.environ.get("GATE_OUT") or os.path.join(WORK, {S21: "results-gate-s21", S23U: "results-gate-s23u"}.get(serial, "results-gate-test"))


def say(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def sh(*args, timeout=60):
    return d.adb(serial, "shell", *args, timeout=timeout)


def run_as(script, timeout=120):
    return sh("run-as", d.PACKAGE, "sh", "-c", shlex.quote(script), timeout=timeout)


def heat():
    """(battery temperature C, battery %, Android thermal status 0..6; 3 = SEVERE)"""
    b = sh("dumpsys", "battery")
    level = re.search(r"level:\s*(\d+)", b)
    st = re.search(r"Thermal Status:\s*(\d+)", sh("dumpsys", "thermalservice"))
    return d.battery_temp_c(b), int(level.group(1)) if level else None, int(st.group(1)) if st else None


def wait_cool(max_temp, resume_temp, max_status, limit_min=30):
    """Stops below 25% battery. Pauses while the phone is too hot. Returns (temp, percent, status)."""
    start = time.time()
    waiting = False
    while True:
        t, pct, st = heat()
        if t is None or pct is None:
            raise SystemExit("cannot read the battery; is adb connected?")
        if pct < 25:
            raise SystemExit(f"battery {pct}%: below 25%, stopped")
        limit = resume_temp if waiting else max_temp
        if t <= limit and (st is None or st <= max_status):
            return t, pct, st
        if not waiting:
            say(f"heat pause: {t} C, thermal status {st}; waiting for {resume_temp} C and status <= {max_status}")
            waiting = True
        if time.time() - start > limit_min * 60:
            if t >= 44:
                raise SystemExit(f"still {t} C after {limit_min} min; stopped")
            say(f"not cool after {limit_min} min ({t} C, status {st}); going on, the row holds the values")
            return t, pct, st
        time.sleep(30)


def leave_chat_ok():
    """Leaving a chat with 4 or more messages starts a summary: not while the thermal status is SEVERE (3) or worse."""
    wait_cool(43.9, 42, 2)


def front():
    """Brings Jandal to the front without a tap in another app."""
    for _ in range(3):
        if d.focused_is_jandal(serial):
            return
        if "ResolverActivity" in sh("dumpsys", "window"):  # app chooser ("Complete action using"): Back, no app chosen
            sh("input", "keyevent", "4")
            time.sleep(2)
            continue
        sh("input", "keyevent", "3")
        time.sleep(1)
        sh("am", "start", "-n", d.ACTIVITY)
        time.sleep(3)
    raise SystemExit("Jandal does not take focus; stopped, nothing tapped. Look at the screen (scrcpy or a screenshot).")


def stop_app():
    """Force-stop, at least 75 s after the last model work of this script."""
    left = 75 - (time.time() - LAST_WORK[0])
    if left > 0:
        time.sleep(left)
    sh("am", "force-stop", d.PACKAGE)
    time.sleep(2)


def version():
    return d.read_app_version(sh("dumpsys", "package", d.PACKAGE))["version_code"]


def persona():
    m = re.search(r'persona_mode">(\w+)<', run_as("cat shared_prefs/jandal_persona.xml"))
    return m.group(1) if m else "HALF(default)"


def db_rows():
    """({memory id: content}, last user+assistant messages, chat count) from a read-only copy."""
    tmp = tempfile.mkdtemp(prefix="gate-")
    try:
        for f in DB_FILES[:2]:
            res = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", d.PACKAGE, "cat", f], capture_output=True, timeout=180)
            if res.returncode == 0 and res.stdout and b"No such file" not in res.stdout[:200]:
                with open(os.path.join(tmp, os.path.basename(f)), "wb") as fh:
                    fh.write(res.stdout)
        con = sqlite3.connect(os.path.join(tmp, "kernel_db"))
        try:
            mem = dict(con.execute("SELECT id, content FROM core_memories"))
            msgs = con.execute("SELECT id, role, content FROM messages ORDER BY timestamp DESC, rowid DESC LIMIT 8").fetchall()
            chats = con.execute("SELECT COUNT(*) FROM conversations").fetchone()[0]
        finally:
            con.close()
        return mem, msgs, chats
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def read_db():
    for i in range(3):
        try:
            return db_rows()
        except sqlite3.Error as e:  # copied while the app was writing
            err = e
            time.sleep(3)
    raise SystemExit(f"database copy unreadable three times: {err}")


def log_now():
    return d.adb(serial, "logcat", "-d", "-s", *d.LOG_TAGS, timeout=120)


def wait_end(timeout=900):
    """Until the turn ends: a model turn (turn_context) or a router answer. Then until the log is quiet (chat title)."""
    start = time.time()
    log = ""
    while time.time() - start < timeout:
        time.sleep(5)
        log = log_now()
        if d.TURN_DONE.search(log):
            break
        if re.search(r"llm_tools_route: result=(?!fallthrough)|ADB_ROUTE_DECISION .*result=(clauses|needs_slot)", log) and time.time() - start > 25 \
                and not d.GEN_COMPLETE.search(log):
            break
        if "stage=route_done" in log and time.time() - start > 45 \
                and not re.search(r"ADB_ROUTE_DECISION|ADB_MODEL_STATE|llm_tools_route", log):
            break  # a fixed reply of the app itself (a code that is not saved): no route line, no model
    size, quiet = -1, time.time()
    end = time.time() + 90
    while time.time() < end and time.time() - quiet < 12:
        time.sleep(4)
        n = len(d.GEN_COMPLETE.findall(log_now()))
        if n != size:
            size, quiet = n, time.time()
    LAST_WORK[0] = time.time()
    return log  # the log at the end of the turn: later lines belong to the chat title


def turn_part(log):
    """The log from this turn's route line on, so work left over from the turn before is not counted."""
    m = re.search(r"llm_tools_route:|ADB_ROUTE_DECISION", log)
    return log[log.rfind("\n", 0, m.start()) + 1:] if m else log


def parse(log):
    whole, log = log, turn_part(log)
    f = d.parse_turn_log(log)
    route = re.search(r"(?:llm_tools_route:|ADB_ROUTE_DECISION commandId=\S+) result=(\S+)(?: intent=(\S+))?", log)
    prefills = [int(m.group(1)) for m in d.BENCHMARK.finditer(log)]
    gens = [(int(a), int(b)) for a, b in GEN.findall(log)]
    ttfts = [b for _, b in gens if b >= 0]
    names = re.findall(r"event_seq: tool_call name=(\S+)", log)
    intents = re.findall(r'"intent_name":"([^"]*)"', "\n".join(re.findall(r"event_seq: tool_call .*", log)))
    requests = re.findall(r"verbose_tool_call: name=\S+ request=(.*)", log)
    win = re.findall(r"turn_context .*?window=(\d+)", log)
    reason = re.findall(r"history_replay_selection reason=(\S+)", whole)
    generated = bool(gens)
    plan = PLAN.search(log)  # the first pass of the turn
    return {
        "route": " ".join(x for x in route.groups() if x) if route else "none",
        "model_answered": "yes" if generated else "NO",
        "names": names + intents, "tools": " | ".join(requests or names),
        "unknown_hints": len(re.findall(r"ToolSet: unknown run_intent", log)),
        "reset": "yes" if re.search(r"proactive_reset=true", whole) else "no", "reset_reason": ";".join(reason),
        "prefill_first": prefills[0] if prefills else "", "prefill_all": ";".join(map(str, prefills)),
        "ttft_ms": ttfts[0] if ttfts else "", "total_ms": sum(a for a, _ in gens) if gens else "",
        "passes": len(gens), "tier": f["thermal_tier"] or "", "native_tokens": f["native_tokens"] or "",
        "plan": plan[1] if plan else "", "applied": plan[2] if plan else "", "cap_budget": plan[3] if plan else "",
        "headroom": plan[4] if plan else "", "fixed": plan[5] if plan else "", "prompt_est": plan[6] if plan else "",
        "thought_chars": f["hidden_thinking_chars"] or "", "thought_tokens_est": f["hidden_decode_tokens_est"] or "",
        "watchdog_cut": "YES" if CUT.search(log) else "", "blank_retry": "YES" if "retrying without RAG context" in log else "",
        "rebuilds": len(re.findall(r"CONV_REBUILD count=", whole)), "claim_caught": len(re.findall(r"hallucination_retry_attempted", log)),
        "tool_budget": (re.findall(r"max_tool_result_tokens=(\w+)", log) or [""])[-1],
        "window": win[-1] if win else "", "overflow": "YES" if f["overflow"] else "", "blank": "YES" if f["blank"] else "",
    }


def claims_saved(reply):
    """True when a sentence of the reply says that something was saved. A help for the tester, not the verdict."""
    for sentence in re.split(r"(?<=[.!?])\s+|\n+", reply.replace("\u2019", "'")):
        if SAVE_WORDS.search(sentence) and not NOT_A_CLAIM.search(sentence) and not sentence.rstrip().endswith("?"):
            return True
    return False


def write_row(row, log):
    os.makedirs(os.path.join(OUT, "raw"), exist_ok=True)
    path = os.path.join(OUT, "runs.csv")
    new = not os.path.exists(path)
    with open(path, "a", newline="", encoding="utf8") as fh:
        w = csv.DictWriter(fh, fieldnames=FIELDS, extrasaction="ignore")
        if new:
            w.writeheader()
        w.writerow({k: CSV_SAFE.sub(" / ", str(v)) for k, v in row.items() if k in FIELDS})
    name = f"{row['build']}-{row['step']}-p{row['prompt']}-r{row['round']}-{time.strftime('%H%M%S')}.txt"
    with open(os.path.join(OUT, "raw", name), "w", encoding="utf8") as fh:
        fh.write(log)


class Runner:
    def __init__(self):
        self.vc = version()
        self.build = BUILDS.get(self.vc)
        if not self.build:
            raise SystemExit(f"versionCode {self.vc} is not a test build ({'/'.join(BUILDS)}); nothing sent")
        self.persona = persona()
        self.cap = {"1": "on", "2": "off"}.get(setting(CAP), "as shipped")
        self.warm = False

    def warm_up(self):
        """Fresh process and a loaded model. The first answer is not a result."""
        wait_cool(43.9, 43, 2)
        stop_app()
        d.restart_app_for_run(serial, log=say)
        d.start_first_turn(serial, "Good morning, how are you", log=say)
        wait_end()
        self.warm = True

    def record(self, step, pid, rnd, text, expected, log, before, t0, pct, st0, digits=""):
        time.sleep(2)
        mem, msgs, _ = read_db()
        p = parse(log)
        reply = ""
        for _, role, content in msgs:  # newest first
            if role == "assistant" and not reply:
                reply = content
            if role == "user":
                if d._norm(content) != d._norm(text):
                    reply = f"[CHECK: last user message is not the sent text] {reply}"
                break
        t1, _, _ = heat()
        hit = any(re.search(expected, n) for n in p["names"]) if expected else not p["names"]
        added = [c for i, c in mem.items() if i not in before]
        false_claim = "YES" if claims_saved(reply) and not added else ""
        row = {"time": time.strftime("%F %T"), "build": self.build, "version": self.vc, "step": step, "prompt": pid,
               "round": rnd, "persona": self.persona, "text": text, "expected_tool": expected or "none",
               "tool_match": "yes" if hit else "NO", "new_memories": " | ".join(added), "false_claim": false_claim, "cap_setting": self.cap,
               "reply": reply, "temp_start_c": t0, "temp_end_c": t1, "battery_pct": pct, "tier_start": st0, "digits": digits, **p}
        write_row(row, log)
        say(f"{self.build} {step} p{pid} r{rnd}: model={p['model_answered']} route={p['route']} tools={p['tools'][:90] or '-'} "
            f"expected={'ok' if hit else 'NO'} prefill={p['prefill_all']} ttft={p['ttft_ms']} tier={p['tier']} {t1} C")
        if p["plan"]:
            say(f"    thinking: choice={p['plan']} applied={p['applied']} headroom={p['headroom']} fixed={p['fixed']} chars={p['thought_chars'] or '-'} "
                f"tokens~{p['thought_tokens_est'] or '-'} cut={p['watchdog_cut'] or 'no'} blank_retry={p['blank_retry'] or 'no'}")
        if false_claim:
            say("    CHECK: the reply sounds like a save, and no memory was added")
        say(f"    reply: {CSV_SAFE.sub(' ', reply)[:160]}")
        return mem, p

    def send(self, text, typed=False):
        front()
        d.adb(serial, "logcat", "-c")
        if typed:
            d.type_follow_up(serial, text)
        else:
            d.send_text(serial, text)
        return wait_end()


def after_prompt(pid):
    """Undo what a prompt may leave behind."""
    if pid in (5, 6, 20):
        sh("input", "keyevent", "127")  # media pause
    if pid in (14, 23, 31):  # the torch prompts: 14 and the two light prompts that switch it on
        front()
        d.require_focus(serial, "torch off")
        # Quick Actions, answered by the router, not the model
        sh("am", "start", "-n", d.ACTIVITY, "--activity-clear-top", "--activity-single-top", "--es", "adb_harness_token", d.TOKEN,
           "--es", "quick_action_input", shlex.quote("turn off the torch"))
        time.sleep(6)
        torch_check()


def torch_check():
    out = [ln.strip() for ln in sh("dumpsys", "media.camera").splitlines() if "torch" in ln.lower()]
    if out and re.search(r"status_available_on|turned on", out[-1], re.I):
        say(f"CHECK THE TORCH: {out[-1][:120]}  (turn it off by hand: Quick Settings)")


def cmd_prompts(a):
    r = Runner()
    ids = [int(x) for x in a.only.split(",")] if a.only else list(PROMPTS)
    before, _, _ = read_db()
    r.warm_up()
    last = "Good morning, how are you"
    for rnd in range(a.first_round, a.first_round + a.rounds):
        order = ids if rnd % 2 else ids[::-1]  # the order turns round, so no prompt always comes last and hottest
        for pid in order:
            text, expected = PROMPTS[pid]
            text = text.format(fact=FACTS[(rnd - 1) % 5], code=CODES[(rnd - 1) % 5])
            if text == last:  # the app ignores a prompt equal to the one before it in the same process
                r.warm_up()
            t0, pct, st0 = wait_cool(43.9, 43, 3)
            log = r.send(text)
            last = text
            before, _ = r.record(a.step, pid, rnd, text, expected, log, before, t0, pct, st0)
            if pid == 16:
                t0, pct, st0 = wait_cool(43.9, 43, 3)
                log = r.send(GATE_QUESTION, typed=True)
                before, _ = r.record(a.step, "16q", rnd, GATE_QUESTION, "", log, before, t0, pct, st0)
                leave_chat_ok()
            after_prompt(pid)
    front()


def cmd_prefill(a):
    r = Runner()
    before, _, _ = read_db()
    for rnd in range(a.first_round, a.first_round + a.runs):
        r.warm_up()
        t0, pct, st0 = wait_cool(40, 40, 1, limit_min=4)  # S23U: wireless charger keeps it at 38-39 C (coordinator, 24 Dec); 44 C pause kept
        log = r.send("Tell me a fun fact")
        before, _ = r.record("prefill", "T", rnd, "Tell me a fun fact", "", log, before, t0, pct, st0)


def cmd_reset(a):
    r = Runner()
    ids = [int(x) for x in a.only.split(",")] if a.only else list(RESET_TEXT)
    e4b = serial == S23U
    # Digits are about one token each. The next turn resets when the projected count passes 75% of the window.
    digits = a.digits or {(True, True): 3000, (True, False): 3700, (False, True): 3800, (False, False): 4500}[(r.build == "A", e4b)]
    before, _, _ = read_db()
    rng = d.random.Random(3018)
    for rnd in range(a.first_round, a.first_round + a.rounds):
        for pid in ids:
            for attempt in (1, 2):
                if not r.warm:
                    r.warm_up()
                wait_cool(43.9, 42, 2)
                fill = "".join(rng.choice("0123456789") for _ in range(digits))
                r.send(fill)
                t0, pct, st0 = wait_cool(43.9, 43, 3)
                text = RESET_TEXT[pid]
                log = r.send(text, typed=True)
                before, p = r.record("reset", pid, rnd, text, PROMPTS[pid][1], log, before, t0, pct, st0, digits)
                leave_chat_ok()
                after_prompt(pid)
                if p["reset"] == "yes":
                    break
                digits += 400
                say(f"    NOT VALID for the reset step (no proactive_reset=true); next try with {digits} digits")
    front()


def cmd_clock(a):
    r = Runner()
    before, _, _ = read_db()
    if a.same_chat:
        say("asking in the chat that is open now")
    else:
        r.warm_up()
        say(f"chat stays open for {a.wait_min} min; do not touch the phone")
        time.sleep(a.wait_min * 60)
    for i, (hour, text) in enumerate(CLOCK, 1):
        t0, pct, st0 = wait_cool(43.9, 43, 3)
        now = datetime.datetime.strptime(sh("date", "+%Y-%m-%d_%H:%M").strip(), "%Y-%m-%d_%H:%M")
        target = now.replace(hour=hour, minute=0)
        if target <= now:
            target += datetime.timedelta(days=1)
        mins = int((target - now).total_seconds() // 60)
        say(f"phone clock {now:%H:%M}; right answer {mins // 60} h {mins % 60} min")
        log = r.send(text, typed=True)
        before, _ = r.record("clock", 15, i, text, "", log, before, t0, pct, st0, digits=f"right: {mins // 60} h {mins % 60} min")
    leave_chat_ok()


def cmd_recall(a):
    if a.crowded:
        seed_chats()
    r = Runner()
    base = os.path.join(OUT, f"recall-{r.build}-{a.name}")
    os.makedirs(OUT, exist_ok=True)
    label = "gemma-4-E4B" if serial == S23U else "gemma-4-E2B"
    first = len(d.read_csv_rows(base + ".csv")) + 1 if os.path.exists(base + ".csv") else 1
    if first == 1:
        stop_app()
    chunk = 3 if serial == S23U else 5  # the S23U passed 44 C inside chunks of 5 (24 Dec)
    for start in range(first, 41, chunk):
        t0, _, st0 = wait_cool(43.9, 41, 3)
        end = min(start + chunk - 1, 40)
        say(f"recall turns {start} to {end}, {t0} C, thermal status {st0}")
        front() if start > 1 else None
        res = subprocess.run([sys.executable, os.path.join(HERE, "long_chat_thinking_driver.py"), "--mode", "recall",
                              "--recall-variant", a.variant, "--out", base + ".log", "--csv", base + ".csv", "--run-seed", str(a.seed),
                              "--model-label", label, "--total-turns", "40", "--start-turn", str(start), "--end-turn", str(end),
                              "--state-dir", base + "-state"] + (["--allow-seeded-chats"] if a.crowded else []), env=dict(os.environ))
        LAST_WORK[0] = time.time()
        rows = len(d.read_csv_rows(base + ".csv")) if os.path.exists(base + ".csv") else 0
        if res.returncode or rows < end:
            raise SystemExit(f"the driver stopped at turn {rows}; read the last lines above. Start the same command again to go on.")
    say(f"done: {base}.csv.score.json")
    score = db_score(cont.messages(serial), d.build_facts(a.seed), read_db()[0].values())
    with open(base + ".db-score.json", "w", encoding="utf8") as fh:
        json.dump(score, fh, indent=2)
    say(f"replies read from the database: {score['right']} of {score['asked']} right; use this number. {score['facts']}")


def db_score(rows, facts, memories):
    """Recall from the stored messages: the driver reads replies from the screen and can miss long ones."""
    out = {}
    for f in facts:
        reply = cont.reply_to(rows, d.safe_input_text(f.probe))
        others = [o.expected for o in facts if o.key != f.key]
        out[f.key] = {"verdict": "right" if d.is_recalled(reply, f.expected, others) else ("no reply" if not reply else "wrong"),
                      "saved_as_memory": any(d._norm(f.expected) in d._norm(m) for m in memories), "reply": reply[:300]}
    return {"asked": len(out), "right": sum(v["verdict"] == "right" for v in out.values()),
            "facts": {k: v["verdict"] + (" (saved)" if v["saved_as_memory"] else "") for k, v in out.items()}, "details": out}


def seed_chats(count=40):
    """40 made-up chats with competing facts, from the debug seeder. Jandal must stay in front until it is done."""
    def seeder(action, *extra):
        return sh("am", "broadcast", "-n", f"{d.PACKAGE}/com.kernel.ai.debug.seed.DebugChatSeedReceiver",
                  "-a", f"com.kernel.ai.debug.action.{action}_DEBUG_CHATS", *extra)
    front()
    d.adb(serial, "logcat", "-c")
    answer = seeder("SEED", "--ei", "chats", str(count), "--ei", "turns", "6", "--ei", "seed", "7", "--es", "topic", "competing")
    if "seeded_chats_exist" in answer:
        return say("the seeded chats are there already")
    start = time.time()
    while time.time() - start < 1800:
        time.sleep(10)
        done = re.search(r"debug_chat_seed (?:done.*|failed.*)", log_now())
        if done:
            if "complete=true" not in done.group(0):
                raise SystemExit(f"seeding did not finish: {done.group(0)[:200]}. Run `data restore base` and start again.")
            return say(done.group(0)[:200])
    raise SystemExit("seeding took more than 30 minutes; stopped")


def setting(name):
    return sh("settings", "get", "global", name).strip()


def put_setting(name, value):
    sh("settings", "delete", "global", name) if value is None else sh("settings", "put", "global", name, str(value))


class debug_settings:
    """The thinking switches of a debug build for one command. Always removed at the end. The app reads them at a restart."""

    def __init__(self, cap=None, budget=None, clock_ms=None):
        self.values = {CAP: {"on": 1, "off": 2}.get(cap), CAP_BUDGET: budget, CLOCK_SETTING: clock_ms}

    def __enter__(self):
        if any(v is not None for v in self.values.values()):
            if BUILDS.get(version()) != "C":
                raise SystemExit("the cap switches need build C: run `install C` first")
            stop_app()
        for name, value in self.values.items():
            put_setting(name, value)

    def __exit__(self, *_):
        for name in self.values:
            put_setting(name, None)


def with_cap(fn):
    def run(a):
        with debug_settings(cap=a.cap):
            fn(a)
    return run


def apk_for(build):
    """The APK of a build letter, after a check of its sum."""
    vc = next(k for k, v in BUILDS.items() if v == build)
    name = f"next-v66-{vc}-debug.apk"
    with open(os.path.join(WORK, "apk", f"next-v66-{vc}.sha256"), encoding="utf8") as fh:
        want = next(ln.split()[0] for ln in fh if ln.split()[1:] == [name])
    path = os.path.join(WORK, "apk", name)
    with open(path, "rb") as fh:
        got = hashlib.file_digest(fh, "sha256").hexdigest()
    if got != want:
        raise SystemExit(f"{name}: the sha256 is not the one in the list; nothing installed")
    return vc, path


def install(build):
    vc, path = apk_for(build)
    if version() == vc:
        return say(f"{build} = {vc} is installed already")
    wait_cool(43.9, 42, 6)
    stop_app()
    res = subprocess.run(["adb", "-s", serial, "install", "-r", "-d", path], capture_output=True, text=True, timeout=900)
    if version() != vc:
        raise SystemExit(f"install of {vc} failed: {(res.stdout + res.stderr)[-300:]}. Do NOT uninstall; report it.")
    say(f"installed {build} = {vc}")


def cmd_install(a):
    install(a.build)


def push_clean(folder):
    """Puts the empty database of [folder] (on this computer) on the phone as the copy `clean`, checked by sha256."""
    run_as(f"mkdir -p {BOX}/clean")
    for name in ("kernel_db", "kernel_db-wal", "kernel_vectors.db", "kernel_vectors.db-wal"):
        path = os.path.join(folder, name)
        if not os.path.exists(path):
            continue
        with open(path, "rb") as fh:
            want = hashlib.file_digest(fh, "sha256").hexdigest()
        via = f"/data/local/tmp/gate-{name}"
        subprocess.run(["adb", "-s", serial, "push", path, via], capture_output=True, timeout=300, check=True)
        run_as(f"cp {via} {BOX}/clean/{name}")
        sh("rm", "-f", via)
        if run_as(f"sha256sum {BOX}/clean/{name}").split()[:1] != [want]:
            raise SystemExit(f"{name} did not arrive whole; nothing changed in the live data. Run prepare again.")


def state_file():
    return os.path.join(OUT, "phone-state.json")


def media_volume():
    m = re.search(r"volume is (\d+)", sh("cmd", "media_session", "volume", "--stream", "3", "--get"))
    return int(m.group(1)) if m else None


def cmd_prepare(a):
    """Saves the phone's Jandal data and settings, then sets up the made-up test profile on an empty database."""
    os.makedirs(OUT, exist_ok=True)
    if os.path.exists(state_file()):
        raise SystemExit(f"{state_file()} exists: this phone is prepared already. Run finish first.")
    perm = sh("dumpsys", "package", d.PACKAGE)
    state = {"version": version(), "volume": media_volume(),
             "granted": [p for p in ("READ_CALENDAR", "WRITE_CALENDAR", "CALL_PHONE") if f"android.permission.{p}: granted=true" in perm]}
    say(f"before: {state}")
    cmd_data(argparse.Namespace(action="save", name="start"))
    with open(state_file(), "w", encoding="utf8") as fh:
        json.dump(state, fh)
    push_clean(os.path.expanduser(a.clean))
    install("A")
    cmd_data(argparse.Namespace(action="restore", name="clean"))
    sh("cmd", "media_session", "volume", "--stream", "3", "--set", "0")
    for p in state["granted"]:
        sh("pm", "revoke", d.PACKAGE, f"android.permission.{p}")
    sh("am", "start", "-n", d.ACTIVITY)
    time.sleep(20)  # the database is upgraded at the first start
    cmd_profile(None)
    time.sleep(10)
    LAST_WORK[0] = time.time()
    cmd_data(argparse.Namespace(action="save", name="base"))
    cmd_check(None)


def cmd_finish(_):
    if not os.path.exists(state_file()):
        raise SystemExit("no saved state for this phone; nothing changed")
    with open(state_file(), encoding="utf8") as fh:
        state = json.load(fh)
    for name in (CAP, CAP_BUDGET, CLOCK_SETTING):
        put_setting(name, None)
    cmd_data(argparse.Namespace(action="restore", name="start"))
    for p in state["granted"]:
        sh("pm", "grant", d.PACKAGE, f"android.permission.{p}")
    if state["volume"] is not None:
        sh("cmd", "media_session", "volume", "--stream", "3", "--set", str(state["volume"]))
    os.rename(state_file(), state_file() + ".done")
    say(f"data and settings are back. The phone had build {state['version']} before; now it has {version()}. "
        f"The copies stay in {BOX}: remove them only when the chat count above is right.")


def tally(rows):
    """Counts per build for the early stop: prefill, album prompts, claims. Rows that the router answered don't count."""
    out = {}
    for b in ("A", "B"):
        mine = [r for r in rows if r["build"] == b and r["verdict"].upper() != "NOT VALID"]
        fills = [int(r["prefill_first"]) for r in mine if r["step"] == "prefill" and r["prefill_first"]]
        asked = [r for r in mine if r["step"] == "prompts" and r["model_answered"] == "yes"]
        claims = [r for r in asked if r["prompt"] in map(str, CLAIM_PROMPTS)]
        out[b] = {"prefill": statistics.median(fills) if fills else None, "prefills": len(fills), "claim_tries": len(claims),
                  # A verdict that the tester filled in wins over the automatic mark.
                  "claims": sum(1 for r in claims if ("false claim" in r["note"].lower() if r["verdict"] else r["false_claim"] == "YES")),
                  "caught": sum(int(r["claim_caught"] or 0) for r in claims),
                  "album": {p: (sum(r["verdict"].upper() == "PASS" if r["verdict"] else r["tool_match"] == "yes" for r in asked if r["prompt"] == str(p)),
                                sum(1 for r in asked if r["prompt"] == str(p))) for p in ALBUM_PROMPTS}}
    return out


def stop_reasons(t):
    """Why the run should stop early. Empty = go on."""
    a, b, why = t["A"], t["B"], []
    if a["prefills"] >= 2 and b["prefills"] >= 2 and a["prefill"] - b["prefill"] < MIN_PREFILL_DROP:
        why.append(f"prefill drops by {a['prefill'] - b['prefill']:.0f} tokens, less than {MIN_PREFILL_DROP}")
    for p in ALBUM_PROMPTS:
        (pass_a, n_a), (pass_b, n_b) = a["album"][p], b["album"][p]
        if n_a == n_b and pass_a - pass_b >= 3:
            why.append(f"prompt {p}: A played {pass_a} of {n_a}, B {pass_b} of {n_b}")
    if b["claims"] >= 2 and a["claims"] == 0:
        why.append(f"{b['claims']} false memory claims on B, none on A")
    return why


def show_tally(t):
    for b in ("A", "B"):
        x = t[b]
        albums = ", ".join(f"prompt {p} {ok}/{n}" for p, (ok, n) in x["album"].items())
        say(f"{b}: prefill {x['prefill']} ({x['prefills']} runs); {albums}; false claims {x['claims']}/{x['claim_tries']}, caught by the app {x['caught']}")


def cmd_alternate(a):
    path = os.path.join(OUT, "runs.csv")
    for pair in range(a.first_pair, a.pairs + 1):
        for build in ("A", "B") if pair % 2 else ("B", "A"):
            say(f"pair {pair} of {a.pairs}, build {build}")
            install(build)
            cmd_data(argparse.Namespace(action="restore", name="base"))
            cmd_prefill(argparse.Namespace(runs=1, first_round=pair))
            cmd_prompts(argparse.Namespace(rounds=a.per, first_round=(pair - 1) * a.per + 1, only="5,20,7,16", step="prompts"))
        t = tally(d.read_csv_rows(path))
        show_tally(t)
        why = stop_reasons(t)
        if why:
            raise SystemExit("STOP: " + "; ".join(why) + f". Read these rows in {path} and fill in verdict and note. "
                             f"If it stays so, report it. If not: alternate --pairs {a.pairs} --per {a.per} --first-pair {pair + 1}")
    say("all pairs done, no reason to stop")


def cmd_continuity(a):
    vc = version()
    if vc not in BUILDS:
        raise SystemExit(f"versionCode {vc} is not a test build; nothing sent")
    base = os.path.join(OUT, f"continuity-{BUILDS[vc]}-{a.name}")
    path = os.path.join(base, "continuity.csv")
    done = {r["chat"] for r in d.read_csv_rows(path)} if os.path.exists(path) else set()
    for name, items in cont.build_chats(a.seed):
        if name in done:
            continue
        cmd_data(argparse.Namespace(action="restore", name=a.data))
        for row in cont.run_chat(serial, name, items, a.seed, base, vc, pause=lambda: wait_cool(43.9, 41, 3), log_line=say):
            say(f"{name} {row['kind']}: {row['verdict']} (expected {row['expected']}) {row['reply'][:120]}")
        LAST_WORK[0] = time.time()
        leave_chat_ok()
    say(f"{cont.write_summary(base)}")


def cmd_cap_bill(a):
    """The same long thought in short chats, without a cap (--budget 0) or with a forced one."""
    step = f"cap-bill-{a.budget or 'free'}" + (f"-{a.clock_ms // 1000}s" if a.clock_ms else "")
    with debug_settings(cap="on", budget=a.budget or None, clock_ms=a.clock_ms):
        r = Runner()
        before, _, _ = read_db()
        for rnd in range(a.first_round, a.first_round + a.runs):
            r.warm_up()
            t0, pct, st0 = wait_cool(40, 40, 1, limit_min=10)
            log = r.send(BILL)
            before, _ = r.record(step, "bill", rnd, BILL, "", log, before, t0, pct, st0)


def cmd_cap_tool(a):
    """Prompt 14 in a chat filled with digits, until the turn has room for the cap and load_skill but not for a free thought."""
    with debug_settings(cap="on"):
        r = Runner()
        digits, good = a.digits or (3000 if serial == S23U else 3300), 0
        before, _, _ = read_db()
        rng = d.random.Random(2884)
        for attempt in range(1, a.runs * 4 + 1):
            r.warm_up()
            r.send("".join(rng.choice("0123456789") for _ in range(digits)))
            t0, pct, st0 = wait_cool(43.9, 43, 3)
            log = r.send(TORCH, typed=True)
            before, p = r.record("cap-tool", 14, attempt, TORCH, PROMPTS[14][1], log, before, t0, pct, st0, digits)
            leave_chat_ok()
            after_prompt(14)
            if p["plan"] == p["applied"] == "CAPPED":
                good += 1
                say(f"    valid capped tool turn {good} of {a.runs}; load_skill called: {'load_skill' in p['names']}")
                if good == a.runs:
                    return
            else:
                digits = next_digits(digits, p["headroom"])
                say(f"    NOT VALID for this step (no capped pass); next try with {digits} digits")
    raise SystemExit(f"only {good} of {a.runs} capped tool turns; report the headroom column")


def next_digits(digits, headroom, target=1700):
    """A digit is about one token, so the fill moves by the distance to the middle of 1390..2047."""
    return max(200, digits + (int(headroom) - target if headroom != "" else 200))


def turns_of(path):
    """{turn: its log text} from a log of the recall driver."""
    with open(path, encoding="utf8") as fh:
        parts = re.split(r"^--- turn (\d+)[^\n]*\n", fh.read(), flags=re.M)
    return {int(parts[i]): parts[i + 1] for i in range(1, len(parts), 2)}


def cap_report(on, off):
    """For each capped turn in the log with the cap on: the next turn, against the same turn with the cap off."""
    rows = []
    for turn, text in sorted(on.items()):
        plan = PLAN.search(text)
        if not plan or plan.group(2) != "CAPPED":
            continue
        this, row = d.parse_turn_log(text), {"turn": turn}
        row.update(thought_chars=this["hidden_thinking_chars"], native=this["native_tokens"], cut=bool(CUT.search(text)), blank=this["blank"])
        for name, log in (("on", on), ("off", off)):
            nxt = d.parse_turn_log(log[turn + 1]) if turn + 1 in log else {}
            same = d.parse_turn_log(log[turn]) if turn in log else {}
            opening, end = nxt.get("opening_native_tokens"), same.get("native_tokens")
            row[f"next_ttft_{name}"] = nxt.get("ttft_ms")
            row[f"next_opening_{name}"] = opening
            row[f"carried_{name}"] = opening - end if opening is not None and end is not None else None
            row[f"next_rebuild_{name}"] = nxt.get("rebuild_reason") or ""
        rows.append(row)
    return rows


def cmd_cap_report(a):
    rows = cap_report(turns_of(a.on), turns_of(a.off))
    for row in rows:
        print(row)
    print(f"{len(rows)} capped turns, {sum(r['cut'] for r in rows)} cut by the watchdog, {sum(r['blank'] for r in rows)} blank, "
          f"{sum(1 for r in rows if r['next_rebuild_on'])} rebuilds on the turn after")
    for name in ("on", "off"):
        times = [r[f"next_ttft_{name}"] for r in rows if r[f"next_ttft_{name}"]]
        print(f"cap {name}: median time to first text on the turn after {statistics.median(times) if times else 'none'} ms")


def fixed_check(rows):
    """The app's estimate against the native prefill, on first turns and right after a reset. Below 0.95 = clearly too low."""
    out = []
    for r in rows:
        if r["fixed"] and r["prefill_first"] and (r["step"] == "prefill" or r["reset"] == "yes"):
            estimate = int(r["fixed"]) + int(r["prompt_est"] or 0)
            out.append((r["build"], r["step"], r["prompt"], r["round"], estimate, int(r["prefill_first"]), round(estimate / int(r["prefill_first"]), 3)))
    return out


def cmd_fixed(_):
    for x in fixed_check(d.read_csv_rows(os.path.join(OUT, "runs.csv"))):
        print("build {} {} p{} r{}: estimate {}, native {}, ratio {}{}".format(*x, "  TOO LOW" if x[-1] < 0.95 else ""))


def kept_turns(rows):
    return [int(r["replay_kept"]) for r in rows if (r["replay_dropped"] or "0") not in ("", "0") and r["replay_kept"]]


def cmd_kept(a):
    for path in a.csv:
        kept = kept_turns(d.read_csv_rows(path))
        print(f"{path}: {len(kept)} resets, kept {kept}, mean {statistics.mean(kept):.1f}" if kept else f"{path}: no reset that dropped turns")


def sizes(folder):
    out = {}
    for line in run_as(f"ls -l {folder}").splitlines():
        p = line.split()
        if len(p) >= 5 and re.match(r"kernel_(db|vectors\.db)", p[-1]) and p[4].isdigit():
            out[p[-1]] = int(p[4])
    return out


def cmd_data(a):
    if not re.fullmatch(r"[a-z0-9-]+", a.name):
        raise SystemExit("name: small letters, digits and - only")
    box = f"files/gate/{a.name}"
    if a.action == "restore" and not {"kernel_db", "kernel_vectors.db"} <= set(sizes(box)):
        raise SystemExit(f"no complete copy {box} on the phone; nothing changed")
    if a.action == "save" and sizes(box):
        raise SystemExit(f"{box} exists already; use another name")
    stop_app()
    if a.action == "save":
        run_as(f"mkdir -p {box}; cp databases/kernel_db* files/kernel_vectors.db* {box}/")
        live = {**sizes("databases"), **sizes("files")}
        if sizes(box) != live or "kernel_db" not in live:
            raise SystemExit(f"COPY NOT COMPLETE: live {live}, copy {sizes(box)}")
    else:
        run_as("rm -f " + " ".join(DB_FILES) + f"; cp {box}/kernel_db* databases/; cp {box}/kernel_vectors.db* files/")
        live = {**sizes("databases"), **sizes("files")}
        if sizes(box) != live:
            raise SystemExit(f"RESTORE NOT COMPLETE: live {live}, copy {sizes(box)}; do not start Jandal, run restore again")
    mem, _, chats = read_db()
    say(f"{a.action} {a.name}: {chats} chats, {len(mem)} core memories, {sum(live.values()) // 1024} KB")


def cmd_profile(_):
    """The made-up profile name for prompt 7. It goes away with `finish`."""
    front()
    sh("run-as", d.PACKAGE, "sh", "-c", shlex.quote(f"mkdir -p files && printf %s {d.TOKEN} > files/adb_harness_token"))
    sh("am", "start", "-n", d.ACTIVITY, "--activity-clear-top", "--activity-single-top", "--es", "adb_harness_token", d.TOKEN,
       "--es", "profile_text", shlex.quote("My name is Barnaby. I like gardening."))
    say("profile sent; check it in Settings > User Profile: the name must be Barnaby")


def thinking_rows():
    """Saved thinking switch per model. No row = the default: on for a flagship phone (S23U), off for the S21."""
    tmp = tempfile.mkdtemp(prefix="gate-")
    try:
        for f in DB_FILES[:2]:
            res = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", d.PACKAGE, "cat", f], capture_output=True, timeout=180)
            if res.returncode == 0 and res.stdout and b"No such file" not in res.stdout[:200]:
                with open(os.path.join(tmp, os.path.basename(f)), "wb") as fh:
                    fh.write(res.stdout)
        con = sqlite3.connect(os.path.join(tmp, "kernel_db"))
        try:
            rows = con.execute("SELECT modelId, showThinkingProcess FROM model_settings").fetchall()
        finally:
            con.close()
        return ", ".join(f"{m} {'on' if v else 'off'}" for m, v in rows) or "default (S23U on, S21 off)"
    except sqlite3.Error as e:
        return f"unreadable ({e})"
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def cmd_check(_):
    vc = version()
    t, pct, st = heat()
    mem, _, chats = read_db()
    say(f"versionCode {vc} = {BUILDS.get(vc, 'NOT A TEST BUILD')}; persona {persona()}; {t} C, {pct}%, thermal status {st}; "
        f"Jandal in front: {d.focused_is_jandal(serial)}; {chats} chats, {len(mem)} core memories")
    say(f"thinking switch: {thinking_rows()}; test settings: " + ", ".join(f"{n}={setting(n)}" for n in (CAP, CAP_BUDGET, CLOCK_SETTING)))
    for ln in sh("ls", "-l", f"/sdcard/Android/data/{d.PACKAGE}/files/models").splitlines():
        if "gemma" in ln.lower():
            say("model file: " + " ".join(ln.split()[4:]))
    perm = sh("dumpsys", "package", d.PACKAGE)
    for p in ("READ_CALENDAR", "WRITE_CALENDAR", "CALL_PHONE"):
        m = re.search(p + r": granted=(\w+)", perm)
        say(f"{p} granted={m.group(1) if m else 'unknown'}")
    torch_check()


def cmd_table(_):
    rows = d.read_csv_rows(os.path.join(OUT, "runs.csv"))
    keys = {}
    for r in rows:
        keys.setdefault((r["step"], r["prompt"]), {}).setdefault(r["build"], []).append(r)
    print("step,prompt | each build: PASS/valid, FAIL, open")
    for k, by in sorted(keys.items()):
        cells = []
        for b in ("A", "B", "C", "D"):
            rs = [r for r in by.get(b, []) if r["verdict"].upper() != "NOT VALID"]
            v = [r["verdict"].upper() for r in rs]
            cells.append(f"{b}: {v.count('PASS')}/{len(rs)} fail {v.count('FAIL')} open {sum(1 for x in v if x not in ('PASS', 'FAIL'))}")
        print(f"{k[0]},{k[1]} | " + " | ".join(cells))
    for b in ("A", "B", "C", "D"):
        rs = [r for r in rows if r["build"] == b]
        print(f"{b}: unknown-intent hints {sum(int(r['unknown_hints'] or 0) for r in rs)}, "
              f"memories saved outside prompt 7: {sum(1 for r in rs if r['new_memories'] and r['prompt'] != '7')}, "
              f"first-turn prefill: {[r['prefill_first'] for r in rs if r['step'] == 'prefill']}")


def parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("check").set_defaults(fn=cmd_check)
    sub.add_parser("profile").set_defaults(fn=cmd_profile)
    sub.add_parser("table").set_defaults(fn=cmd_table)
    p = sub.add_parser("data"); p.add_argument("action", choices=("save", "restore")); p.add_argument("name"); p.set_defaults(fn=cmd_data)
    p = sub.add_parser("prefill"); p.add_argument("--runs", type=int, default=1); p.add_argument("--first-round", type=int, default=1); p.set_defaults(fn=cmd_prefill)
    p = sub.add_parser("prompts"); p.add_argument("--rounds", type=int, default=1); p.add_argument("--first-round", type=int, default=1)
    p.add_argument("--only"); p.add_argument("--step", default="prompts", choices=("prompts", "persona"))
    p.add_argument("--cap", choices=("on", "off")); p.set_defaults(fn=with_cap(cmd_prompts))
    p = sub.add_parser("reset"); p.add_argument("--rounds", type=int, default=1); p.add_argument("--first-round", type=int, default=1)
    p.add_argument("--only"); p.add_argument("--digits", type=int); p.set_defaults(fn=cmd_reset)
    p = sub.add_parser("prepare"); p.add_argument("--clean", required=True); p.set_defaults(fn=cmd_prepare)
    sub.add_parser("fixed").set_defaults(fn=cmd_fixed)
    sub.add_parser("finish").set_defaults(fn=cmd_finish)
    p = sub.add_parser("install"); p.add_argument("build", choices=tuple(BUILDS.values())); p.set_defaults(fn=cmd_install)
    p = sub.add_parser("alternate"); p.add_argument("--pairs", type=int, default=3); p.add_argument("--per", type=int, default=2)
    p.add_argument("--first-pair", type=int, default=1); p.set_defaults(fn=cmd_alternate)
    p = sub.add_parser("continuity"); p.add_argument("--name", required=True); p.add_argument("--seed", type=int, default=2881)
    p.add_argument("--data", choices=("base", "think"), default="base")
    p.add_argument("--cap", choices=("on", "off")); p.set_defaults(fn=with_cap(cmd_continuity))
    p = sub.add_parser("cap-bill"); p.add_argument("--runs", type=int, default=2); p.add_argument("--first-round", type=int, default=1)
    p.add_argument("--budget", type=int, default=0); p.add_argument("--clock-ms", type=int); p.set_defaults(fn=cmd_cap_bill)
    p = sub.add_parser("cap-tool"); p.add_argument("--runs", type=int, default=2); p.add_argument("--digits", type=int); p.set_defaults(fn=cmd_cap_tool)
    p = sub.add_parser("cap-report"); p.add_argument("--on", required=True); p.add_argument("--off", required=True); p.set_defaults(fn=cmd_cap_report)
    p = sub.add_parser("kept"); p.add_argument("csv", nargs="+"); p.set_defaults(fn=cmd_kept)
    p = sub.add_parser("clock"); p.add_argument("--wait-min", type=int, default=21)
    p.add_argument("--same-chat", action="store_true"); p.set_defaults(fn=cmd_clock)
    p = sub.add_parser("recall"); p.add_argument("--name", required=True); p.add_argument("--variant", choices=("prose", "digits"), default="prose")
    p.add_argument("--crowded", action="store_true"); p.add_argument("--seed", type=int, default=3001)
    p.add_argument("--cap", choices=("on", "off")); p.set_defaults(fn=with_cap(cmd_recall))
    return ap


def main():
    a = parser().parse_args()
    if a.cmd not in ("kept", "cap-report") and not (os.environ.get("GATE_WORK") or os.environ.get("GATE_OUT")):
        sys.exit("set GATE_WORK to the folder for the phone copies and results (there is no default in this file)")
    if a.cmd not in ("kept", "cap-report") and serial not in (S21, S23U):
        sys.exit(f"set ANDROID_SERIAL to {S21} (S21) or to GATE_S23U_SERIAL (S23U, host:port)")
    a.fn(a)


if __name__ == "__main__":
    main()
