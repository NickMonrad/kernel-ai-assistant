#!/usr/bin/env python3
"""Typed-prompt turn runner for PR #2395 evidence (debug package only).

Each turn: force-stop the debug app and the Play app, restore the per-config Room DB and
DataStore snapshot (`JANDAL_CONFIG=cfgA|cfgB`; the DB is never deleted), deliver the typed
prompt through the debug harness token
(`am start --es chat_input`), wait for generation to stop, poll the chat UI dump until the
reply shows, and save the raw UI XML, the reply text, the engine metrics from logcat and the
JandalEvents lines for the turn. No taps are sent. Focus is checked before each turn.

usage: run_turns.py <serial> <build-label> <plan.json> <out-dir>
"""
import hashlib
import html
import json
import os
import re
import shlex
import subprocess
import sys
import time

PKG = "ai.jandal.assistant.debug"
PLAY_PKG = "ai.jandal.assistant"
EVENTS = "files/jandal_events.log"
CONFIG_SNAPSHOTS = {
    "cfgA": ("cfgA-e4b4000.db", "cfgA-prefs.pb"),
    "cfgB": ("cfgB-e2b8000.db", "cfgB-prefs.pb"),
    "cfgC": ("cfgC-e4b8000.db", "cfgC-prefs.pb"),
    "cfg7000": ("cfg7000-e4b.db", "cfg7000-prefs.pb"),
    "cfg6000": ("cfg6000-e4b.db", "cfg6000-prefs.pb"),
}
SNAPSHOT_DIR = os.environ.get("JANDAL_SNAPSHOT_DIR", "/tmp/cfg")
STAGE_DB = "/data/local/tmp/jandal_stage_db.bin"
STAGE_PREFS = "/data/local/tmp/jandal_stage_prefs.bin"
FOOTER = {"PTT", "Loop", "Message Jandal…", "Updating knowledge base…"}
LOADING = re.compile(r"Still loading|…$")
THINKING = "Thinking"


def adb(serial, *args, timeout=120):
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=True, timeout=timeout)
    return r.stdout.decode("utf-8", errors="replace")



def shell(serial, cmd, timeout=120):
    return adb(serial, "shell", cmd, timeout=timeout)

def adb_push(serial, local, remote):
    r = subprocess.run(["adb", "-s", serial, "push", local, remote], capture_output=True, timeout=120)
    if r.returncode != 0:
        raise SystemExit(f"adb push {local} failed (rc {r.returncode}): {r.stderr.decode('utf-8', errors='replace').strip()}")


def restore_config(serial, config):
    """Restore the per-config Room DB and DataStore snapshot; fail closed on any mismatch.

    Both snapshots are checked present and pushed before the live DB or WAL is touched; a failed push stops here.
    """
    if config not in CONFIG_SNAPSHOTS:
        raise SystemExit(f"JANDAL_CONFIG must be one of {sorted(CONFIG_SNAPSHOTS)}, got {config!r}")
    db_name, prefs_name = CONFIG_SNAPSHOTS[config]
    pairs = [(os.path.join(SNAPSHOT_DIR, db_name), "databases/kernel_db", STAGE_DB),
             (os.path.join(SNAPSHOT_DIR, prefs_name), "files/datastore/model_preferences.preferences_pb", STAGE_PREFS)]
    for local, _, _ in pairs:
        if not os.path.isfile(local):
            raise SystemExit(f"snapshot missing: {local} (snapshots are not committed; see README)")
    for local, _, stage in pairs:
        adb_push(serial, local, stage)
    run_as(serial, "rm -f databases/kernel_db-wal databases/kernel_db-shm")
    for _, remote, stage in pairs:
        run_as(serial, f"cat {stage} > {remote}")
    shell(serial, f"rm -f {STAGE_DB} {STAGE_PREFS}")
    got = run_as(serial, "md5sum databases/kernel_db files/datastore/model_preferences.preferences_pb")
    for local, _, _ in pairs:
        if md5(local) not in got:
            raise SystemExit(f"{config} snapshot hash mismatch on device:\n{got}")


