#!/usr/bin/env python3
"""One context-window check on the S23U: memory phases, then typed turns.

Usage: window_check.py <serial> <cfg> <label>   (cfg in cfg7000|cfg6000, snapshot registered in run_turns)

1. Restore the window snapshot, relaunch, read the engine cap line.
2. Memory phases (lever_run.py mem): after Gemma load, after Arctic RAG, after Kokoro reply.
3. Typed turns, each entry from a restored fresh chat:
   plain x3 (one chat), t02 (one turn), s01 (turn 1 and 2).
Heat gate (tool_run.gate) runs before every turn; temp_c and battery are recorded per turn.
"""
import json
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "scripts"))
import tool_run as t  # noqa: E402
import run_turns as r  # noqa: E402

PLAIN = ["What is two plus two? Answer with the number only.",
         "What is the capital of France? One word.",
         "What is seven times six? Number only."]
T02 = "My flight leaves early on Thursday, so could you have my phone sound at quarter to seven that morning?"
S01_T1 = "Could you set something up so I know when the timer's up? Eight minutes, the tea is brewing."
CAP = re.compile(r"resolved_token_cap=\d+[^\n]*")
PREC = re.compile(r"(activation|precision)=\S+[^\n]*")
RESET = ("CONV_REBUILD_TRIGGER", "proactive_reset=true", "Context truncated", "history_replay_skipped=true")


def turn_rec(serial, label, out_dir, tid, prompt, wipe):
    t.gate(serial, {"gen_s": 0})
    level, _, temp, _ = t.battery(serial)
    rec = r.typed_turn(serial, label, {"id": tid, "prompt": prompt, "timeout_s": 420},
                       out_dir=out_dir, wipe=wipe)
    if "error" in rec:
        raise SystemExit(f"STOP {tid}: {rec['error']}")
    logs = rec.get("logcat", [])
    return {"id": tid, "prompt": prompt, "reply": rec.get("reply"), "reply_source": rec.get("reply_source"),
            "generation_stopped": rec.get("generation_stopped"), "wall_s": rec.get("wall_s"),
            "battery_pct": level, "temp_c": temp,
            "resets": {k: sum(1 for l in logs if k in l) for k in RESET},
            "cap": [CAP.search(l).group(0)[:200] for l in logs if CAP.search(l)][:1],
            "precision": [PREC.search(l).group(0)[:200] for l in logs if PREC.search(l)][:1],
            "events": rec.get("events", [])}


def main():
    serial, cfg, label = sys.argv[1], sys.argv[2], sys.argv[3]
    os.environ["JANDAL_CONFIG"] = cfg
    out_dir = os.path.join(HERE, label, "window")
    os.makedirs(out_dir, exist_ok=True)
    out = {"config": cfg, "label": label, "turns": []}

    r.restore_config(serial, cfg)
    r.shell(serial, f"am force-stop {r.PKG}")
    r.shell(serial, f"am start -n {r.PKG}/com.kernel.ai.MainActivity")
    time.sleep(25)
    t.gate(serial, {"gen_s": 0})

    mem_dir = os.path.join(HERE, "..", "scripts")
    subprocess.run([sys.executable, os.path.join(mem_dir, "lever_run.py"), serial, label,
                    os.path.join(HERE, label), "mem"], check=True)
    mem = json.load(open(os.path.join(HERE, label, "summary.json")))
    out["memory"] = mem

    for i, p in enumerate(PLAIN):
        out["turns"].append(turn_rec(serial, label, out_dir, f"plain-{i + 1}", p, wipe=(i == 0)))
        print(json.dumps({"id": f"plain-{i + 1}", "reply": (out["turns"][-1]["reply"] or "")[:60]}), flush=True)
    out["turns"].append(turn_rec(serial, label, out_dir, "t02", T02, wipe=True))
    s01_t2 = json.load(open(os.path.join(HERE, "s23u-A-e4b-fp32-4000", "early", "s01-t2.json")))["prompt"]
    out["turns"].append(turn_rec(serial, label, out_dir, "s01-t1", S01_T1, wipe=True))
    out["turns"].append(turn_rec(serial, label, out_dir, "s01-t2", s01_t2, wipe=False))

    with open(os.path.join(out_dir, "window.json"), "w") as f:
        json.dump(out, f, indent=2, ensure_ascii=False)
    print("done", label, flush=True)


if __name__ == "__main__":
    main()
