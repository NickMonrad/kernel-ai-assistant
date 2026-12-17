"""
ADB device interaction primitives — commands, logcat streaming, and keepalive.

Serial resolution is dynamic: every ADB command resolves the target device
from ``ANDROID_SERIAL`` / ``ADB_SERIAL`` at call time, not at import time.
"""

from __future__ import annotations

import atexit
import json
import os
import re
import shlex
import subprocess
import sys
import threading
import uuid
import time

from adb_harness.config import (
    ADB,
    ACTIVITY,
    DIRECT_REPLY_PATTERN,
    LOGCAT_TAG,
    NATIVE_INTENT_NAME_PATTERN,
    NATIVE_INTENT_PATTERN,
    VERBOSE_PARAMS_PATTERN,
    PARAM_EXTRACT_PATTERN,
    PACKAGE,
    PROFILE_FALLBACK_PATTERN,
    PROFILE_LLM_PATTERN,
    WAIT_SECONDS,
    LLM_TOOLS_ASSISTANT_REPLY_PATTERN,
)

# ═══════════════════════════════════════════════════════════════════════
# Host-buffered logcat
# ═══════════════════════════════════════════════════════════════════════

_STREAM_PROC: subprocess.Popen[str] | None = None
_STREAM_READER: threading.Thread | None = None
_STREAM_LOCK = threading.Lock()
_STREAM_BUFFER: list[str] = []

_LOGCAT_STREAM_ARGS = [
    "logcat",
    "-v",
    "brief",
    "-s",
    f"{LOGCAT_TAG}:D",
    "LiteRtInferenceEngine:I",
    "MiniLMIntentClassifier:I",
]


def build_adb_cmd(*args: str) -> list[str]:
    """Build an adb command with the selected serial applied consistently.

    Serial is resolved dynamically from ``ANDROID_SERIAL`` / ``ADB_SERIAL``
    at call time, so callers can set ``os.environ["ANDROID_SERIAL"]`` before
    invoking harness functions without worrying about import-time capture.
    """
    cmd = [ADB]
    serial = os.environ.get("ANDROID_SERIAL", "") or os.environ.get("ADB_SERIAL", "")
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    return cmd


def run_adb(*args: str) -> str:
    """Run ``adb <args>`` and return stdout. Stderr is discarded."""
    try:
        result = subprocess.run(
            build_adb_cmd(*args),
            capture_output=True,
            text=True,
            timeout=30,
        )
    except subprocess.TimeoutExpired:
        return ""
    return result.stdout.strip()


# Samsung Galaxy S23 Ultra. Its stay-awake setting is `svc power stayon true`
# (reads back as stay_on_while_plugged_in=15); every other device uses `usb`/`false`.
S23U_MODEL = "SM-S918B"


# Cached device model per selected serial (key: ANDROID_SERIAL / ADB_SERIAL, or "").
# Only non-empty results are cached, so a transient getprop failure is retried.
_MODEL_CACHE: dict[str, str] = {}


def _device_model() -> str:
    """Return the selected device's model, or "" if it cannot be read."""
    serial = os.environ.get("ANDROID_SERIAL", "") or os.environ.get("ADB_SERIAL", "")
    cached = _MODEL_CACHE.get(serial)
    if cached:
        return cached
    model = run_adb("shell", "getprop", "ro.product.model")
    if model:
        _MODEL_CACHE[serial] = model
    return model


def _write_stayon(s23u_value: str, other_value: str) -> None:
    """Write ``svc power stayon`` for the selected device.

    When the model is unknown, nothing is written: a failed getprop must never
    fall through to ``false`` on the S23U.
    """
    model = _device_model()
    if not model:
        print(
            "  [stayon] WARNING: device model unknown; stay-awake left unchanged",
            file=sys.stderr,
        )
        return
    value = s23u_value if model == S23U_MODEL else other_value
    run_adb("shell", "svc", "power", "stayon", value)


def set_run_stayon() -> None:
    """Keep the device awake while plugged in for the duration of a test run."""
    _write_stayon("true", "usb")


def restore_run_stayon() -> None:
    """Restore the post-run stay-awake setting. The S23U is left at ``true``."""
    _write_stayon("true", "false")