def md5(path):
    with open(path, "rb") as f:
        return hashlib.md5(f.read()).hexdigest()

def run_as(serial, cmd, timeout=120):
    return shell(serial, f"run-as {PKG} sh -c {shlex.quote(cmd)}", timeout=timeout)


def focus_is_jandal(serial):
    return PKG in shell(serial, "dumpsys window | grep mCurrentFocus")


def ensure_focus(serial):
    if focus_is_jandal(serial):
        return True
    shell(serial, "input keyevent KEYCODE_WAKEUP")
    shell(serial, "wm dismiss-keyguard")
    shell(serial, f"am start -n {PKG}/com.kernel.ai.MainActivity")
    deadline = time.time() + 30
    while time.time() < deadline:
        time.sleep(1)
        if focus_is_jandal(serial):
            return True
    return False


def events_text(serial):
    return run_as(serial, f"cat {EVENTS} 2>/dev/null")


def ui_dump_xml(serial):
    # The phone's own screen timeout can doze the display mid-turn; wake it (no timeout change) before reading.
    shell(serial, "input keyevent KEYCODE_WAKEUP")
    ensure_focus(serial)
    # Wi-Fi serials contain colons (e.g. <adb-tcp>); keep the device path colon-free or the read-back fails.
    dump_path = "/sdcard/ui-" + re.sub(r"[^A-Za-z0-9._-]", "_", serial) + ".xml"
    shell(serial, f"uiautomator dump {dump_path}")
    return adb(serial, "exec-out", f"cat {dump_path}")


def nodes_of(xml):
    # Attribute values use single quotes when they contain double quotes.
    found = re.findall(r"""\stext=(?:"([^"]*)"|'([^']*)')""", xml)
    return [html.unescape(a or b) for a, b in found if (a or b).strip()]


def reply_from_nodes(nodes, prompt):
    """Return (reply_text, source). source is 'bubble' when the sent prompt bubble is on screen,
    'ui_fallback' when it is not (the reply block sits above the composer footer), or None.
    Exact prompt match first; fallback: text nodes above the first footer node, after the last
    node that starts with the prompt head (an earlier user bubble), minus thinking and loading rows."""
    idx = next((i for i, t in enumerate(nodes) if t == prompt), None)
    if idx is not None:
        reply = []
        for t in nodes[idx + 1:]:
            if t in FOOTER:
                break
            if t != THINKING:
                reply.append(t)
        return "\n".join(reply), "bubble"
    return reply_fallback(nodes, prompt)


def reply_fallback(nodes, prompt):
    footer = next((i for i, t in enumerate(nodes) if t in FOOTER), len(nodes))
    block = [t for t in nodes[:footer] if t != THINKING and not LOADING.search(t)]
    head = prompt[:30]
    starts = [i for i, t in enumerate(block) if t.startswith(head)]
    if starts:
        block = block[starts[-1] + 1:]
    text = "\n".join(block)
    return (text, "ui_fallback") if text else (None, None)


# Reasoning that the model emitted as content (no separate answer node). The UI shows a "Thinking"
# header, then the next node: that node is the answer when real, or the reasoning when the model leaked it.
REASONING_START = re.compile(r"^(The user (is|wants|asks|needs)|I need to |Let me |I should |The request )", re.I)
TOOL_OUTPUT_START = re.compile(r"^(run_intent|search_memory|save_memory|get_system_info|list_notes|convert_currency|load_skill)\b")


def reply_kind(text):
    """'answer', 'tool_output' (a skill/tool result or tool-failure text, not Gemma prose),
    'reasoning_leak' (not scoreable), or None when there is no reply text."""
    if not text:
        return None
    stripped = text.strip()
    if TOOL_OUTPUT_START.match(stripped):
        return "tool_output"
    return "reasoning_leak" if REASONING_START.match(stripped) else "answer"


