"""Tool-calling run for #2392 A vs B.

Usage: tool_run.py <serial> <label> [--mode early|deep] [--only ids]

Reuses run_turns.run_turn per turn; reads KernelAI logcat after each turn for
  verbose_tool_call: name=<skill> request=<json>      (debug build with the harness token; DebugVerboseLog, KernelAIToolSet.kt setLastToolCall)
and the JandalEvents stream for engine init_stage READY (config verification).
Battery/heat rules: start >=40% (wait), stop <25%, pause 10 min per 20 min of generation,
pause 10 min above 42 C.
"""

import json, os, re, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import run_turns as r  # noqa: E402
import quality_run as q  # noqa: E402

PROMPTS = os.path.join(HERE, "tool_prompts.json")
GEN_CAP_S = 20 * 60
PAUSE_S = 10 * 60


def battery(serial):
    out = subprocess.run(["adb", "-s", serial, "shell", "dumpsys battery"], capture_output=True, text=True).stdout
    level = int(re.search(r"level: (\d+)", out).group(1))
    status = int(re.search(r"status: (\d+)", out).group(1))
    temp = int(re.search(r"temperature: (\d+)", out).group(1)) / 10
    usb = "USB powered: true" in out
    return level, status, temp, usb


def sleep_screen_off(serial):
    subprocess.run(["adb", "-s", serial, "shell", "input keyevent KEYCODE_SLEEP"], capture_output=True)


def wake(serial):
    subprocess.run(["adb", "-s", serial, "shell", "input keyevent KEYCODE_WAKEUP"], capture_output=True)
    subprocess.run(["adb", "-s", serial, "shell", "wm dismiss-keyguard"], capture_output=True)


def gate(serial, state):
    # Checked before every turn. Heat rule (owner): at >=42 C, screen off and wait until below 39 C;
    # TTFT is skewed by throttling, so the temperature of each turn is recorded by the caller.
    while True:
        level, status, temp, usb = battery(serial)
        if level < 25:
            raise SystemExit(f"STOP: battery {level}% below 25%")
        if temp >= 42.0:
            print(f"pause: {temp} C at or above 42; screen off until below 39", flush=True)
            sleep_screen_off(serial)
            while temp >= 39.0:
                time.sleep(60)
                level, status, temp, usb = battery(serial)
                if level < 25:
                    raise SystemExit(f"STOP: battery {level}% below 25%")
            print(f"resume: {temp} C", flush=True)
            wake(serial)
            continue
        if state["gen_s"] >= GEN_CAP_S:
            print("pause: 10 min after 20 min generation", flush=True)
            state["gen_s"] = 0
            time.sleep(PAUSE_S)
            continue
        return level, temp


def logcat_kernel(serial):
    return subprocess.run(["adb", "-s", serial, "logcat", "-d", "-s", "KernelAI", "LiteRtInferenceEngine:E"],
                          capture_output=True, text=True).stdout.splitlines()


TOOL_LINE = re.compile(r"verbose_tool_call: name=(\S+) request=(.*)$")


def config_lines(lines, events):
    ready = [e["raw"] for e in events if e["name"] == "init_stage" and "stage=READY" in e["raw"]]
    budget = [l for l in lines if "generation_context_budget" in l]
    cfg = {"ready": ready[-1].split("|", 3)[-1] if ready else None, "app_context_window": None}
    if budget:
        m = re.search(r"app_context_window=(\d+)", budget[-1])
        cfg["app_context_window"] = int(m.group(1)) if m else None
    return cfg

def gemma_calls(lines):
    calls = []
    for l in lines:
        m = TOOL_LINE.search(l)
        if m:
            calls.append({"skill": m.group(1), "raw_args": m.group(2)})
    return calls




def deny_calendar_dialog(serial):
    # Owner decision: deny calendar. Tap only the "Don't allow" button; never "Allow".
    dump = subprocess.run(["adb", "-s", serial, "shell", "uiautomator dump /sdcard/perm.xml >/dev/null 2>&1; cat /sdcard/perm.xml"],
                          capture_output=True, text=True).stdout
    if "com.android.permissioncontroller" not in dump or 'text="Don\'t allow"' not in dump:
        return False
    m = re.search(r'text="Don\'t allow"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', dump)
    x, y = (int(m.group(1)) + int(m.group(3))) // 2, (int(m.group(2)) + int(m.group(4))) // 2
    subprocess.run(["adb", "-s", serial, "shell", f"input tap {x} {y}"], check=True)
    time.sleep(2)
    return True


