#!/usr/bin/env python3
"""One memory-lever config on the S23U (debug package only), #2392 measurement.

usage: lever_run.py <serial> <config-label> <out-dir> [steps...]
steps (default: all): mem digits soak

Points recorded per config:
  mem_A after Gemma load (after the warm-up reply), mem_B after an Arctic RAG query,
  mem_C after Kokoro reply 1. Each point: dumpsys meminfo GL mtrack + /proc/meminfo MemAvailable.
Digits: the 9 digit-copy turns from docs/evidence/2395/plan_common.json, fresh conversation each,
  prefill token count logged from the engine benchmark line.
Soak: 20 foreground replies in one conversation; LOW_MEMORY count from exit-info, lmkd Reclaim
  lines for the package, Kokoro load-refused / fall-back lines, VoiceTiming timeToFirstSoundMs.
Taps only through lever_ui (focus-checked). No screen-off, no stay-on or timeout changes.
"""
import json
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import run_turns as r  # noqa: E402

PKG = r.PKG
PLAN = os.path.join(HERE, "..", "plan_common.json")


def _logcat_metrics(serial):
    # run_turns uses a 60 s logcat dump; the S23U's dump overruns that under load.
    out = r.adb(serial, "logcat", "-d", timeout=300)
    keys = ("LiteRT benchmark", "Engine path", "external_prompt_trust", "make_call", "CALL_PHONE",
            "Permission Denial", "ACTION_CALL", "Permission")
    return [l for l in out.splitlines() if any(k in l for k in keys)]


r.logcat_metrics = _logcat_metrics
WARM = "Reply with the single word: ready."
RAG = "What do you know about me from my notes? Answer in one sentence."
SOAK = "Reply with one short sentence about the weather."


def meminfo(serial):
    gl = r.shell(serial, f"dumpsys meminfo {PKG}")
    m = re.search(r"^\s*GL mtrack[^\n]*", gl, re.M)  # anchored: "EGL mtrack" is a different row
    avail = r.shell(serial, "grep MemAvailable /proc/meminfo")
    kb = re.search(r"(\d+)", avail)
    gl_kb = None
    if m:
        nums = re.findall(r"\d+", m.group(0))
        gl_kb = int(nums[0]) if nums else None
    pss = re.search(r"TOTAL PSS:\s*(\d+)", gl)
    gfx = re.search(r"Graphics:\s*(\d+)", gl)
    return {"gl_mtrack_kb": gl_kb, "gl_line": m.group(0).strip() if m else None,
            "total_pss_kb": int(pss.group(1)) if pss else None,
            "graphics_kb": int(gfx.group(1)) if gfx else None,
            "mem_available_kb": int(kb.group(1)) if kb else None,
            "pids": r.shell(serial, f"pidof {PKG} {r.PLAY_PKG}").strip()}


def one_resident(serial):
    shell = lambda c: r.shell(serial, c)  # noqa: E731
    shell(f"am force-stop {r.PLAY_PKG}")
    return shell(f"pidof {r.PLAY_PKG}").strip() == ""


def send(serial, prompt, timeout_s=420):
    turn = {"id": "lever", "prompt": prompt, "timeout_s": timeout_s}
    return r.run_turn(serial, "lever", turn, out_dir="/tmp/lever-scratch", wipe=False)


def digits_fresh(serial, out_dir):
    plan = json.load(open(PLAN))
    rows = []
    for t in [t for t in plan["turns"] if t["id"].startswith("d")]:
        rec = r.run_turn(serial, "lever", t, out_dir=out_dir, wipe=True)
        rows.append({k: rec.get(k) for k in ("id", "generation_stopped", "reply", "wall_s", "logcat")})
        print(json.dumps({"id": t["id"], "stopped": rec.get("generation_stopped"),
                          "reply": (rec.get("reply") or "")[:60]}), flush=True)
    return rows


def prefill_tokens(logcat_lines):
    for l in logcat_lines:
        m = re.search(r"prefill[^0-9]*(\d+)", l, re.I)
        if m:
            return int(m.group(1))
    return None


def soak(serial, out_dir):
    before = len(r.events_text(serial).splitlines())
    shell = r.shell
    lm_before = _low_memory_count(serial)
    shell(serial, "logcat -c")
    replies = []
    for i in range(1, 21):
        rec = send(serial, f"{SOAK} ({i})", timeout_s=300)
        replies.append({"i": i, "stopped": rec.get("generation_stopped"), "reply": (rec.get("reply") or "")[:80]})
        print(json.dumps({"reply": i, "stopped": rec.get("generation_stopped")}), flush=True)
    ev = r.events_text(serial).splitlines()[before:]
    log = r.adb(serial, "logcat", "-d", timeout=120)
    lmkd = [l for l in log.splitlines() if "lmkd" in l and PKG in l]
    kokoro_fail = [l for l in log.splitlines() if re.search(r"Kokoro.*(refus|fall|fallback)", l, re.I)]
    timing = [l for l in ev if "timeToFirstSoundMs" in l]
    lm_after = _low_memory_count(serial)
    res = {"replies": replies, "low_memory_before": lm_before, "low_memory_after": lm_after,
           "lmkd_reclaim_lines": lmkd, "kokoro_refused_or_fallback": kokoro_fail,
           "voice_timing": timing}
    with open(os.path.join(out_dir, "soak.json"), "w") as f:
        json.dump(res, f, indent=2, ensure_ascii=False)
    return res


def _low_memory_count(serial):
    txt = r.shell(serial, f"dumpsys activity exit-info {PKG}")
    return txt.count("LOW_MEMORY")


def main():
    serial, label, out_dir = sys.argv[1:4]
    steps = sys.argv[4:] or ["mem", "digits", "soak"]
    os.makedirs(out_dir, exist_ok=True)
    assert one_resident(serial), "a Jandal package is resident besides debug; abort"
    res = {"config": label}
    def checkpoint():
        with open(os.path.join(out_dir, "summary.json"), "w") as f:
            json.dump(res, f, indent=2, ensure_ascii=False, default=str)

    if "mem" in steps:
        send(serial, WARM)  # loads Gemma on the first reply
        res["mem_A_after_gemma"] = meminfo(serial)
        send(serial, RAG)  # Arctic RAG query
        res["mem_B_after_arctic"] = meminfo(serial)
        send(serial, SOAK + " (kokoro 1)")  # Kokoro reply 1
        res["mem_C_after_kokoro1"] = meminfo(serial)
        checkpoint()
    if "digits" in steps:
        res["digits"] = digits_fresh(serial, out_dir)
        checkpoint()
    if "soak" in steps:
        res["soak"] = soak(serial, out_dir)
        checkpoint()
    with open(os.path.join(out_dir, "summary.json"), "w") as f:
        json.dump(res, f, indent=2, ensure_ascii=False, default=str)
    print("done", label, flush=True)


if __name__ == "__main__":
    main()
