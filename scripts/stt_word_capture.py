#!/usr/bin/env python3
"""Word-level speech-to-text capture for #2285 (event-driven, two phones).

One phone (--listener) runs the debug Jandal build in chat. The other (--player) plays one clip per trial through
VLC into the listener's microphone. Per trial:
  1. tap the chat PTT button on the listener (tap_ptt; PTT is idle-only, so it waits up to 20 s for it). The trial's log
     window starts just before that tap, so lines from a previous trial's retry stay outside it;
  2. wait up to 8 s for the mic to open (wait_listening, mic_open_index). Native requests audio focus before its
     recogniser is ready, so with its "STT_START_TIMING start" line in the window the mic counts as open only at a later
     "ready" line from the app or a later voice focus request (Asr4all takeover). Without a native start line, the app's
     first voice focus request opens it. The UI state "Listening, speak now" is a fallback only after 1 s with no native
     start. A focus hit is confirmed after 0.2 s. listen_ms is logged per trial;
  3. only then play the clip on the player;
  4. wait for the final transcript line `STT glossary raw="..." corrected="..."` logged after this trial's start;
  5. record engine, word id, voice, raw text and corrected text. Chat one-shot capture ends on its own, so no release.

The engine and asr4all size come from the debug-only SttEngineProbeReceiver (DUMP, adb shell). The receiver logs
`stt probe previous ... -> ...`; the driver aborts when that line does not appear (the installed build lacks the
receiver, or it refused). The engine is restored first, then the size. Selecting an asr4all size deletes the other
shipped size's files (one size on disk), so a size change is not reversible without a re-download. --size must already be
fully downloaded; the receiver refuses partial downloads. Each trial's route is read from its log and checked against
--engine for fixed engines. A route that another engine answered is recorded as ROUTE_MISMATCH (not a measurement of
--engine) and the run continues. The player's /sdcard/Music/stt2285 is removed. The transcript line is the existing
SelectableVoiceInputController log.

Playback level: the #2285 v4 measurement set the player's STREAM_MUSIC volume to 10 (`cmd media_session volume
--stream 3 --set 10`) and restored it to 2 afterwards. At volume 2 the Asr4all voice-activity check never armed on the
v4 renders (10 s no-speech); the driver does not set volume, so the operator must.

Results are private: they hold heard text and are written under --out (never into git or issues). Publish only the
aggregates from `--report`.

Clip manifest (`<clips>/manifest.json`), read by `run` and `manifest`. Written by generate_te_reo_tts_clips.py for the
espeak-ng clips, and by scripts/split_owner_recordings.py (`tereo` mode) for owner recordings (#2242, #2361):

  {
    "schema_version": 1,
    "clips": [
      {"file": "owner/W01.wav",         "word_id": "W01", "text": "tēnā koe", "voice": "owner", "variant": "alone"},
      {"file": "owner/W01_carrier.wav", "word_id": "W01", "text": "tēnā koe", "voice": "owner", "variant": "carrier"}
    ]
  }

  - file: path relative to <clips>, `<dir>/<name>.wav`, one directory deep. Must exist on disk. Files must be unique.
  - word_id: an id in stt_te_reo_words.json. text: the target the transcript is scored against (the bare word, even for a
    carrier clip, which says "I said <word>").
  - voice: a free label (the generator writes its espeak command here). `run --voices` filters on the directory part of
    `file`, so pass `--voices owner` for owner clips (the default `mi,en` is for the espeak-ng clips).
  - variant (optional, default "alone"): "alone" or "carrier". Copied into each result row.
  - Optional extra keys (for example sha256 from the generator) are ignored.

`stt_word_capture.py manifest --clips <dir> [--voices owner]` validates the manifest and lists its trials without a device.

Examples:
  stt_word_capture.py manifest --clips <private-clips-dir> --voices owner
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
PROBE_LOG = re.compile(r"stt probe previous engine=(\S+) size=(\S+) -> engine=(\S+) size=(\S+)")
ROUTE_AUTO = re.compile(r"Auto STT route=(\S+)")
EXPECTED_ROUTE = {"AndroidNative": "native", "Asr4all": "asr4all"}
LISTEN_TIMEOUT = 8.0
# Voice audio-focus request by the app (system_server logs it with the caller pid, and the caller's package in callingPack).
MIC_OPEN = re.compile(r"MediaFocusControl: requestAudioFocus\(\) from uid/pid \d+/(\d+) AA=USAGE_VOICE_COMMUNICATION")
# NativeAndroidVoiceInputController: focus is requested, then "start" is logged, then "ready" once the recogniser is ready.
NATIVE_START = re.compile(r"NativeVoiceInput: STT_START_TIMING start ")
NATIVE_READY = re.compile(r"NativeVoiceInput: STT_START_TIMING ready ")
# Asr4all takes a trial only when its engine loads or Selectable hands capture to it. "engine released" is not a route.
# "asr4all capture session" is logged once per asr4all capture (asr4allSessionLogLine), so a trial that reuses a loaded
# engine still shows its route.
ASR4ALL_ROUTE = re.compile(r"Asr4allSTT: (asr4all engine loaded|asr4all capture session )|"
                           r"SelectableVoiceInput: .*(handing capture to asr4all|trying asr4all)|"
                           r"requestAudioFocus\(\).*clientId=\S*Asr4allVoiceInputController")
NO_PTT_ABORT_STREAK = 3
PLAYBACK_ABORT_STREAK = 3
FOCUS_WAIT_S = 3.0
VLC_PKG = "org.videolan.vlc"
WORDS = Path(__file__).with_name("stt_te_reo_words.json")


def adb(serial: str, *args: str, timeout: float | None = None) -> subprocess.CompletedProcess:
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=timeout)


def pids(serial: str) -> set[int]:
    return {int(x) for x in adb(serial, "shell", "pidof", PKG).stdout.split() if x.isdigit()}


class Logcat:
    def __init__(self, serial: str, since_epoch: float) -> None:
        self.serial = serial
        self.lines: list[str] = []
        # time.monotonic() when each line was read, index-aligned with lines (arrivals is appended first, so a
        # reader never sees a line without its arrival time).
        self.arrivals: list[float] = []
        self.pids: set[int] = set()
        self.proc = subprocess.Popen(
            ["adb", "-s", serial, "logcat", "-v", "epoch", "-T", f"{since_epoch:.3f}",
             "KernelAI:V", "Asr4allSTT:V", "SelectableVoiceInput:V", "NativeVoiceInput:V", "MediaFocusControl:I", "*:S"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, bufsize=1)
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()

    def _read(self) -> None:
        for line in self.proc.stdout:
            self.arrivals.append(time.monotonic())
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


def ui_dump(serial: str, timeout: float | None = None) -> str:
    # A dump can block for seconds while the UI animates; a timeout yields no match rather than a late success.
    try:
        return adb(serial, "exec-out", "uiautomator", "dump", "/dev/tty", timeout=timeout).stdout
    except subprocess.TimeoutExpired:
        return ""


def ptt_point(serial: str) -> tuple[int, int] | None:
    # One-shot chat PTT is a tap target (ChatScreen.kt "PTT" Surface, visible only while idle).
    m = re.search(r'<node[^>]*text="PTT"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui_dump(serial))
    if not m:
        return None
    a, b, c, d = map(int, m.groups())
    return (a + c) // 2, (b + d) // 2


def _log_pid(line: str) -> int | None:
    parts = line.split()
    return int(parts[1]) if len(parts) > 1 and parts[1].isdigit() else None


def _focus_request(line: str, pids: set[int]) -> bool:
    """A voice audio-focus request by the app: caller pid in the message, or the app's package (pid changes on restart)."""
    m = MIC_OPEN.search(line)
    return m is not None and (int(m.group(1)) in pids or f"callingPack={PKG}" in line)


