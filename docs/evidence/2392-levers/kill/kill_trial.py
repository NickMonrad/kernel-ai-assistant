#!/usr/bin/env python3
"""Kill-survival trial for #2392 (debug package, S23U). Not part of the quality set.

usage: kill_trial.py <serial> <lock-dir> <cfgA|cfgB> <probe|trial> <trial-no> <out-dir>

probe: screen stays on for the whole turn; records generation time (must run well past 2 s).
trial: the screen is put to sleep within 2 s of Send; waits up to 120 s, then wakes the device.
Both: force-stop, restore the config snapshot, open the chat, type the prompt (kill_prompt.json),
check the composer text and Send, tap Send. Records process liveness, lmkd/am_kill lines,
exit-info, generation events, the reply from the Room DB, battery and temperature.
Takes the device lock as the directory <lock-dir> (os.mkdir; the documented protocol in README "Scripts"). Exits with "device lock held" if it exists. Writes <lock-dir>/owner (AGENT_ID, pid, time) and removes the directory on exit only if owner still holds this run's token.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as rt  # noqa: E402

PROMPT = json.load(open(os.path.join(HERE, "kill_prompt.json"), encoding="utf-8"))["prompt"]


def battery(serial):
    out = rt.shell(serial, "dumpsys battery")
    level = re.search(r"level: (\d+)", out)
    temp = re.search(r"temperature: (\d+)", out)
    return int(level.group(1)), int(temp.group(1)) / 10


def pid_of(serial):
    return rt.shell(serial, f"pidof {rt.PKG}").strip()


def acquire(lock_dir, agent):
    os.mkdir(lock_dir)  # FileExistsError: another run holds the device
    token = f"agent={agent} pid={os.getpid()} t={time.time():.3f}"
    try:
        with open(os.path.join(lock_dir, "owner"), "w", encoding="utf-8") as f:
            f.write(token + "\n")
    except BaseException:
        shutil.rmtree(lock_dir, ignore_errors=True)
        raise
    return token


def release(lock_dir, token):
    try:
        with open(os.path.join(lock_dir, "owner"), encoding="utf-8") as f:
            owner = f.read().strip()
    except FileNotFoundError:
        return
    if owner == token:
        shutil.rmtree(lock_dir)


def main():
    serial, lock_dir, cfg, mode, trial_no, out_dir = sys.argv[1:7]
    try:
        token = acquire(lock_dir, os.environ.get("AGENT_ID", "unset"))
    except FileExistsError:
        raise SystemExit(f"device lock held: {lock_dir}")
    try:
        run(serial, cfg, mode, trial_no, out_dir)
    finally:
        release(lock_dir, token)


def run(serial, cfg, mode, trial_no, out_dir):
    os.environ["JANDAL_CONFIG"] = cfg
    level, temp = battery(serial)
    if level < 25:
        raise SystemExit(f"battery {level}% below the 25% start gate")
    if temp >= 42:
        raise SystemExit(f"temperature {temp} C at/above the 42 C pause")

    rt.shell(serial, f"am force-stop {rt.PKG}")
    rt.shell(serial, f"am force-stop {rt.PLAY_PKG}")
    rt.restore_config(serial, cfg)
    rt.shell(serial, "logcat -c")
    if not rt.ensure_focus(serial):
        raise SystemExit("focus not on debug app")
    box = rt.open_composer(serial)
    if box is None:
        raise SystemExit("chat composer not open")
    rt.tap_node(serial, box)
    time.sleep(1)
    rt.type_typed(serial, PROMPT)
    xml = rt.ui_dump_xml(serial)
    comp = rt.composer_of(xml)
    if comp is None or comp.get("text") != PROMPT:
        raise SystemExit("typed text not in composer; not sent")
    send = rt.find_node(xml, **{"content-desc": "Send"})
    if send is None or send.get("enabled") != "true":
        raise SystemExit("Send not enabled; not sent")

    events_before = len(rt.events_text(serial).splitlines())
    exit_before = rt.shell(serial, f"dumpsys activity exit-info {rt.PKG}")
    rt.shell(serial, "logcat -c")
    pid0 = pid_of(serial)
    t_send = time.time()
    rt.tap_node(serial, send)
    slept_at = None
    if mode == "trial":
        if time.time() - t_send > 2:
            raise SystemExit("send-to-sleep exceeded 2 s")
        rt.shell(serial, "input keyevent KEYCODE_SLEEP")
        slept_at = time.time() - t_send

    timeline = []
    killed_at = None
    stop_at = None
    deadline = t_send + (120 if mode == "trial" else 300)
    while time.time() < deadline:
        time.sleep(3)
        now = time.time() - t_send
        ev = rt.events_text(serial).splitlines()[events_before:]
        if stop_at is None and any("generation_fg|outcome=STOPPED" in l for l in ev):
            stop_at = now
        pid = pid_of(serial)
        wake = rt.shell(serial, "dumpsys power | grep -o 'mWakefulness=[A-Za-z]*' | head -1").strip()
        timeline.append((round(now, 1), pid, wake))
        if pid0 and not pid and killed_at is None:
            killed_at = now
        if stop_at is not None and mode == "probe":
            break
        if stop_at is not None and mode == "trial" and now >= 120 - 1:
            break

    if mode == "trial":
        rt.shell(serial, "input keyevent KEYCODE_WAKEUP")
        rt.shell(serial, "wm dismiss-keyguard")
    if mode == "trial" and stop_at is None and killed_at is None:
        # Still generating at 120 s: wait a bounded extra period for the stop event, then record.
        for _ in range(40):
            time.sleep(3)
            ev = rt.events_text(serial).splitlines()[events_before:]
            if any("generation_fg|outcome=STOPPED" in l for l in ev):
                stop_at = time.time() - t_send
                break

    ev = rt.events_text(serial).splitlines()[events_before:]
    logcat = rt.shell(serial, "logcat -d -v time")
    kill_lines = [l for l in logcat.splitlines() if rt.PKG in l and re.search(r"lmk|am_kill|kill|Killing|died", l, re.I)]
    kill_lines += [l for l in logcat.splitlines() if "lmkd" in l and "ai.jandal" in l]
    engine_err = [l for l in logcat.splitlines() if "LiteRtInferenceEngine" in l and " E " in l]
    exit_after = rt.shell(serial, f"dumpsys activity exit-info {rt.PKG}")
    time.sleep(5)
    level_after, temp_after = battery(serial)

    reply = rt.db_reply(serial, PROMPT)
    ui = rt.ui_dump_xml(serial)
    ui_nodes = rt.nodes_of(ui)
    rec = {
        "config": cfg, "mode": mode, "trial": int(trial_no), "prompt_id": "kill-long", "prompt": PROMPT,
        "pid_before_send": pid0, "pid_after": pid_of(serial),
        "slept_at_s": slept_at, "killed": killed_at is not None, "time_to_kill_s": killed_at,
        "generation_stopped_at_s": stop_at, "reply_completed": reply is not None and bool(reply) and any("generation_fg|outcome=STOPPED" in l for l in ev),
        "reply_chars": len(reply or ""), "reply_head": (reply or "")[:200],
        "engine_error_lines": engine_err[:5], "kill_lines": kill_lines[:20],
        "events": ev,
        "battery_before": level, "temp_before_c": temp, "battery_after": level_after, "temp_after_c": temp_after,
        "exit_info_new": exit_after[len(exit_before):] if exit_after.startswith(exit_before) else exit_after,
        "timeline": timeline,
        "ui_nodes_tail": ui_nodes[-6:],
    }
    os.makedirs(out_dir, exist_ok=True)
    name = f"{cfg}-{mode}-{trial_no}.json"
    with open(os.path.join(out_dir, name), "w", encoding="utf-8") as f:
        json.dump(rec, f, indent=2, ensure_ascii=False)
    print(json.dumps({k: rec[k] for k in ("config", "mode", "trial", "killed", "time_to_kill_s",
                                          "generation_stopped_at_s", "reply_completed", "reply_chars")}))


if __name__ == "__main__":
    main()