def run_adb_checked(*args: str, timeout: float = 10.0) -> tuple[bool, str]:
    """Run an ADB command and return (success, output_or_error).

    Captures both stdout and stderr, returns success based on the process
    return code.  On timeout the command is killed and ``(False, "timeout")``
    is returned.  Does not raise exceptions — the caller can trust a
    ``False`` first element without wrapping in try/except.

    Intended for cleanup/safety-critical commands where the harness must
    distinguish success from failure.
    """
    try:
        result = subprocess.run(
            build_adb_cmd(*args),
            capture_output=True,
            text=True,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        return False, "timeout"
    except FileNotFoundError:
        return False, "adb not found"
    except OSError as exc:
        return False, str(exc)

    if result.returncode == 0:
        return True, result.stdout.strip()

    # Build error message from stderr (if any) or non-zero stdout tail
    err = (result.stderr or result.stdout or "").strip()
    return False, err or f"exit code {result.returncode}"


def _tap_keepalive() -> None:
    """Keep the screen awake and the app in the foreground."""
    run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(0.1)
    run_adb("shell", "input", "tap", "500", "1000")


def _logcat_reader() -> None:
    """Read lines from the persistent logcat subprocess and buffer them."""
    global _STREAM_PROC
    assert _STREAM_PROC is not None
    assert _STREAM_PROC.stdout is not None
    try:
        for line in _STREAM_PROC.stdout:
            with _STREAM_LOCK:
                _STREAM_BUFFER.append(line.rstrip("\n"))
    except ValueError:
        pass


def logcat_start() -> None:
    """Start the persistent host-buffered logcat stream.

    NOTE: ``adb logcat -c`` is deliberately NOT called here. On ADB-over-TLS
    the ``-c`` flag exits 0 but can leave the ring buffer unreadable, causing
    false ``NO_MATCH`` results.

    Per-test isolation for the persistent stream is handled entirely via the
    host-side buffer: ``clear_logcat()`` drains ``_STREAM_BUFFER`` before each
    case without touching the device ring.
    """
    global _STREAM_PROC, _STREAM_READER
    if _STREAM_PROC is not None and _STREAM_PROC.poll() is None:
        return
    if _STREAM_PROC is not None:
        logcat_stop()
    try:
        _STREAM_PROC = subprocess.Popen(
            build_adb_cmd(*_LOGCAT_STREAM_ARGS),
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            bufsize=1,
        )
    except FileNotFoundError:
        print(f"ERROR: ADB binary not found at {ADB}", file=sys.stderr)
        _STREAM_PROC = None
        return
    _STREAM_READER = threading.Thread(target=_logcat_reader, daemon=True)
    _STREAM_READER.start()
    time.sleep(0.5)
    logcat_snapshot()


def logcat_stop() -> None:
    """Stop the persistent logcat stream and clear buffered output."""
    global _STREAM_PROC, _STREAM_READER
    if _STREAM_PROC is not None:
        try:
            _STREAM_PROC.terminate()
            _STREAM_PROC.wait(timeout=5)
        except Exception:
            _STREAM_PROC.kill()
            _STREAM_PROC.wait(timeout=5)
        _STREAM_PROC = None
    _STREAM_READER = None
    with _STREAM_LOCK:
        _STREAM_BUFFER.clear()


def logcat_snapshot() -> str:
    """Atomically drain the accumulated host-side logcat buffer."""
    with _STREAM_LOCK:
        snapshot = "\n".join(_STREAM_BUFFER)
        _STREAM_BUFFER.clear()
    return snapshot


def logcat_wait(expected: str, timeout: float = WAIT_SECONDS) -> str:
    """Poll the buffered logcat stream until *expected* appears or timeout elapses."""
    deadline = time.time() + timeout
    seen: set[str] = set()
    accumulated: list[str] = []
    while time.time() < deadline:
        snapshot = logcat_snapshot()
        if not snapshot:
            time.sleep(0.5)
            continue
        for line in snapshot.split("\n"):
            line = line.strip()
            if line and line not in seen:
                seen.add(line)
                accumulated.append(line)
        combined = "\n".join(accumulated)
        if expected in combined:
            return combined
        time.sleep(0.5)
    return "\n".join(accumulated)




def clear_logcat() -> None:
    """Clear the host-side buffer without touching the device ring buffer."""
    logcat_snapshot()


def read_logcat() -> str:
    """Return accumulated KernelAI logcat output since the last drain."""
    return logcat_snapshot()


def read_logcat_all() -> str:
    """Return accumulated KernelAI + inference logcat output since the last drain."""
    return logcat_snapshot()


def _filter_lines_after_boundary(text: str, boundary: str) -> str:
    """Return only lines after the last occurrence of *boundary* in *text*.

    If *boundary* is not found (should not happen under normal operation),
    returns ``__BOUNDARY_NOT_FOUND__`` so the ``expected`` check in the polling
    loop cannot match against stale ring-buffer content.
    """
    idx = text.rfind(boundary)
    if idx < 0:
        return "__BOUNDARY_NOT_FOUND__"
    after = text[idx + len(boundary):]
    nl = after.find("\n")
    return after[nl + 1:] if nl >= 0 else ""


# ── Real-call guard (hang up the moment a make_call is dispatched) ────────────
MAKE_CALL_MARKER = "NativeIntentHandler.handle: intent=make_call"
# Set by the runners per case: True only for a places_call case under --allow-real-calls.
_real_call_case_allowed = False
# ENDCALL is sent at most once per case; reset whenever a new case is armed.
_hung_up_this_case = False


def set_real_call_case_allowed(allowed: bool) -> None:
    """Tell the call guard whether the case about to run may dial a real call. Resets the per-case hang-up."""
    global _real_call_case_allowed, _hung_up_this_case
    _real_call_case_allowed = allowed
    _hung_up_this_case = False


def write_log_boundary() -> str:
    """Write a fresh boundary marker to logcat. Poll loops ignore everything before it."""
    boundary = f"__ADB_HARNESS_BOUNDARY_{uuid.uuid4().hex[:16]}__"
    run_adb("shell", "log", "-t", LOGCAT_TAG, "-p", "i", boundary)
    return boundary


def hang_up_if_call_dialled(log_text: str) -> bool:
    """If *log_text* shows a make_call dispatch, end the call at once and return True.

    Called inside every logcat poll loop, before any keep-alive tap, so a dialled
    call is not left open on the in-call screen. Allowed cases also hang up here;
    the runners keep their own post-case hang-up.
    """
    global _hung_up_this_case
    if MAKE_CALL_MARKER not in log_text:
        return False
    if _hung_up_this_case:
        return True
    _hung_up_this_case = True
    if _real_call_case_allowed:
        print("  [call] allowed case dialled a call — hanging up at once")
    else:
        print("  !!! [call] make_call dispatched by a case that must not dial — hanging up at once !!!")
    run_adb("shell", "input", "keyevent", "KEYCODE_ENDCALL")
    return True


def capture_fresh_logcat(
    action: Callable[[], None],
    timeout: float = WAIT_SECONDS,
    expected: str | None = None,
    poll_interval: float = 0.5,
    keep_foreground: bool = False,
) -> str:
    """Capture only log lines produced after *action* starts.

    Emits a unique boundary marker to logcat before the action, then filters
    the captured output to only include lines after that marker. This prevents
    stale ring-buffer matches (e.g. a warmup oracle probe) from contaminating
    the result for tests whose action does not emit a NATIVE_INTENT marker.

    Uses ``adb logcat -d`` (dump-and-exit) polling instead of a continuous
    subprocess to avoid ADB transport contention on S21 — multiple concurrent
    ``adb logcat`` subprocesses (from both this function and the persistent
    streaming logcat) cause the device-side logd to stop delivering lines
    to the fresh subprocess.
    """
    accumulated: list[str] = []

    def drain() -> None:
        """Read and drain the device logcat ring buffer via ``adb logcat -d``."""
        raw = run_adb(
            "logcat", "-d", "-v", "brief",
            "-s", f"{LOGCAT_TAG}:D",
            "LiteRtInferenceEngine:I",
            "MiniLMIntentClassifier:I",
        )
        if raw:
            for line in raw.split("\n"):
                stripped = line.strip()
                if stripped:
                    accumulated.append(stripped)

    # Clear the device ring buffer before boundary + action so we only see
    # fresh log output. This is safe on USB ADB.
    run_adb("logcat", "-c")
    time.sleep(0.2)

    # Emit a unique boundary marker AFTER clearing so it appears fresh.
    boundary = f"__ADB_HARNESS_BOUNDARY_{uuid.uuid4().hex[:16]}__"
    run_adb("shell", "log", "-t", "KernelAI", "-p", "i", boundary)
    time.sleep(0.1)

    try:
        action()
        deadline = time.time() + timeout
        while time.time() < deadline:
            time.sleep(poll_interval)
            drain()
            text = "\n".join(accumulated)
            filtered = _filter_lines_after_boundary(text, boundary)
            if hang_up_if_call_dialled(filtered):
                break
            if expected and expected in filtered:
                break
            if keep_foreground:
                _tap_keepalive()
        # Final drain to catch anything produced since the last poll
        drain()
        text = "\n".join(accumulated)
        return _filter_lines_after_boundary(text, boundary)
    finally:
        pass

def check_logcat_stream(timeout: float = 5.0) -> bool:
    """Verify the host-side streaming logcat buffer is receiving new lines.

    Writes a unique marker to logcat via ``adb shell log`` and waits for
    it to appear in ``_STREAM_BUFFER`` via ``logcat_snapshot()``.
    Returns True if the marker appears within *timeout* seconds.
    """
    import uuid
    marker = f"HARNESS_STREAM_CHECK_{uuid.uuid4().hex[:12]}"
    clear_logcat()
    run_adb("shell", "log", "-t", LOGCAT_TAG, marker)
    deadline = time.time() + timeout
    while time.time() < deadline:
        if marker in logcat_snapshot():
            return True
        time.sleep(0.5)
    return False
def logcat_restart() -> bool:
    """Restart the host-side logcat stream.

    Stops the existing stream, starts a fresh one, and verifies it is
    receiving new lines. Returns True if the restarted stream is healthy.
    """
    logcat_stop()
    time.sleep(0.5)
    logcat_start()
    time.sleep(1)
    return check_logcat_stream(timeout=5.0)



# ═══════════════════════════════════════════════════════════════════════
# Oracle preflight check
# ═══════════════════════════════════════════════════════════════════════

_ORACLE_PROBES: list[tuple[str, str, str, str]] = [
    ("get_time", "what's the current time", "get_time", "NativeIntentHandler.handle: intent=get_time"),
]


def check_oracle(
    timeout: float = 30.0,
    probe_idx: int = 0,
) -> bool:
    """Run a single current-probe oracle to confirm observability is healthy."""
    _label, prompt, _expected_intent, expected_marker = _ORACLE_PROBES[probe_idx]

    run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    run_adb("shell", "input", "swipe", "540", "2000", "540", "500", "200")
    time.sleep(1)
    run_adb(
        "shell",
        "am",
        "start",
        "-n",
        ACTIVITY,
        "--activity-clear-top",
        "--activity-single-top",
    )
    time.sleep(2)

    print(f"  [oracle] probe=\"{prompt}\"  expect={expected_marker!r}  timeout={timeout:.0f}s")
    logcat = capture_fresh_logcat(
        lambda: run_adb(
            "shell",
            "am",
            "start",
            "-n",
            ACTIVITY,
            "--activity-clear-top",
            "--activity-single-top",
            *harness_token_extras(),
            "--es",
            "chat_input",
            shlex.quote(prompt),
        ),
        timeout=timeout,
        expected=expected_marker,
        keep_foreground=True,
    )

    if expected_marker in logcat:
        print("  [oracle] ✅  marker found — observability pipeline healthy")
        return True

    lines = logcat.strip().split("\n") if logcat.strip() else []
    print(f"  [oracle] ❌  marker NOT found in {len(lines)} logcat line(s) within {timeout:.0f}s")
    print("  [oracle]     Last 10 logcat lines:")
    for line in lines[-10:]:
        print(f"              {line}")
    print("  [oracle]     Possible causes (check oracle lines above to distinguish):")
    print("              [LOG STREAM]: No logcat lines at all -- fresh capture produced no app logs")
    print("              [APP CRASH]:  Log lines present but no NativeIntentHandler -- app or model issue")
    print("              [APP CRASH]:   - Model not loaded (warmup timed out)")
    print("              [APP CRASH]:   - Inference too slow for timeout window")
    print("              [ROUTING]:    Log lines show fallthrough -- QIR/MiniLM didn't match")
    print("              [ROUTING]:    - Intent not in QIR regex set")
    print("              [ROUTING]:    - MiniLM classifier below threshold")
    print("              [TIMEOUT]:    - Timeout too short for this device")
    print("  [oracle]     ABORTING - all further test results would be untrustworthy")
    return False


atexit.register(logcat_stop)


# ═══════════════════════════════════════════════════════════════════════
# Screen keepalive
# ═══════════════════════════════════════════════════════════════════════

_KEEPALIVE_STOP: threading.Event | None = None
_KEEPALIVE_THREAD: threading.Thread | None = None


def _keepalive_worker(stop_event: threading.Event) -> None:
    """Background thread: press KEYCODE_WAKEUP every ~25 s to keep screen on."""
    while not stop_event.is_set():
        time.sleep(25)
        if not stop_event.is_set():
            run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")


def start_keepalive() -> None:
    """Start the keepalive background thread."""
    global _KEEPALIVE_STOP, _KEEPALIVE_THREAD
    if _KEEPALIVE_THREAD is not None:
        return
    _KEEPALIVE_STOP = threading.Event()
    _KEEPALIVE_THREAD = threading.Thread(
        target=_keepalive_worker,
        args=(_KEEPALIVE_STOP,),
        daemon=True,
    )
    _KEEPALIVE_THREAD.start()


def stop_keepalive() -> None:
    """Stop the keepalive background thread."""
    global _KEEPALIVE_THREAD, _KEEPALIVE_STOP
    if _KEEPALIVE_STOP is not None:
        _KEEPALIVE_STOP.set()
    if _KEEPALIVE_THREAD is not None:
        _KEEPALIVE_THREAD.join(timeout=3)
    _KEEPALIVE_THREAD = None
    _KEEPALIVE_STOP = None

def _keep_foreground_until_inference_starts(
    timeout: float = 30.0,
    poll_interval: float = 2.0,
    boundary: str | None = None,
) -> None:
    """Keep the app foregrounded until inference actually starts.
    Uses device-side logcat reads to avoid draining the host-side buffer.

    The make_call guard only looks at lines after *boundary*. With no boundary the
    guard is skipped, so stale lines from earlier cases cannot trigger ENDCALL.
    """
    deadline = time.time() + timeout
    device_logcat_args = ["logcat", "-d", "-s", LOGCAT_TAG + ":D", "InferenceLoadingService:I"]
    while time.time() < deadline:
        time.sleep(poll_interval)
        device_log = run_adb(*device_logcat_args)
        if boundary is not None and hang_up_if_call_dialled(
            _filter_lines_after_boundary(device_log, boundary)
        ):
            return
        if "InferenceGenerationService" in device_log or "OrchTest:" in device_log:
            return
        _tap_keepalive()


# #1604: debug builds auto-run prompt extras only for Jandal itself or a launch that presents the
# token stored in the app's private files dir. Only `adb shell run-as` (debuggable builds) can
# write it, so other apps cannot forge a harness launch. One random token per harness process.
_HARNESS_TOKEN = uuid.uuid4().hex


def harness_token_extras() -> list[str]:
    """Write the harness token via ``run-as`` and return the matching ``am start`` extras.

    Written on every call because ``pm clear``/reinstalls wipe the app's files dir.
    """
    script = f"mkdir -p files && printf %s {_HARNESS_TOKEN} > files/adb_harness_token"
    run_adb("shell", "run-as", PACKAGE, "sh", "-c", shlex.quote(script))
    return ["--es", "adb_harness_token", _HARNESS_TOKEN]


def send_text(text: str, wait_for_inference: bool = True) -> None:
    """Deliver *text* via ``chat_input`` extra to ChatViewModel."""
    boundary = write_log_boundary()
    run_adb(
        "shell",
        "am",
        "start",
        "-n",
        ACTIVITY,
        "--activity-clear-top",
        "--activity-single-top",
        *harness_token_extras(),
        "--es",
        "chat_input",
        shlex.quote(text),
    )
    if wait_for_inference:
        _keep_foreground_until_inference_starts(boundary=boundary)


def send_quick_action(text: str) -> None:
    """Deliver *text* via ``quick_action_input`` extra to ActionsViewModel."""
    run_adb(
        "shell",
        "am",
        "start",
        "-n",
        ACTIVITY,
        "--activity-clear-top",
        "--activity-single-top",
        *harness_token_extras(),
        "--es",
        "quick_action_input",
        shlex.quote(text),
    )


def send_slot_reply(text: str) -> None:
    """Deliver a slot reply via ``slot_reply_input`` extra to ActionsViewModel."""
    run_adb(
        "shell",
        "am",
        "start",
        "-n",
        ACTIVITY,
        "--activity-clear-top",
        "--activity-single-top",
        *harness_token_extras(),
        "--es",
        "slot_reply_input",
        shlex.quote(text),
    )


# ═══════════════════════════════════════════════════════════════════════
# Fixture helpers
# ═══════════════════════════════════════════════════════════════════════


def setup_contact_alias_fixture() -> bool:
    """Insert an alias entry for contact-name resolution tests."""
    result = run_adb(
        "shell",
        "content",
        "insert",
        "--uri",
        "content://com.android.contacts/raw_contacts",
        "--bind",
        "display_name:STRIP:zippy",
    )
    return "Added" in result or "Uri" in result or result != ""


def teardown_contact_alias_fixture() -> None:
    """Remove the zippy alias fixture inserted by setup."""
    run_adb(
        "shell",
        "content",
        "delete",
        "--uri",
        "content://com.android.contacts/raw_contacts",
        "--bind",
        "display_name:STRIP:zippy",
    )

# Family contacts for SMS fixture (contacts:family_seed)
FAMILY_CONTACTS: dict[str, str] = {
    "Mum": "+15551234567",
    "John": "+15559876543",
    "Sarah": "+15555556677",
}


_EMAIL_ACCOUNT_PATTERN = re.compile(
    r"Account \{name=[^,}@]+@[^,}]+, type=[^,}]+\}"
)

# Deterministic contacts referenced by contacts:email_contact_seed test cases.
EMAIL_FIXTURE_CONTACTS = ("John", "Sarah", "Nick")


def _extract_raw_contact_id(adb_output: str) -> str | None:
    """Extract the raw contact _id from a content insert result.

    ADB returns one of:
      Added N
      Uri: content://com.android.contacts/raw_contacts/N
    """
    import re
    m = re.search(r"raw_contacts/(\d+)", adb_output)
    if m:
        return m.group(1)
    return None


def _seed_single_contact(name: str, phone: str) -> bool:
    """Insert one contact with phone number. Returns True on success."""
    # Step 1: insert raw contact
    raw_result = run_adb(
        "shell", "content", "insert",
        "--uri", "content://com.android.contacts/raw_contacts",
        "--bind", f"display_name:STRIP:{name}",
    )
    raw_id = _extract_raw_contact_id(raw_result)
    if not raw_id:
        return False
    # Step 2: attach phone number
    phone_result = run_adb(
        "shell", "content", "insert",
        "--uri", "content://com.android.contacts/data",
        "--bind", f"raw_contact_id:LONG:{raw_id}",
        "--bind", "mimetype:STRIP:vnd.android.cursor.item/phone_v2",
        "--bind", f"data1:STRIP:{phone}",
        "--bind", "data2:LONG:2",  # 2 = TYPE_MOBILE
    )
    return "Uri" in phone_result or "Added" in phone_result or phone_result != ""


def _remove_single_contact(name: str) -> None:
    """Remove a contact by display_name from raw_contacts."""
    run_adb(
        "shell", "content", "delete",
        "--uri", "content://com.android.contacts/raw_contacts",
        "--bind", f"display_name:STRIP:{name}",
    )


def setup_contact_family_fixture() -> bool:
    """Seed family contacts (Mum, John, Sarah) with test phone numbers.

    Uses the same ADB content:// mechanism as setup_contact_alias_fixture().
    Returns True if all contacts were seeded successfully.
    """
    ok = True
    for name, phone in FAMILY_CONTACTS.items():
        if not _seed_single_contact(name, phone):
            print(f"  [fixture] WARNING: failed to seed contact '{name}'", file=sys.stderr)
            ok = False
    return ok


def teardown_contact_family_fixture() -> None:
    """Remove family fixture contacts."""
    for name in FAMILY_CONTACTS:
        _remove_single_contact(name)


def check_contact_family_fixture() -> bool:
    """Check that at least one family contact exists on device."""
    output = run_adb(
        "shell", "content", "query",
        "--uri", "content://com.android.contacts/raw_contacts",
        "--projection", "display_name",
    )
    return any(n in output for n in FAMILY_CONTACTS)


def check_email_fixture() -> bool:
    """Return whether the email fixture has account and contact evidence.

    This is only a preflight heuristic: it requires an email-shaped account
    plus each deterministic fixture contact, but does not prove that an email
    client or sender is available to the assistant.
    """
    account_dump = run_adb("shell", "dumpsys", "account")
    if not _EMAIL_ACCOUNT_PATTERN.search(account_dump):
        return False

    for name in EMAIL_FIXTURE_CONTACTS:
        contact_dump = run_adb(
            "shell", "content", "query",
            "--uri", f"content://com.android.contacts/contacts/filter/{name}",
            "--projection", "display_name",
        )
        if not re.search(
            rf"\bdisplay_name={re.escape(name)}(?:,|$)",
            contact_dump,
        ):
            return False
    return True


def dismiss_notifications() -> None:
    """Dismiss all system notifications via ADB."""
    run_adb("shell", "cmd", "notification", "dismiss", "--all")




# ═══════════════════════════════════════════════════════════════════════
# Clock/timer alert cleanup
# ═══════════════════════════════════════════════════════════════════════

# Jandal ClockAlertService intent actions (from ClockAlertContract.kt)
_STOP_TIMER_ALERTS = "com.kernel.ai.alarm.action.STOP_TIMER_ALERTS"
_STOP_ALERT = "com.kernel.ai.alarm.action.STOP_ALERT"
_CLOCK_SERVICE = f"{PACKAGE}/.alarm.ClockAlertService"

_DISMISS_TIMEOUT = 10.0
_FORCE_STOP_TIMEOUT = 15.0
_INTENT_TIMEOUT = 5.0


# Third-party clock packages that may have inherited a Jandal timer via AlarmManager
_CLOCK_PKGS = (
    "com.sec.android.app.clockpackage",
    "com.android.deskclock",
    "com.google.android.deskclock",
)


def cleanup_clock_alerts(force_stop_last: bool = True) -> bool:
    """Attempt to cancel/stop any active Jandal timer or alarm alerts.

    Tries, in order:
      1. Send ``ACTION_STOP_TIMER_ALERTS`` to ClockAlertService (best-effort).
      2. Send ``ACTION_STOP_ALERT`` to dismiss any non-timer alert activity (best-effort).
      3. Dismiss all system notifications (best-effort — may not be available on all ROMs).
      4. Force-stop third-party clock packages that may hold leaked timers (best-effort).
      5. Force-stop the Jandal app itself as a last resort (critical — failure fails cleanup).

    Uses ``run_adb_checked()`` so each command is verified via its exit code.
    Stderr from failed commands is printed for debugging.

    Steps 1-3 are best-effort: the ClockAlertService may not be running (app force-stopped),
    and ``cmd notification dismiss`` is not available on all ROMs (e.g. Samsung OneUI).
    Only step 5 (force-stop Jandal) failing counts as a total cleanup failure.

    Returns ``True`` iff the critical force-stop step succeeded (or was skipped).
    """
    success = True
    attempts: list[str] = []

    # ── Best-effort service intents ──────────────────────────────────
    # These send stop signals to Jandal's ClockAlertService.  If the app
    # was force-stopped the service won't be running — that is benign
    # (the device is already clean).  We log the failure but do NOT fail
    # the overall result.
    ok, err = run_adb_checked(
        "shell", "am", "startservice", "-n", _CLOCK_SERVICE,
        "-a", _STOP_TIMER_ALERTS,
        timeout=_INTENT_TIMEOUT,
    )
    if ok:
        attempts.append("stop_timer_alerts")
    else:
        print(f"  [cleanup] stop_timer_alerts (best-effort): {err}", file=sys.stderr)

    ok, err = run_adb_checked(
        "shell", "am", "startservice", "-n", _CLOCK_SERVICE,
        "-a", _STOP_ALERT,
        timeout=_INTENT_TIMEOUT,
    )
    if ok:
        attempts.append("stop_alert")
    else:
        print(f"  [cleanup] stop_alert (best-effort): {err}", file=sys.stderr)

    # Brief settle time for service intents to be processed
    time.sleep(1)

    # ── Best-effort notification dismiss ────────────────────────────
    # ``cmd notification dismiss`` is not available on all ROMs
    # (notably Samsung OneUI).  The force-stop below handles leftovers.
    ok, err = run_adb_checked(
        "shell", "cmd", "notification", "dismiss", "--all",
        timeout=_DISMISS_TIMEOUT,
    )
    if ok:
        attempts.append("dismiss_notifications")
    else:
        print(f"  [cleanup] dismiss_notifications (best-effort): {err}", file=sys.stderr)

    # ── Best-effort third-party clock force-stops ────────────────────
    for pkg in _CLOCK_PKGS:
        ok, err = run_adb_checked(
            "shell", "am", "force-stop", pkg,
            timeout=_FORCE_STOP_TIMEOUT,
        )
        if ok:
            attempts.append(f"force-stop:{pkg}")
        else:
            print(f"  [cleanup] force-stop {pkg} (best-effort): {err}", file=sys.stderr)

    # ── Critical: force-stop Jandal ──────────────────────────────────
    # This is the last-resort action.  If this fails the device may
    # still be buzzing.
    if force_stop_last:
        ok, err = run_adb_checked(
            "shell", "am", "force-stop", PACKAGE,
            timeout=_FORCE_STOP_TIMEOUT,
        )
        if ok:
            attempts.append(f"force-stop:{PACKAGE}")
        else:
            print(f"  [cleanup] force-stop {PACKAGE} FAILED: {err}", file=sys.stderr)
            print(f"  [cleanup]   This is the last-resort action — device may still be buzzing!",
                  file=sys.stderr)
            success = False

    print(f"  [cleanup] clock alerts: {' | '.join(attempts)}"
          + ("  ✓" if success else "  ✗"))
    return success


def cleanup_side_effects(wait_for_inference: bool = False) -> None:
    """Send a harmless query to flush pending LLM state.

    This does **not** cancel timers, alarms, or other active device alerts.
    Use ``cleanup_clock_alerts()`` for that purpose.

    The query ("what time is it") is a get_time route — safe, fast, and
    produces no device side effects.  It is used to clear the model's
    current working state between test cases so inference starts from an
    idle context.
    """
    send_text("what time is it", wait_for_inference=wait_for_inference)


# ═══════════════════════════════════════════════════════════════════════
# Result extraction helpers
# ═══════════════════════════════════════════════════════════════════════


def extract_intent(logcat_output: str) -> tuple[str | None, dict[str, str]]:
    """Extract the latest native intent name + params from logcat output.

    Parameter values come only from the debug-only verbose_params line. The default
    NativeIntentHandler line carries parameter keys, so the keys-only fallback leaves values empty.
    """
    verbose = list(VERBOSE_PARAMS_PATTERN.finditer(logcat_output))
    if verbose:
        match = verbose[-1]
        params = {
            kv.group(1): kv.group(2).strip()
            for kv in PARAM_EXTRACT_PATTERN.finditer(match.group(2))
        }
        return match.group(1), params
    matches = list(NATIVE_INTENT_PATTERN.finditer(logcat_output))
    if matches:
        match = matches[-1]
        keys = [key for key in match.group(2).split(",") if key]
        return match.group(1), {key: "" for key in keys}

    fallback = list(NATIVE_INTENT_NAME_PATTERN.finditer(logcat_output))
    if not fallback:
        return None, {}
    return fallback[-1].group(1), {}


_LLM_TOOL_EVENT_PATTERN = re.compile(
    r"event_seq:\s+(?P<event>tool_call|tool_result)\s+name=(?P<name>\S+)"
    r"(?:\s+argsLen=\d+)?"
    r"(?:\s+args=(?P<args>[^\n]+))?"
    r"(?:\s+resultType=(?P<result_type>\S+)\s+directReply=(?P<direct_reply>true|false)"
    r"\s+deliveredToModel=(?P<delivered_to_model>true|false))?"
)
_LLM_TOOL_SEQUENCE_PATTERN = re.compile(r"llm_tools_tool_sequence:\s*(.+)")


def extract_llm_tool_events(logcat_output: str) -> list[dict[str, str | bool]]:
    """Extract ordered, sanitized tool-call/result metadata from logcat."""
    events: list[dict[str, str | bool]] = []
    for match in _LLM_TOOL_EVENT_PATTERN.finditer(logcat_output):
        event: dict[str, str | bool] = {
            "event": match.group("event"),
            "name": match.group("name"),
        }
        if event["event"] == "tool_call" and event["name"] in {"load_skill", "run_intent"}:
            try:
                args = json.loads(match.group("args") or "")
            except (json.JSONDecodeError, TypeError):
                args = {}
            argument_name = "skill_name" if event["name"] == "load_skill" else "intent_name"
            argument_value = args.get(argument_name) if isinstance(args, dict) else None
            if isinstance(argument_value, str):
                evidence_name = "skill_name" if event["name"] == "load_skill" else "intent_name"
                event[evidence_name] = argument_value
        if match.group("result_type") is not None:
            event["result_type"] = match.group("result_type")
            event["direct_reply"] = match.group("direct_reply") == "true"
            event["delivered_to_model"] = match.group("delivered_to_model") == "true"
        events.append(event)
    return events


def extract_llm_tool_sequence(logcat_output: str) -> tuple[list[str], str | None]:
    """Return the last turn-level tool sequence and its safe summary marker."""
    matches = list(_LLM_TOOL_SEQUENCE_PATTERN.finditer(logcat_output))
    if not matches:
        return [], None
    summary = matches[-1].group(1).strip()
    turn = re.search(r"(?:^|\s)turn=([^\s]+)", summary)
    if turn is None:
        return [], summary
    sequence = [] if turn.group(1) == "none" else turn.group(1).split(">")
    return sequence, summary


def validate_llm_tool_sequence(
    expected: tuple[str, ...],
    actual_sequence: list[str],
    events: list[dict[str, str | bool]],
    expected_load_skill_name: str | None = None,
    expected_nested_intent: str | None = None,
) -> list[str]:
    """Validate ordered calls, safe targets, handoff, and terminal success."""
    failures: list[str] = []
    if actual_sequence != list(expected):
        failures.append(
            f"turn tool sequence: expected {list(expected)!r}, got {actual_sequence!r}"
        )

    call_indices = [i for i, event in enumerate(events) if event["event"] == "tool_call"]
    called_names = [str(events[i]["name"]) for i in call_indices]
    if called_names != list(expected):
        failures.append(f"tool_call order: expected {list(expected)!r}, got {called_names!r}")
    result_names = [
        str(event["name"]) for event in events if event["event"] == "tool_result"
    ]
    if result_names != list(expected):
        failures.append(f"tool_result order: expected {list(expected)!r}, got {result_names!r}")
    if expected_load_skill_name is not None:
        load_skill_call = next(
            (
                event for event in events
                if event["event"] == "tool_call" and event["name"] == "load_skill"
            ),
            None,
        )
        actual_skill_name = load_skill_call.get("skill_name") if load_skill_call else None
        if actual_skill_name != expected_load_skill_name:
            failures.append(
                "load_skill target: expected "
                f"{expected_load_skill_name!r}, got {actual_skill_name!r}"
            )

    if expected_nested_intent is not None:
        run_intent_call = next(
            (
                event for event in events
                if event["event"] == "tool_call" and event["name"] == "run_intent"
            ),
            None,
        )
        actual_nested_intent = run_intent_call.get("intent_name") if run_intent_call else None
        if actual_nested_intent != expected_nested_intent:
            failures.append(
                "run_intent action: expected "
                f"{expected_nested_intent!r}, got {actual_nested_intent!r}"
            )
    for position, (call_index, name) in enumerate(zip(call_indices, expected)):
        next_call_index = call_indices[position + 1] if position + 1 < len(call_indices) else len(events)
        result = next(
            (
                event for event in events[call_index + 1:next_call_index]
                if event["event"] == "tool_result"
            ),
            None,
        )
        if result is None:
            failures.append(f"missing tool_result for {name}")
            continue
        if result["name"] != name:
            failures.append(f"tool_result mismatch: expected {name}, got {result['name']}")
            continue
        if name == "load_skill":
            if result.get("result_type") != "Success":
                failures.append("load_skill result was not successful")
            if result.get("delivered_to_model") is not True:
                failures.append("load_skill result was not delivered to the model")
        elif position == len(expected) - 1:
            if result.get("result_type") not in {"Success", "DirectReply"}:
                failures.append(f"terminal tool {name} did not succeed")
            elif result.get("result_type") == "DirectReply" and result.get("direct_reply") is not True:
                failures.append(f"terminal tool {name} did not report a direct reply")
    return failures


def extract_reply(logcat_output: str) -> str | None:
    """Extract the latest reply text from logcat, if any.
    Checks verbose_direct_reply and verbose_reply lines (debug verbose logging only; the default lines carry lengths).
    """
    direct_matches = DIRECT_REPLY_PATTERN.findall(logcat_output)
    llm_matches = LLM_TOOLS_ASSISTANT_REPLY_PATTERN.findall(logcat_output)
    # Prefer the latest of whichever marker type fired, by return order
    if direct_matches and llm_matches:
        # Both present — take whichever came last by comparing last positions
        return direct_matches[-1] if logcat_output.rfind("verbose_direct_reply:") > logcat_output.rfind("verbose_reply:") else llm_matches[-1]
    if direct_matches:
        return direct_matches[-1]
    if llm_matches:
        return llm_matches[-1]
    return None


def compare_params(
    expected: dict[str, str] | None,
    actual: dict[str, str],
    ignored_params: frozenset[str] | None = None,
) -> tuple[bool, list[str]]:
    """Compare expected vs actual parameter dicts with tolerant matching."""
    if not expected:
        return True, []
    if actual is None:
        return False, ["Actual params missing"]
    failures: list[str] = []
    ignored = ignored_params or frozenset()
    for key, val in expected.items():
        if key in ignored:
            continue
        actual_val = actual.get(key)
        if actual_val is None:
            failures.append(f"Missing param {key}")
            continue
        expected_text = str(val).lower()
        actual_text = str(actual_val).lower()
        if expected_text not in actual_text and actual_text not in expected_text:
            failures.append(f"Param '{key}': expected {val!r}, got {actual_val!r}")
    return len(failures) == 0, failures


check_params = compare_params


# ═══════════════════════════════════════════════════════════════════════
# Profile helper
# ═══════════════════════════════════════════════════════════════════════


def send_profile(profile_text: str) -> None:
    """Deliver ``profile_text`` via onNewIntent to trigger profile extraction."""
    single_line = profile_text.replace("\n", "\\n")
    run_adb(
        "shell",
        "am",
        "start",
        "-n",
        ACTIVITY,
        "--activity-clear-top",
        "--activity-single-top",
        *harness_token_extras(),
        "--es",
        "profile_text",
        shlex.quote(single_line),
    )


def extract_profile_result(logcat_output: str) -> dict[str, str | None]:
    """Parse profile extraction method and structured fields from logcat."""
    used_llm = bool(PROFILE_LLM_PATTERN.search(logcat_output))
    used_fallback = bool(PROFILE_FALLBACK_PATTERN.search(logcat_output))
    # The app logs YAML field names (name:, role:, location:) as the log message
    # content via Log.d("KernelAI", ...), so we match the field name after any
    # logcat prefix content.  The prefix comes from logcat -v brief
    # ("D/KernelAI(PID): ") and is not part of the message.
    # Using $ with MULTILINE anchors to end-of-line; . doesn't cross \n.
    name_match = re.search(r"name:\s*(.+)$", logcat_output, flags=re.MULTILINE)
    role_match = re.search(r"role:\s*(.+)$", logcat_output, flags=re.MULTILINE)
    location_match = re.search(r"location:\s*(.+)$", logcat_output, flags=re.MULTILINE)
    return {
        "method": "llm" if used_llm else ("regex" if used_fallback else None),
        "name": name_match.group(1).strip() if name_match else None,
        "role": role_match.group(1).strip() if role_match else None,
        "location": location_match.group(1).strip() if location_match else None,
    }