def _native_logged(line: str, pat: re.Pattern, pids: set[int]) -> bool:
    return pat.search(line) is not None and _log_pid(line) in pids


def native_started(lines: list[str], start: int, pids: set[int]) -> bool:
    return any(_native_logged(line, NATIVE_START, pids) for line in lines[start:])


def mic_open_index(lines: list[str], start: int, pids: set[int]) -> int | None:
    """Index of the line showing the mic open for a trial whose window starts at `start`, or None.

    Native requests audio focus before its recogniser is ready, so when its start line is in the window the mic counts
    as open only at a later ready line or a later voice focus request (Asr4all takeover after native_not_ready).
    Without a native start line the first focus request opens the mic (Asr4all)."""
    window = range(start, len(lines))
    native = next((i for i in window if _native_logged(lines[i], NATIVE_START, pids)), None)
    if native is None:
        return next((i for i in window if _focus_request(lines[i], pids)), None)
    return next((i for i in range(native + 1, len(lines))
                 if _native_logged(lines[i], NATIVE_READY, pids) or _focus_request(lines[i], pids)), None)


def wait_listening(serial: str, lc: Logcat, start: int, t0: float, timeout: float) -> tuple[float, int] | None:
    """(seconds from t0 until the mic opens, index of the line that shows it), or None at the timeout.

    The focus signal and native readiness are read from the log first. The UI title is a fallback, checked only after
    1 s and only when native has not started: uiautomator answers "could not get idle state" while the Listening pulse
    animates. A dump is bounded by the remaining time, so a late success is never returned."""
    while True:
        idx = mic_open_index(lc.lines, start, lc.pids)
        if idx is not None:
            # Native's own focus request is logged before its start line, and a poll can land in that gap. A focus hit
            # counts only if native is still silent after a short wait and the hit has not moved.
            # listen_ms is when the line arrived, not when this poll noticed it. The recheck below therefore cannot push a
            # hit past the deadline, and a hit that arrived after the deadline is a miss.
            hit_s = lc.arrivals[idx] - t0
            if hit_s > timeout:
                return None
            if _focus_request(lc.lines[idx], lc.pids) and not native_started(lc.lines, start, lc.pids):
                time.sleep(0.2)
                if mic_open_index(lc.lines, start, lc.pids) != idx or native_started(lc.lines, start, lc.pids):
                    continue
            return hit_s, idx
        if time.monotonic() - t0 >= timeout:
            return None
        time.sleep(0.25)
        if time.monotonic() - t0 >= 1.0 and not native_started(lc.lines, start, lc.pids):
            remaining = timeout - (time.monotonic() - t0)
            if remaining > 0 and 'text="Listening, speak now"' in ui_dump(serial, timeout=remaining):
                if time.monotonic() - t0 < timeout and not native_started(lc.lines, start, lc.pids):
                    return time.monotonic() - t0, len(lc.lines)


