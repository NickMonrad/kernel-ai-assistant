#!/usr/bin/env python3
"""Screen-off-during-generation check for PR #2395 (debug package only).

Per run: fresh conversation (DB wipe), send the digit-copy prompt, after SLEEP_AFTER_S seconds
send KEYCODE_SLEEP (screen off, no timeout change), hold OFF_S seconds, wake, wait for
generation to stop, and record the app pid before/after plus the reply.

usage: screen_off_turns.py <serial> <build-label> <out-dir> <runs>
"""
import json
import os
import shlex
import sys
import time

sys.path.insert(0, os.path.dirname(__file__))
import run_turns as r  # noqa: E402

PROMPT = ("Copy the following digits exactly and output only the copy: "
          "9023718465029371846202937158401926384710")
SLEEP_AFTER_S = 8
OFF_S = 30


def pid_of(serial):
    return r.shell(serial, f"pidof {r.PKG}").strip()


def main():
    serial, build, out_dir, runs = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])
    os.makedirs(out_dir, exist_ok=True)
    for i in range(1, runs + 1):
        turn_id = f"screenoff-{i}"
        r.shell(serial, f"am force-stop {r.PKG}")
        r.shell(serial, f"am force-stop {r.PLAY_PKG}")
        r.run_as(serial, "rm -f databases/kernel_db databases/kernel_db-shm databases/kernel_db-wal")
        if not r.ensure_focus(serial):
            print(json.dumps({"id": turn_id, "error": "focus not on debug app"}), flush=True)
            continue
        before = len(r.events_text(serial).splitlines())
        token = r.run_as(serial, "cat files/adb_harness_token").strip()
        r.shell(serial, f"am start -n {r.PKG}/com.kernel.ai.MainActivity --es adb_harness_token {token} "
                        f"--es chat_input {shlex.quote(PROMPT)}")
        pid_before = pid_of(serial)
        time.sleep(SLEEP_AFTER_S)
        r.shell(serial, "input keyevent KEYCODE_SLEEP")
        time.sleep(OFF_S)
        pid_after_off = pid_of(serial)
        r.shell(serial, "input keyevent KEYCODE_WAKEUP")
        stopped = r.wait_for_stop(serial, before, timeout_s=420)
        xml, nodes, reply = r.wait_for_reply(serial, PROMPT)
        ev = r.events_text(serial).splitlines()[before:]
        rec = {
            "id": turn_id, "build": build, "serial": serial, "prompt": PROMPT,
            "pid_before": pid_before, "pid_after_screen_off": pid_after_off,
            "pid_end": pid_of(serial), "process_survived": bool(pid_before) and pid_before == pid_after_off,
            "generation_stopped": stopped, "reply": reply, "ui_nodes": nodes, "events": ev,
            "logcat": r.logcat_metrics(serial),
        }
        with open(os.path.join(out_dir, f"{turn_id}.json"), "w") as f:
            json.dump(rec, f, indent=2, ensure_ascii=False)
        with open(os.path.join(out_dir, f"{turn_id}.ui.xml"), "w") as f:
            f.write(xml)
        print(json.dumps({k: rec[k] for k in ("id", "pid_before", "pid_after_screen_off", "pid_end",
                                              "process_survived", "generation_stopped")}), flush=True)


if __name__ == "__main__":
    main()