def wait_for_stop(serial, before_lines, timeout_s):
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        new = events_text(serial).splitlines()[before_lines:]
        if any("generation_fg|outcome=STOPPED" in l for l in new):
            return True
        time.sleep(3)
    return False


def pull_bytes(serial, remote):
    """Binary read of a debug-app file via run-as (empty bytes when absent)."""
    out = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", PKG, "cat", remote],
                         capture_output=True, timeout=120)
    return out.stdout if out.returncode == 0 else b""


def db_reply(serial, prompt):
    """Reply text from the app's Room store: the assistant row after the newest user row whose
    content is exactly `prompt`. Used when the chat UI does not show the prompt bubble (the UI
    text is then the previous turn's reply, see ui-fallback-audit-2392.md). None when not found."""
    import sqlite3
    import tempfile
    with tempfile.TemporaryDirectory() as tmp:
        db = os.path.join(tmp, "kernel_db")
        with open(db, "wb") as f:
            f.write(pull_bytes(serial, "databases/kernel_db"))
        with open(db + "-wal", "wb") as f:
            f.write(pull_bytes(serial, "databases/kernel_db-wal"))
        conn = sqlite3.connect(db)
        try:
            rows = conn.execute("select role, content from messages order by timestamp").fetchall()
        finally:
            conn.close()
    idx = [i for i, (role, content) in enumerate(rows) if role == "user" and content == prompt]
    if not idx or idx[-1] + 1 >= len(rows) or rows[idx[-1] + 1][0] != "assistant":
        return None
    return rows[idx[-1] + 1][1].strip()


def wait_for_reply(serial, prompt, timeout_s=60):
    """Poll the chat UI until a reply node is shown after the prompt and no loading string is the last node."""
    deadline = time.time() + timeout_s
    xml = ui_dump_xml(serial)
    while True:
        nodes = nodes_of(xml)
        reply, source = reply_from_nodes(nodes, prompt)
        if reply and not LOADING.search(reply.splitlines()[0]) or time.time() >= deadline:
            return xml, nodes, reply, source
        time.sleep(3)
        xml = ui_dump_xml(serial)


def logcat_metrics(serial):
    out = adb(serial, "logcat", "-d", timeout=60)
    keys = ("LiteRT benchmark", "Engine path", "external_prompt_trust", "make_call", "CALL_PHONE",
            "Permission Denial", "ACTION_CALL", "Permission", "generation_context_budget", "KernelOOM",
            "CONV_REBUILD_TRIGGER", "Context truncated")
    return [l for l in out.splitlines() if any(k in l for k in keys)]


def logcat_budget_tagged(serial):
    """Tag-filtered capture (KernelAI, KernelOOM, LiteRtInferenceEngine errors) after the turn ends."""
    out = adb(serial, "logcat", "-d", "-s", "KernelAI:D", "KernelOOM:D", "LiteRtInferenceEngine:E", timeout=60)
    keys = ("generation_context_budget", "KernelOOM", "CONV_REBUILD_TRIGGER", "Context truncated",
            "history_replay_skipped", "LiteRtInferenceEngine")
    return [l for l in out.splitlines() if any(k in l for k in keys)]


def logcat_all(serial):
    broad = logcat_metrics(serial)
    seen = set(broad)
    return broad + [l for l in logcat_budget_tagged(serial) if l not in seen]