def cancel_point(serial: str) -> tuple[int, int] | None:
    # A previous turn still running hides PTT; "Cancel response" stops it.
    m = re.search(r'<node[^>]*content-desc="Cancel response"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', ui_dump(serial))
    if not m:
        return None
    a, b, c, d = map(int, m.groups())
    return (a + c) // 2, (b + d) // 2


def focus_is_jandal(serial: str) -> bool:
    """True when the window in front is the debug Jandal app (mCurrentFocus names its package)."""
    dump = adb(serial, "shell", "dumpsys", "window").stdout
    return any("mCurrentFocus" in line and PKG in line for line in dump.splitlines())


def tap(serial: str, point: tuple[int, int]) -> None:
    """One adb tap, refused unless Jandal has focus. A tap into another app (the Play Store, once) must not happen."""
    if not focus_is_jandal(serial):
        raise SystemExit(f"focus is not {PKG} on {serial}; not tapping. Bring the chat screen to the front and rerun.")
    adb(serial, "shell", "input", "tap", str(point[0]), str(point[1]))


def tap_ptt(serial: str, lc: Logcat) -> tuple[int, float] | None:
    """Tap PTT and return (log index just before that tap, time.monotonic() just before that tap), or None when PTT never
    appears. The time is the listen clock's t0: a focus line that arrives during the tap is then never before t0.

    The index is taken after any cancel and wait, so lines the previous trial logs while PTT is absent (a silent retry)
    fall before this trial's window. Every tap checks that Jandal has focus first."""
    # PTT is absent while a reply is streaming; cancel the running turn, then wait for PTT to return.
    t0 = time.time()
    pt = ptt_point(serial)
    while pt is None and time.time() - t0 < 20:
        cp = cancel_point(serial)
        if cp:
            tap(serial, cp)
        time.sleep(0.5)
        pt = ptt_point(serial)
    if pt is None:
        return None
    start = len(lc.lines)
    t_tap = time.monotonic()
    tap(serial, pt)
    return start, t_tap


