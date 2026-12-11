#!/usr/bin/env python3
"""Long-chat driver for #2419 (thinking-only turns near the context window).

Starts a new chat on the phone, then sends long digit-only turns (default 2,050 digits) through the debug
harness intent extra until the native token count reaches --target-native or --max-turns is hit. After each
turn it waits for `turn_context` (completed or blank turn) or the blank-response fallback, and writes the
filtered KernelAI / KernelOOM / LiteRtInferenceEngine lines to --out.

Debug build only (ai.jandal.assistant.debug). Stdlib only. The screen must be on. Before every tap or send the
driver checks that the focused window is Jandal, and aborts otherwise. Digits are random and hold no personal data.

Example:
  ANDROID_SERIAL=<serial> python3 scripts/device/long_chat_thinking_driver.py --out <file> --max-turns 8
"""
import argparse
import os
import random
import re
import shlex
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET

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


def wait_turn(serial, timeout):
    deadline = time.time() + timeout
    log = ""
    while time.time() < deadline:
        time.sleep(15)
        log = adb(serial, "logcat", "-d", "-s", *LOG_TAGS, timeout=120)
        if TURN_DONE.search(log):
            break
    return log


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--digits", type=int, default=2050)
    ap.add_argument("--target-native", type=int, default=6900)
    ap.add_argument("--max-turns", type=int, default=8)
    ap.add_argument("--turn-timeout", type=int, default=900)
    args = ap.parse_args()
    serial = os.environ.get("ANDROID_SERIAL") or os.environ.get("ADB_SERIAL")
    if not serial:
        sys.exit("set ANDROID_SERIAL")
    rng = random.Random(2419)
    with open(args.out, "w", encoding="utf8") as out:
        out.write(f"new_chat_tapped={new_chat(serial)}\n")
        for turn in range(1, args.max_turns + 1):
            text = "".join(rng.choice("0123456789") for _ in range(args.digits))
            adb(serial, "logcat", "-c")
            sent_at = time.time()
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