def run_turn(serial, build, turn, out_dir, wipe=True):
    prompt = turn["prompt"]
    if wipe:
        shell(serial, f"am force-stop {PKG}")
        shell(serial, f"am force-stop {PLAY_PKG}")
        restore_config(serial, os.environ.get("JANDAL_CONFIG", ""))
    if not ensure_focus(serial):
        return {"id": turn["id"], "error": "focus not on debug app"}
    before = len(events_text(serial).splitlines())
    shell(serial, "logcat -c")
    token = run_as(serial, "cat files/adb_harness_token").strip()
    t0 = time.time()
    shell(serial, f"am start -n {PKG}/com.kernel.ai.MainActivity --es adb_harness_token {token} "
                  f"--es chat_input {shlex.quote(prompt)}")
    stopped = wait_for_stop(serial, before, timeout_s=turn.get("timeout_s", 420))
    xml, nodes, reply, reply_source = wait_for_reply(serial, prompt)
    ui_reply, ui_source = reply, reply_source
    if reply_source != "bubble":
        stored = db_reply(serial, prompt)
        if stored is not None:
            reply, reply_source = stored, "db"
    ev = events_text(serial).splitlines()[before:]
    rec = {
        "id": turn["id"],
        "build": build,
        "serial": serial,
        "prompt": prompt,
        "expected": turn.get("expected"),
        "reply": reply,
        "reply_source": reply_source,
        "ui_nodes": nodes,
        "generation_stopped": stopped,
        "wall_s": round(time.time() - t0, 1),
        "logcat": logcat_all(serial),
        "events": ev,
    }
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, f"{turn['id']}.json"), "w") as f:
        json.dump(rec, f, indent=2, ensure_ascii=False)
    with open(os.path.join(out_dir, f"{turn['id']}.ui.xml"), "w") as f:
        f.write(xml)
    return rec


NODE_RE = re.compile(r"<node ([^>]*?)/?>")
ATTR_RE = re.compile(r'([\w-]+)="([^"]*)"')
BOUNDS_RE = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def find_node(xml, **want):
    """First UI node whose attributes equal every `want` (keys use '-' as '_')."""
    for m in NODE_RE.finditer(xml):
        attrs = {k: html.unescape(v) for k, v in ATTR_RE.findall(m.group(1))}
        if all(attrs.get(k.replace("_", "-")) == v for k, v in want.items()):
            return attrs
    return None


def tap_node(serial, attrs):
    l, t, r, b = map(int, BOUNDS_RE.search(attrs["bounds"]).groups())
    shell(serial, f"input tap {(l + r) // 2} {(t + b) // 2}")


def adb_input_escape(piece):
    """Escape one ASCII chunk for `adb shell input text`: spaces become %s; shell specials are quoted."""
    return shlex.quote(piece.replace(" ", "%s"))


def type_typed(serial, text):
    """Type `text` into the focused field in <=120-char pieces, breaking at spaces."""
    pieces, rest = [], text
    while rest:
        cut = rest.rfind(" ", 0, 120) if len(rest) > 120 else len(rest)
        cut = cut if cut > 0 else min(120, len(rest))
        pieces.append(rest[:cut])
        rest = rest[cut:]
    for p in pieces:
        shell(serial, f"input text {adb_input_escape(p)}")
        time.sleep(0.5)


def nodes_attrs(xml):
    return [{k: html.unescape(v) for k, v in ATTR_RE.findall(m.group(1))} for m in NODE_RE.finditer(xml)]


def composer_of(xml):
    """The lowest EditText on the screen (the chat composer sits at the bottom), or None."""
    boxes = [a for a in nodes_attrs(xml) if a.get("class") == "android.widget.EditText"]
    if not boxes:
        return None
    return max(boxes, key=lambda a: int(BOUNDS_RE.search(a["bounds"]).group(2)))


def open_composer(serial, timeout_s=30):
    """Attributes of the empty chat composer once the chat screen is up, else None.

    Launching MainActivity without chat_input opens the conversation list, whose search box is also an
    EditText; the chat screen is the one that shows the 'Message Jandal…' placeholder. Right after launch
    neither is drawn yet, so poll up to timeout_s. On the list screen, tap 'New conversation' (at most twice)."""
    deadline = time.time() + timeout_s
    taps = 0
    while time.time() < deadline:
        xml = ui_dump_xml(serial)
        if "Message Jandal…" in nodes_of(xml):
            box = composer_of(xml)
            return box if box is not None and not box.get("text") else None
        new = find_node(xml, **{"content-desc": "New conversation"})
        if new is not None and taps < 2 and focus_is_jandal(serial):
            tap_node(serial, new)
            taps += 1
            time.sleep(2)
            continue
        time.sleep(1)
    return None