def main():
    serial, label = sys.argv[1], sys.argv[2]
    mode = sys.argv[sys.argv.index("--mode") + 1] if "--mode" in sys.argv else "early"
    only = set(sys.argv[sys.argv.index("--only") + 1].split(",")) if "--only" in sys.argv else None
    chunk_s = int(sys.argv[sys.argv.index("--chunk-min") + 1]) * 60 if "--chunk-min" in sys.argv else None
    prompts = json.load(open(PROMPTS))["prompts"]
    out_dir = os.path.join(HERE, label, mode)
    os.makedirs(out_dir, exist_ok=True)
    out_path = os.path.join(out_dir, "tool_results.json")
    # Resume: keep finished prompts, skip them (owner: do not restart finished prompts).
    results = json.load(open(out_path))["results"] if os.path.exists(out_path) else []
    done_ids = {e["id"] for e in results}
    state = {"gen_s": 0}
    chunk_t0 = time.time()
    # House rule (owner, 2026-12-07, amended): start a chunk at >=25%, stop below 25%; record start level.
    start_level, _, start_temp, _ = battery(serial)
    if start_level < 25:
        print(f"waiting for 25%: battery {start_level}% at chunk start", flush=True)
        return
    chunks_path = os.path.join(out_dir, "chunks.json")
    chunks = json.load(open(chunks_path))["chunks"] if os.path.exists(chunks_path) else []
    chunks.append({"label": label, "mode": mode, "started": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                   "battery_start_pct": start_level, "temp_start_c": start_temp})
    with open(chunks_path, "w") as f:
        json.dump({"chunks": chunks}, f, indent=2)
    for entry in prompts:
        if only and entry["id"] not in only:
            continue
        if entry["id"] in done_ids:
            continue
        if chunk_s and time.time() - chunk_t0 >= chunk_s:
            print("chunk limit reached; resume with the same command", flush=True)
            break
        turns_out = []
        for i, turn in enumerate(entry["turns"]):
            level, temp = gate(serial, state)
            r.shell(serial, "input keyevent KEYCODE_WAKEUP") if "Dozing" in r.shell(
                serial, "dumpsys power | grep -m1 mWakefulness") else None
            denied = deny_calendar_dialog(serial)
            rec = r.run_turn(serial, label, {"id": f"{entry['id']}-t{i + 1}", "prompt": turn["text"],
                                             "timeout_s": 420}, out_dir=out_dir, wipe=(i == 0))
            if "error" in rec:
                # Do not read logcat: its buffer still holds the previous turn's tool calls.
                raise SystemExit(f"STOP at {entry['id']}-t{i + 1}: {rec['error']} (not recorded)")
            denied = denied or deny_calendar_dialog(serial)
            lines = logcat_kernel(serial)
            events = q.parse_events(rec.get("events", []))
            route, _ = q.classify(events)
            calls = gemma_calls(lines)
            wall = rec.get("wall_s") or 0
            state["gen_s"] += wall
            turns_out.append({
                "turn": i + 1, "prompt": turn["text"], "expect": turn.get("expect"),
                "reply": rec.get("reply"), "generation_stopped": rec.get("generation_stopped"),
                "wall_s": wall, "route": route, "gemma_tool_calls": calls,
                "permission_denied": denied, "execution_note": "execution blocked: permission denied" if denied else None,
                "config": config_lines(lines, events), "battery_level": level, "temp_c": temp,
                "benchmark": q.benchmark(rec.get("logcat", [])),
            })
            print(json.dumps({"entry": entry["id"], "turn": i + 1, "route": route,
                              "calls": [c["skill"] for c in calls], "wall_s": wall}), flush=True)
        results.append({"id": entry["id"], "category": entry["category"], "turns": turns_out})
        with open(os.path.join(out_dir, "tool_results.json"), "w") as f:
            json.dump({"label": label, "mode": mode, "serial": serial, "results": results},
                      f, indent=2, ensure_ascii=False)
    print("done", label, mode, flush=True)


if __name__ == "__main__":
    main()
