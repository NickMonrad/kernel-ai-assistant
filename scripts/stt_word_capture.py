#!/usr/bin/env python3
"""Word-level speech-to-text capture for #2285 (event-driven, two phones).

One phone (--listener) runs the debug Jandal build in chat. The other (--player) plays one clip per trial through
VLC into the listener's microphone. Per trial:
  1. tap the chat PTT button on the listener (tap_ptt; PTT is idle-only, so it waits up to 20 s for it);
  2. wait for the UI state "Listening, speak now" (wait_ui): the mic-open event for the chat path, which logs no
     startListening line;
  3. only then play the clip on the player;
  4. wait for the final transcript line `STT glossary raw="..." corrected="..."` logged after this trial's start;
  5. record engine, word id, voice, raw text and corrected text. Chat one-shot capture ends on its own, so no release.

The engine and asr4all size come from the debug-only SttEngineProbeReceiver (DUMP, adb shell). The transcript line is
the existing SelectableVoiceInputController log; no new logging is added.

Results are private: they hold heard text and are written under --out (never into git or issues). Publish only the
aggregates from `--report`.

Examples:
  stt_word_capture.py run --listener <listener-serial> --player <player-serial> --engine AndroidNative --label native-s23u \
      --clips <private-clips-dir> --out <private-clips-dir>/runs
  stt_word_capture.py report --out <private-clips-dir>/runs
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import threading
import time
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path

PKG = "ai.jandal.assistant.debug"
PROBE = f"{PKG}/com.kernel.ai.debug.stt.SttEngineProbeReceiver"
FINAL = re.compile(r'STT glossary raw="(.*)" corrected="(.*)"$')
WORDS = Path(__file__).with_name("stt_te_reo_words.json")


def adb(serial: str, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True)


def pids(serial: str) -> set[int]:
    return {int(x) for x in adb(serial, "shell", "pidof", PKG).stdout.split() if x.isdigit()}


class Logcat:
    def __init__(self, serial: str) -> None:
        self.serial = serial
        self.lines: list[str] = []
        self.pids: set[int] = set()
        adb(serial, "logcat", "-c")
        self.proc = subprocess.Popen(
            ["adb", "-s", serial, "logcat", "-v", "epoch",
             "KernelAI:V", "Asr4allSTT:V", "SelectableVoiceInput:V", "*:S"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, bufsize=1)
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self) -> None:
        for line in self.proc.stdout:
            self.lines.append(line.rstrip("\n"))

    def _ours(self, line: str) -> bool:
        parts = line.split()
        return len(parts) > 1 and parts[1].isdigit() and int(parts[1]) in self.pids

    def wait_for(self, pattern: re.Pattern, start: int, timeout: float) -> str | None:
        t0 = time.time()
        while time.time() - t0 < timeout:
            for line in self.lines[start:]:
                if self._ours(line) and pattern.search(line):
                    return line
            time.sleep(0.1)
        return None


def ui_dump(serial: str) -> str:
    return adb(serial, "exec-out", "uiautomator", "dump", "/dev/tty").stdout


def ptt_point(serial: str) -> tuple[int, int] | None:
    # One-shot chat PTT is a tap target (ChatScreen.kt "PTT" Surface, visible only while idle).
    m = re.search(r'<node[^>]*text="PTT"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui_dump(serial))
    if not m:
        return None
    a, b, c, d = map(int, m.groups())
    return (a + c) // 2, (b + d) // 2


def wait_ui(serial: str, text: str, timeout: float) -> bool:
    t0 = time.time()
    while time.time() - t0 < timeout:
        if f'text="{text}"' in ui_dump(serial):
            return True
        time.sleep(0.5)
    return False


def cancel_point(serial: str) -> tuple[int, int] | None:
    # A previous turn still running hides PTT; "Cancel response" stops it.
    m = re.search(r'<node[^>]*content-desc="Cancel response"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui_dump(serial))
    if not m:
        return None
    a, b, c, d = map(int, m.groups())
    return (a + c) // 2, (b + d) // 2


def tap_ptt(serial: str) -> bool:
    # PTT is absent while a reply is streaming; cancel the running turn, then wait for PTT to return.
    t0 = time.time()
    pt = ptt_point(serial)
    while pt is None and time.time() - t0 < 20:
        cp = cancel_point(serial)
        if cp:
            adb(serial, "shell", "input", "tap", str(cp[0]), str(cp[1]))
        time.sleep(0.5)
        pt = ptt_point(serial)
    if pt is None:
        return False
    adb(serial, "shell", "input", "tap", str(pt[0]), str(pt[1]))
    return True


def play(player: str, remote_name: str) -> None:
    adb(player, "shell", "am", "start", "-n", "org.videolan.vlc/.StartActivity",
        "-a", "android.intent.action.VIEW", "-d", f"file:///sdcard/Music/{remote_name}", "-t", "audio/wav")


def set_engine(listener: str, engine: str, size: str | None) -> None:
    args = ["shell", "am", "broadcast", "-n", PROBE, "--es", "engine", engine]
    if size:
        args += ["--es", "size", size]
    adb(listener, *args)
    time.sleep(2)  # DataStore write; the next mic-open reads the new engine


def normalise(text: str) -> str:
    s = unicodedata.normalize("NFKD", text.lower())
    s = "".join(ch for ch in s if not unicodedata.combining(ch))
    s = re.sub(r"[^a-z ]+", " ", s)
    return " ".join(s.split())


def run(args: argparse.Namespace) -> None:
    words = json.loads(WORDS.read_text())["words"]
    manifest = json.loads((Path(args.clips) / "manifest.json").read_text())["clips"]
    voices = args.voices.split(",")
    clips = [c for c in manifest if c["file"].split("/")[0] in voices]
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    results_path = out / f"results_{args.label}.jsonl"
    set_engine(args.listener, args.engine, args.size)
    lc = Logcat(args.listener)
    lc.pids = pids(args.listener)
    if not lc.pids:
        raise SystemExit(f"{PKG} is not running on {args.listener}; open a chat with a PTT button first")
    remote_dir = "/sdcard/Music/stt2285"
    adb(args.player, "shell", "mkdir", "-p", remote_dir)
    for clip in clips:
        local = Path(args.clips) / clip["file"]
        rel = f"stt2285/{clip['file'].replace('/', '_')}"
        adb(args.player, "push", str(local), f"/sdcard/Music/{rel}")
        rec = {"label": args.label, "engine": args.engine, "size": args.size, "voice": clip["voice"],
               "word_id": clip["word_id"], "target": clip["text"], "clip": clip["file"]}
        start = len(lc.lines)
        if not tap_ptt(args.listener):
            rec["result"] = "NO_PTT_BUTTON"
            (out / f"ui_{args.label}_{clip['word_id']}_{clip['voice'].split()[-1]}.xml").write_text(ui_dump(args.listener))
        elif not wait_ui(args.listener, "Listening, speak now", 15):
            rec["result"] = "MIC_NOT_OPEN"
        else:
            # UI state "Listening, speak now" is the mic-open event (chat path logs no startListening line).
            time.sleep(0.15)
            play(args.player, rel)
            final = lc.wait_for(FINAL, start, args.timeout)
            if final is None:
                rec["result"] = "NO_TRANSCRIPT"
            else:
                m = FINAL.search(final)
                rec["raw"], rec["corrected"] = m.group(1), m.group(2)
                rec["result"] = "OK"
        with results_path.open("a") as f:
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")
        print(json.dumps({k: rec.get(k) for k in ("word_id", "voice", "result", "corrected")}, ensure_ascii=False))
        time.sleep(args.gap)
    with (out / f"logcat_{args.label}.txt").open("w") as f:
        f.write("\n".join(lc.lines))
    lc.proc.terminate()


def report(args: argparse.Namespace) -> None:
    words = {w["id"]: w for w in json.loads(WORDS.read_text())["words"]}
    rows = []
    for path in sorted(Path(args.out).glob("results_*.jsonl")):
        rows += [json.loads(line) for line in path.read_text().splitlines() if line.strip()]
    by_engine: dict[tuple, Counter] = defaultdict(Counter)
    per_word: dict[tuple, Counter] = defaultdict(Counter)
    for r in rows:
        key = (r["label"],)
        n_key = (r["label"], r["word_id"])
        by_engine[key]["n"] += 1
        if r["result"] != "OK":
            by_engine[key]["not_ok"] += 1
            per_word[n_key]["n"] += 1
            continue
        raw_ok = normalise(r["target"]) in normalise(r["raw"])
        cor_ok = normalise(r["target"]) in normalise(r["corrected"])
        by_engine[key]["raw_ok"] += raw_ok
        by_engine[key]["corrected_ok"] += cor_ok
        per_word[n_key]["n"] += 1
        per_word[n_key]["raw_ok"] += raw_ok
        per_word[n_key]["corrected_ok"] += cor_ok
    print("engine | trials | not OK | raw exact | after glossary")
    for (label,), c in sorted(by_engine.items()):
        ok = c["n"] - c["not_ok"]
        print(f"{label} | {c['n']} | {c['not_ok']} | {c['raw_ok']}/{ok} | {c['corrected_ok']}/{ok}")
    print("\nlabel | word | target | n | raw ok | after glossary")
    for (label, wid), c in sorted(per_word.items()):
        print(f"{label} | {wid} | {words[wid]['text']} | {c['n']} | {c['raw_ok']} | {c['corrected_ok']}")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--listener", required=True)
    r.add_argument("--player", required=True)
    r.add_argument("--engine", required=True, help="VoiceInputEngine name, e.g. AndroidNative, Asr4all, Auto")
    r.add_argument("--size", choices=["S", "M", "L"], help="asr4all size; only for Asr4all/Auto")
    r.add_argument("--label", required=True)
    r.add_argument("--clips", required=True, help="directory with manifest.json from generate_te_reo_tts_clips.py")
    r.add_argument("--voices", default="mi,en")
    r.add_argument("--out", required=True)
    r.add_argument("--timeout", type=float, default=30.0)
    r.add_argument("--gap", type=float, default=3.0)
    r.set_defaults(func=run)
    p = sub.add_parser("report")
    p.add_argument("--out", required=True)
    p.set_defaults(func=report)
    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