def typed_turn(serial, build, turn, out_dir, wipe=False):
    """One turn typed into the chat box (not `am start --es chat_input`).

    Keeps chat history: the harness path (`chat_input`) takes submitInitialQueryIfNeeded, which resets
    history on every turn. Fails closed (no send) when the composer, the typed text or Send is not found."""
    prompt = turn["prompt"]
    if not prompt.isascii() or "%" in prompt:
        return {"id": turn["id"], "error": "prompt must be printable ASCII without %"}
    if wipe:
        shell(serial, f"am force-stop {PKG}")
        shell(serial, f"am force-stop {PLAY_PKG}")
        restore_config(serial, os.environ.get("JANDAL_CONFIG", ""))
    if not ensure_focus(serial):
        return {"id": turn["id"], "error": "focus not on debug app"}
    box = open_composer(serial)
    if box is None:
        return {"id": turn["id"], "error": "chat composer not open (not on a chat screen)"}
    if not focus_is_jandal(serial):
        return {"id": turn["id"], "error": "focus lost before composer tap"}
    tap_node(serial, box)
    time.sleep(1)
    if not focus_is_jandal(serial):
        return {"id": turn["id"], "error": "focus lost before typing"}
    type_typed(serial, prompt)
    xml = ui_dump_xml(serial)
    box = composer_of(xml)
    if box is None or box.get("text") != prompt:
        return {"id": turn["id"], "error": "typed text not in composer; not sent"}
    send = find_node(xml, **{"content-desc": "Send"})
    if send is None or send.get("enabled") != "true":
        return {"id": turn["id"], "error": "Send not enabled; not sent"}
    before = len(events_text(serial).splitlines())
    shell(serial, "logcat -c")
    t0 = time.time()
    if not focus_is_jandal(serial):
        return {"id": turn["id"], "error": "focus lost before Send"}
    tap_node(serial, send)
    stopped = wait_for_stop(serial, before, timeout_s=turn.get("timeout_s", 420))
    xml, nodes, reply, reply_source = wait_for_reply(serial, prompt)
    ui_reply, ui_source = reply, reply_source
    if reply_source != "bubble":
        stored = db_reply(serial, prompt)
        if stored is not None:
            reply, reply_source = stored, "db"
    ev = events_text(serial).splitlines()[before:]
    rec = {
        "id": turn["id"], "build": build, "serial": serial, "input": "typed",
        "prompt": prompt, "expected": turn.get("expected"), "reply": reply, "reply_source": reply_source,
        "ui_reply": ui_reply, "ui_reply_source": ui_source,
        "ui_nodes": nodes, "generation_stopped": stopped, "wall_s": round(time.time() - t0, 1),
        "logcat": logcat_all(serial), "events": ev,
    }
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, f"{turn['id']}.json"), "w") as f:
        json.dump(rec, f, indent=2, ensure_ascii=False)
    with open(os.path.join(out_dir, f"{turn['id']}.ui.xml"), "w") as f:
        f.write(xml)
    return rec


def main():
    serial, build, plan_path, out_dir = sys.argv[1:5]
    with open(plan_path) as f:
        plan = json.load(f)
    for turn in plan["turns"]:
        rec = run_turn(serial, build, turn, out_dir, wipe=not turn.get("no_wipe", False))
        print(json.dumps({k: rec.get(k) for k in ("id", "error", "generation_stopped", "wall_s")}), flush=True)


if __name__ == "__main__":
    main()