def wake_player(player: str) -> None:
    """Wake the player and clear the keyguard and notification shade, so VLC is in the foreground when it asks for
    audio focus. A dozing phone with the shade down denies that request (procState background), and the clip stays
    silent: that is the NO_TRANSCRIPT of 2026-12-11 (#2361). The S21 has no PIN, so dismiss-keyguard is enough."""
    adb(player, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb(player, "shell", "wm", "dismiss-keyguard")
    adb(player, "shell", "cmd", "statusbar", "collapse")
    t0 = time.time()
    while keyguard_showing(adb(player, "shell", "dumpsys", "window").stdout):
        if time.time() - t0 >= 2.0:
            raise SystemExit(f"Keyguard still up on the player {player} after wake (a PIN or lock screen?). VLC cannot "
                             f"take audio focus behind it. Unlock the phone or remove its PIN, then re-run.")
        time.sleep(0.25)


VLC_GRANT = re.compile(r"requestAudioFocus\(\) from uid/pid \d+/\d+ .*callingPack=org\.videolan\.vlc")
VLC_DENIED = re.compile(r"Focus request DENIED for uid:\d+ clientId:\S*videolan")
CAPTURE_SUMMARY = re.compile(r"asr4all capture summary id=\d+ end=(\S+) audio_ms=(\d+) peak_rms=([\d.]+) "
                             r"vad=(true|false) text=(true|false) chars=(\d+)")


PLAYER_STAMP = re.compile(r"^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}:\d{3})")  # logcat-style stamp on a dumpsys line
KEYGUARD_UP = re.compile(r"isKeyguardShowing=true|isStatusBarKeyguardShowing=true|mShowingLockscreen=true")


def player_installed(pm_path_stdout: str) -> bool:
    """`pm path` prints `package:<apk path>` when the package is installed, and nothing when it is not."""
    return pm_path_stdout.strip().startswith("package:")


def keyguard_showing(window_dump: str) -> bool:
    return KEYGUARD_UP.search(window_dump) is not None


def newest_vlc_focus(dump: str):
    """Newest VLC audio-focus event in a `dumpsys audio` dump, as (stamp, "grant" | "denied", line), or None.

    Chosen by the line's own timestamp, not by counting: the dump is a bounded history, so the counts can stay the same
    while the newest entry changes. Unstamped lines keep dump order, so the last one wins among equal stamps."""
    events = []
    for raw in dump.splitlines():
        line = raw.strip()
        kind = "grant" if VLC_GRANT.search(line) else "denied" if VLC_DENIED.search(line) else None
        if kind:
            m = PLAYER_STAMP.match(line)
            events.append((m.group(1) if m else "", kind, line))
    return max(reversed(events), key=lambda e: e[0]) if events else None


def player_focus(player: str) -> dict:
    """Newest VLC audio-focus event on the player, and the `Audio Focus` block for the record (#2361)."""
    out = adb(player, "shell", "dumpsys", "audio").stdout
    lines = out.splitlines()
    block = next((" | ".join(x.strip() for x in lines[i:i + 4]) for i, x in enumerate(lines) if "Audio Focus" in x), "")
    return {"newest": newest_vlc_focus(out), "block": block}


def await_player_focus(player: str, before) -> dict:
    """Poll for up to FOCUS_WAIT_S for a VLC focus event that is not `before`, the newest one seen before play.
    event is "none" when nothing new appeared: VLC never asked for focus, so the clip did not play."""
    t0 = time.time()
    while True:
        snap = player_focus(player)
        if snap["newest"] is not None and snap["newest"] != before:
            event = snap["newest"][1]
            break
        if time.time() - t0 >= FOCUS_WAIT_S:
            event = "none"
            break
        time.sleep(0.25)
    return {"event": event, "block": snap["block"], "waited_s": round(time.time() - t0, 2)}


def capture_summaries(lines: list[str]) -> list[dict]:
    """The app's per-capture summary lines in a trial window (#2361): end reason, audio length, peak level, VAD flag,
    whether the decoder produced text, and the transcript length. Numbers and flags only."""
    out = []
    for line in lines:
        m = CAPTURE_SUMMARY.search(line)
        if m:
            out.append({"end": m.group(1), "audio_ms": int(m.group(2)), "peak_rms": float(m.group(3)),
                        "vad": m.group(4) == "true", "text": m.group(5) == "true", "chars": int(m.group(6))})
    return out


def playback_failed(rec: dict) -> bool:
    """True when the clip did not reach the recogniser through the player: `am start` errored, or VLC's newest focus
    event after play was not a grant (denied, or no request within FOCUS_WAIT_S). A VAD miss with focus granted is not
    a playback failure."""
    if rec.get("am_start") == "failed":
        return True
    pf = rec.get("player_focus")
    return pf is not None and pf.get("event") != "grant"


def playback_outcome(rec: dict) -> str:
    """Label for a trial. Empty when there are no summary lines (AndroidNative does not log them). "playback failed" comes
    from focus only (playback_failed). With focus granted: no speech in any capture's VAD is a recogniser finding, and
    audible speech that the decoder left empty is another."""
    caps = rec.get("captures", [])
    if not caps:
        return ""
    if playback_failed(rec):
        return "playback failed"
    if not any(c["vad"] for c in caps):
        return "recogniser: no speech detected"
    if rec.get("result") != "OK" and any(c["vad"] and c["chars"] == 0 for c in caps):
        return "recogniser returned empty on audible speech"
    return ""


def play(player: str, remote_name: str) -> bool:
    """Start the clip in VLC. False when `am start` reported an error rather than launching the activity."""
    wake_player(player)
    r = adb(player, "shell", "am", "start", "-n", f"{VLC_PKG}/.StartActivity",
            "-a", "android.intent.action.VIEW", "-d", f"file:///sdcard/Music/{remote_name}", "-t", "audio/wav")
    return r.returncode == 0 and re.search(r"\bError\b", r.stdout + r.stderr) is None


def playback_abort(streak: int) -> bool:
    """True after PLAYBACK_ABORT_STREAK PLAYBACK_FAILED trials in a row: the player is not playing, so stop the run."""
    return streak >= PLAYBACK_ABORT_STREAK


def device_epoch(serial: str) -> float:
    return float(adb(serial, "shell", "date", "+%s").stdout.strip())


def probe(listener: str, engine: str, size: str | None) -> tuple[str, str]:
    """Send the probe and return the (previous engine, previous size) it logged.

    Raises when no log line arrives, so a run cannot silently measure the wrong configuration.
    """
    since = device_epoch(listener)
    args = ["shell", "am", "broadcast", "-n", PROBE, "--es", "engine", engine]
    if size:
        args += ["--es", "size", size]
    adb(listener, *args)
    deadline = time.time() + 10
    while time.time() < deadline:
        time.sleep(0.5)
        log = adb(listener, "logcat", "-d", "-v", "epoch", "-T", f"{since:.3f}", "KernelAI:I", "*:S").stdout
        refused = [ln for ln in log.splitlines() if "stt probe refused" in ln]
        if refused:
            raise SystemExit(f"probe refused; engine and size not changed: {refused[-1]}")
        found = PROBE_LOG.findall(log)
        if found:
            prev_engine, prev_size, new_engine, _ = found[-1]
            if new_engine != engine:
                raise SystemExit(f"probe logged engine={new_engine}, expected {engine}")
            return prev_engine, prev_size
    raise SystemExit("probe not delivered within 10 s: the installed build may lack SttEngineProbeReceiver")


def normalise(text: str) -> str:
    s = unicodedata.normalize("NFKD", text.lower())
    s = "".join(ch for ch in s if not unicodedata.combining(ch))
    s = re.sub(r"[^a-z ]+", " ", s)
    return " ".join(s.split())



def observed_route(lines: list[str]) -> str | None:
    """The route a trial's log window shows: the Auto decision if logged, else the recogniser that logged.

    None when neither logged (e.g. the mic never opened). Asr4all is attributed only by its engine load or by Selectable
    handing capture to it. Its release line is not evidence: a native trial releases an engine loaded by an earlier trial.
    """
    auto = [m.group(1).lower() for line in lines if (m := ROUTE_AUTO.search(line))]
    if auto:
        return auto[-1]
    if any(ASR4ALL_ROUTE.search(line) for line in lines):
        return "asr4all"
    if any("NativeVoiceInput" in line or "STT_START_TIMING" in line for line in lines):
        return "native"
    return None


def route_mismatch(engine: str, route: str, result: str) -> bool:
    """True when a trial under a fixed engine was answered by something else, so it is not a measurement of `engine`.

    A route that is not logged ("none") is a mismatch only when a transcript came back: with no route line, the only
    evidence is the transcript itself, and a transcript under AndroidNative or Asr4all means another recogniser ran it.
    Without a transcript, "none" stays valid (the mic opened and the engine stayed silent). Auto is not a fixed engine."""
    expected = EXPECTED_ROUTE.get(engine)
    if expected is None or route == expected:
        return False
    if route == "none":
        return result == "OK"
    return True


def no_ptt_abort(streak: int) -> bool:
    """True when consecutive NO_PTT_BUTTON trials mean the app is off the chat screen, so the run should stop."""
    return streak >= NO_PTT_ABORT_STREAK


MANIFEST_FIELDS = ("file", "word_id", "text", "voice")
MANIFEST_VARIANTS = ("alone", "carrier")


def load_manifest(clips_dir: Path, voices: list[str] | None = None) -> list[dict]:
    """Read and validate `<clips_dir>/manifest.json` (schema in the module docstring), returning the clips of `voices`.

    Raises SystemExit with every problem found, so a bad manifest fails before any device is touched. Files are checked
    for existence; a clip file missing from disk is an error, not a skipped trial."""
    path = clips_dir / "manifest.json"
    try:
        data = json.loads(path.read_text())
    except (OSError, json.JSONDecodeError) as e:
        raise SystemExit(f"cannot read {path}: {e}")
    problems: list[str] = []
    if not isinstance(data, dict) or data.get("schema_version") != 1 or not isinstance(data.get("clips"), list):
        raise SystemExit(f"{path}: expected an object with schema_version 1 and a clips list (see the module docstring)")
    word_ids = {w["id"] for w in json.loads(WORDS.read_text())["words"]}
    seen: set[str] = set()
    for i, c in enumerate(data["clips"]):
        where = f"clips[{i}]"
        if not isinstance(c, dict):
            problems.append(f"{where}: not an object")
            continue
        missing = [k for k in MANIFEST_FIELDS if not c.get(k)]
        if missing:
            problems.append(f"{where}: missing {', '.join(missing)}")
            continue
        parts = c["file"].split("/")
        if len(parts) != 2 or not parts[0] or not parts[1].endswith(".wav") or ".." in parts:
            problems.append(f"{where}: file {c['file']!r} must be '<dir>/<name>.wav'")
        if c["word_id"] not in word_ids:
            problems.append(f"{where}: word_id {c['word_id']!r} is not in stt_te_reo_words.json")
        if c.get("variant", "alone") not in MANIFEST_VARIANTS:
            problems.append(f"{where}: variant must be one of {', '.join(MANIFEST_VARIANTS)}")
        if c["file"] in seen:
            problems.append(f"{where}: duplicate file {c['file']!r}")
        seen.add(c["file"])
        if not (clips_dir / c["file"]).is_file():
            problems.append(f"{where}: {c['file']} is not on disk")
    if problems:
        raise SystemExit(f"{path} has {len(problems)} problem(s):\n  " + "\n  ".join(problems))
    return [c for c in data["clips"] if voices is None or c["file"].split("/")[0] in voices]


def print_manifest_plan(clips: list[dict]) -> None:
    """The trials a run would make, per directory and word, without touching a device (the `manifest` subcommand)."""
    per_voice = Counter(c["file"].split("/")[0] for c in clips)
    print(f"manifest OK: {len(clips)} clips; per voice: " + ", ".join(f"{v}={n}" for v, n in sorted(per_voice.items())))
    for c in clips:
        print(f"{c['file']}\t{c['word_id']}\t{c.get('variant', 'alone')}\t{c['text']}")


def run(args: argparse.Namespace) -> None:
    voices = args.voices.split(",")
    clips = load_manifest(Path(args.clips), voices)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    results_path = out / f"results_{args.label}.jsonl"
    if not player_installed(adb(args.player, "shell", "pm", "path", VLC_PKG).stdout):
        raise SystemExit(f"{VLC_PKG} is not installed on the player {args.player}. Install VLC there and re-run.")
    prev_engine, prev_size = probe(args.listener, args.engine, args.size)
    remote_dir = "/sdcard/Music/stt2285"
    lc = Logcat(args.listener, device_epoch(args.listener))
    try:
        lc.pids = pids(args.listener)
        if not lc.pids:
            raise SystemExit(f"{PKG} is not running on {args.listener}; open a chat with a PTT button first")
        adb(args.player, "shell", "mkdir", "-p", remote_dir)
        no_ptt_streak = 0
        playback_streak = 0
        for clip in clips:
            local = Path(args.clips) / clip["file"]
            rel = f"stt2285/{clip['file'].replace('/', '_')}"
            adb(args.player, "push", str(local), f"/sdcard/Music/{rel}")
            rec = {"label": args.label, "engine": args.engine, "size": args.size, "voice": clip["voice"],
                   "word_id": clip["word_id"], "target": clip["text"], "clip": clip["file"],
                   "variant": clip.get("variant", "alone")}
            # The app can restart mid-session: its pid changes and every pid-based match would silently miss.
            now_pids = pids(args.listener)
            if now_pids != lc.pids:
                raise SystemExit(f"{PKG} pid changed {sorted(lc.pids)} -> {sorted(now_pids)} mid-session; results so far are "
                                 f"kept. Restart the run from a fresh session.")
            tapped = tap_ptt(args.listener, lc)
            if tapped is None:
                rec["result"] = "NO_PTT_BUTTON"
                rec["route"] = "none"
                no_ptt_streak += 1
                (out / f"ui_{args.label}_{clip['file'].replace('/', '_')}.xml").write_text(
                    ui_dump(args.listener))
            else:
                no_ptt_streak = 0
                start, t_tap = tapped
                opened = wait_listening(args.listener, lc, start, t_tap, LISTEN_TIMEOUT)
                if opened is None:
                    rec["result"] = "MIC_NOT_OPEN"
                else:
                    listen_s, open_idx = opened
                    rec["listen_ms"] = round(listen_s * 1000)
                    time.sleep(0.15)
                    before_focus = player_focus(args.player)["newest"]
                    am_ok = play(args.player, rel)
                    rec["am_start"] = "ok" if am_ok else "failed"
                    rec["player_focus"] = await_player_focus(args.player, before_focus)
                    final = lc.wait_for(FINAL, open_idx, args.timeout)
                    if final is None:
                        rec["result"] = "NO_TRANSCRIPT"
                    else:
                        m = FINAL.search(final)
                        rec["raw"], rec["corrected"] = m.group(1), m.group(2)
                        rec["result"] = "OK"
                rec["route"] = observed_route(lc.lines[start:]) or "none"
                if opened is not None:
                    rec["captures"] = capture_summaries(lc.lines[start:])
                    rec["outcome"] = playback_outcome(rec)
                # A fixed-engine trial that another recogniser answered is not a measurement of --engine. Record it and
                # continue: the app's native_not_ready handoff can repeat across trials, and the run must still complete.
                if route_mismatch(args.engine, rec["route"], rec["result"]):
                    rec["result"] = "ROUTE_MISMATCH"
                elif playback_failed(rec):
                    rec["result"] = "PLAYBACK_FAILED"
            with results_path.open("a") as f:
                f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            print(json.dumps({k: rec.get(k) for k in ("word_id", "voice", "result", "route", "corrected")},
                             ensure_ascii=False))
            playback_streak = playback_streak + 1 if rec["result"] == "PLAYBACK_FAILED" else 0
            if playback_abort(playback_streak):
                raise SystemExit(f"{PLAYBACK_ABORT_STREAK} consecutive PLAYBACK_FAILED trials: VLC is not getting audio "
                                 f"focus on {args.player}. Stopped after {clip['file']}; results so far are kept.")
            if no_ptt_abort(no_ptt_streak):
                raise SystemExit(f"{NO_PTT_ABORT_STREAK} consecutive NO_PTT_BUTTON trials: the app is probably off the chat "
                                 f"screen (lmkd restart?). Stopped after {clip['file']}; results so far are kept.")
            time.sleep(args.gap)
    finally:
        lc.proc.terminate()
        lc.proc.wait()
        lc.reader.join(timeout=5)
        (out / f"logcat_{args.label}.txt").write_text("\n".join(lc.lines))
        adb(args.player, "shell", "rm", "-rf", remote_dir)
        # Engine first. A size change is not reversible: selecting a size sweeps the other shipped one.
        probe(args.listener, prev_engine, None)
        if args.size and prev_size != args.size:
            try:
                probe(args.listener, prev_engine, prev_size)
            except SystemExit as e:
                print(f"asr4all size {prev_size} not restored: {e}. It was swept when {args.size} was selected; "
                      f"re-download {prev_size} in Settings > Voice to restore it.")


# Results that are not a measurement of the engine under test. NO_PTT_BUTTON: the tap missed. MIC_NOT_OPEN: no capture
# started. ROUTE_MISMATCH: another recogniser answered. NO_TRANSCRIPT and OK stay valid: the mic opened and this engine
# answered (or stayed silent).
INVALID_RESULTS = frozenset({"NO_PTT_BUTTON", "MIC_NOT_OPEN", "ROUTE_MISMATCH", "PLAYBACK_FAILED"})


def is_valid_trial(rec: dict) -> bool:
    return rec["result"] not in INVALID_RESULTS


ALONE, CARRIER = "alone", "carrier"


def variant_of(rec: dict) -> str:
    return rec.get("variant", ALONE)


def score(rec: dict) -> tuple[bool, bool]:
    """(exact, overlap) for a trial with a transcript. overlap: any shared word.

    exact for an alone clip: equal after normalise. A carrier clip says "I said <word>", so it is exact when the last
    tokens of the transcript are the target words. Without this a correct carrier could never score exact."""
    target, corrected = normalise(rec["target"]), normalise(rec["corrected"])
    overlap = bool(set(target.split()) & set(corrected.split()))
    if rec.get("variant") == CARRIER:
        want = target.split()
        exact = bool(want) and corrected.split()[-len(want):] == want
    else:
        exact = target == corrected
    return exact, overlap


def report(args: argparse.Namespace) -> None:
    words = {w["id"]: w for w in json.loads(WORDS.read_text())["words"]}
    rows = []
    for path in sorted(Path(args.out).glob("results_*.jsonl")):
        rows += [json.loads(line) for line in path.read_text().splitlines() if line.strip()]
    meta: dict[str, tuple] = {}
    invalid: dict = defaultdict(Counter)  # excluded trials per (label, variant), so an all-invalid session still shows
    valid_rows = []
    for r in rows:
        meta.setdefault(r["label"], (r["engine"], r["size"]))
        if is_valid_trial(r):
            valid_rows.append(r)
        else:
            invalid[(r["label"], variant_of(r))][r["result"]] += 1
    # Alone and carrier clips score differently, so every count is keyed by variant as well as label.
    by_key: dict = defaultdict(Counter)
    per_word: dict = defaultdict(Counter)
    for r in valid_rows:
        key = (r["label"], variant_of(r))
        for c in (by_key[key], per_word[(r["label"], variant_of(r), r["word_id"])]):
            c["valid"] += 1
        by_key[key][f"route:{r.get('route', 'none')}"] += 1
        if r["result"] != "OK":
            by_key[key]["no_transcript"] += 1
            continue
        exact, overlap = score(r)
        for c in (by_key[key], per_word[(r["label"], variant_of(r), r["word_id"])]):
            c["transcript"] += 1
            c["exact"] += exact
            c["overlap"] += overlap
    print("label | variant | engine | size | valid N | transcript | exact | overlap | no transcript | routes | invalid")
    for key in sorted(set(by_key) | set(invalid)):
        label, variant = key
        c = by_key[key]
        engine, size = meta[label]
        routes = ", ".join(f"{k.removeprefix('route:')}={v}" for k, v in sorted(c.items()) if k.startswith("route:"))
        excluded = ", ".join(f"{k}={v}" for k, v in sorted(invalid[key].items())) or "-"
        print(f"{label} | {variant} | {engine} | {size or '-'} | {c['valid']} | {c['transcript']} | "
              f"{c['exact']}/{c['transcript']} | {c['overlap']}/{c['transcript']} | {c['no_transcript']} | {routes} | "
              f"{excluded}")
    print("\nlabel | variant | word | target | valid N | exact | overlap")
    for (label, variant, wid), c in sorted(per_word.items()):
        print(f"{label} | {variant} | {wid} | {words[wid]['text']} | {c['valid']} | {c['exact']} | {c['overlap']}")


def manifest_cmd(args: argparse.Namespace) -> None:
    print_manifest_plan(load_manifest(Path(args.clips), args.voices.split(",") if args.voices else None))


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--listener", required=True)
    r.add_argument("--player", required=True,
                   help="phone that plays each clip through VLC; the v4 measurement used STREAM_MUSIC volume 10 (see module doc)")
    r.add_argument("--engine", required=True, help="VoiceInputEngine name, e.g. AndroidNative, Asr4all, Auto")
    r.add_argument("--size", choices=["S", "M", "L"], help="asr4all size; only for Asr4all/Auto")
    r.add_argument("--label", required=True)
    r.add_argument("--clips", required=True, help="directory with manifest.json from generate_te_reo_tts_clips.py")
    r.add_argument("--voices", default="mi,en")
    r.add_argument("--out", required=True)
    r.add_argument("--timeout", type=float, default=30.0)
    r.add_argument("--gap", type=float, default=3.0)
    r.set_defaults(func=run)
    m = sub.add_parser("manifest", help="validate manifest.json and list its trials; no device is touched")
    m.add_argument("--clips", required=True)
    m.add_argument("--voices", help="comma-separated voice names to list; default all")
    m.set_defaults(func=manifest_cmd)
    p = sub.add_parser("report")
    p.add_argument("--out", required=True)
    p.set_defaults(func=report)
    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
