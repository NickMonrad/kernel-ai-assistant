"""
ADB Skill Harness — test runners.

run_tests, run_llm_tools, run_profile_tests, and supporting helpers.
"""

from __future__ import annotations

import os
import re
import shlex
import sys
import time
from datetime import datetime, timezone
import json
from itertools import groupby
from operator import itemgetter

from adb_harness.cases import PHASES, TEST_CASES, PROFILE_TEST_CASES, LLM_TOOLS_CASES
from adb_harness.config import (
    ACTIVITY,
    ADB,
    PACKAGE,
    LLM_TOOLS_ROUTE_PATTERN,
    LLM_TOOLS_NATIVE_TOOL_PATTERN,
    LLM_TOOLS_LEGACY_TOOL_PATTERN,
    LLM_TOOLS_SKILL_RESULT_PATTERN,
    LLM_TOOLS_MESSAGE_SAVED_PATTERN,
    LLM_TOOLS_RETRY_PATTERN,
    LLM_TOOLS_TOOL_SEQUENCE_PATTERN,
    LLM_TOOLS_TOOL_CHIP_PATTERN,
    LLM_TOOLS_SLOT_FILL_PATTERN,
    INTENT_MATCH_PATTERN,
    MARKER_TIMEOUT_PATTERN,
    SLOT_FILL_MARKERS,
    WAIT_SECONDS,
    LOGCAT_TAG,
    PROFILE_WAIT_SECONDS,
    REPORTS_DIR,
)
from adb_harness.model_readiness import (
    preflight_model_readiness,
    ModelReadinessEvidence,
    EXIT_MODEL_NOT_READY,
    EXIT_CLEANUP_FAILED,
)
from adb_harness.device import (
    capture_fresh_logcat,
    set_real_call_case_allowed,
    restore_run_stayon,
    set_run_stayon,
    _keep_foreground_until_inference_starts,
    write_log_boundary,
    harness_token_extras,
    _filter_lines_after_boundary,
    check_oracle,
    check_logcat_stream,
    check_email_fixture,
    cleanup_clock_alerts,
    cleanup_side_effects,
    clear_logcat,
    dismiss_notifications,
    extract_intent,
    extract_llm_tool_events,
    extract_llm_tool_sequence,
    validate_llm_tool_sequence,
    extract_profile_result,
    extract_reply,
    logcat_restart,
    check_params,
    logcat_start,
    read_logcat,
    read_logcat_all,
    logcat_wait,
    run_adb,
    send_quick_action,
    send_slot_reply,
    send_text,
    send_profile,
    setup_contact_alias_fixture,
    setup_contact_family_fixture,
    start_keepalive,
    stop_keepalive,
    teardown_contact_alias_fixture,
    teardown_contact_family_fixture,
)


from adb_harness.models import (
    LLMToolsResult, LLMToolsTestCase, ProfileTestCase, TestCase, TestResult,
    derive_failure_bucket, derive_status, is_clean_pass,
)
from adb_harness.selectors import _select_tests, places_real_call
from adb_harness.reporting import (
    analyse_results,
    check_oom_sanity,
    post_pr_comment,
    save_report,
    save_llm_tools_report,
)

from adb_harness.local_transcripts import (
    begin_local_llm_tools_capture,
    save_local_llm_tools_transcript,
)

# Module-level fixture state — set during isolated warmup, read during test execution
_isolated_known_missing: frozenset[str] = frozenset()


def _known_missing_fixtures(
    family_contacts_available: bool,
    email_account_available: bool,
) -> frozenset[str]:
    """Build explicit fixture state from independent preflight checks."""
    missing: set[str] = set()
    if not family_contacts_available:
        missing.add("contacts:family_seed")
    if not email_account_available:
        missing.add("contacts:email_contact_seed")
    return frozenset(missing)


def _mark_missing_fixture_xfail(
    result: TestResult,
    known_missing_fixtures: frozenset[str],
) -> None:
    """Mark a failed case as expected only when its exact fixture is unavailable."""
    if result.fixture in known_missing_fixtures and not is_clean_pass(result):
        result.xfail = True
        result.xfail_reason = (
            f"fixture_missing: required fixture '{result.fixture}' is unavailable"
        )


def _message_persistence_failure(
    tc: LLMToolsTestCase,
    message_saved: str | None,
) -> str | None:
    """Enforce persisted chat for normal cases and ephemeral turns for safe probes."""
    if tc.safe_run_intent_test:
        if message_saved:
            return "Safe run-intent test unexpectedly persisted a chat message"
        return None
    if not message_saved:
        return "No ChatMessage.toolCall persistence marker found"
    return None


def _parse_tool_marker(marker: str | None) -> dict[str, str]:
    """Parse a key=value-style marker string into a dict.
    Also handles request=<json> by parsing the JSON and merging its
    top-level string keys into the result dict, so field assertions
    (e.g. expected_fields={"query": "Battle of Hastings"}) work
    against the native tool marker's JSON request payload.
    For legacy raw-text markers (raw=<|tool_call>call:<tool>{...}):
    extracts the tool name and merges JSON fields from the raw text
    so the same assertion logic works for both paths.
    """
    if not marker:
        return {}
    result: dict[str, str] = {}
    for kv in re.finditer(r"(\w+)=((?:(?!\s+\w+=).)+)", marker):
        result[kv.group(1)] = kv.group(2)
    # If there's a request=<json> field, merge its top-level string values
    if "request" in result:
        try:
            parsed = json.loads(result["request"])
            if isinstance(parsed, dict):
                for k, v in parsed.items():
                    if isinstance(v, str):
                        result[k] = v
        except (json.JSONDecodeError, TypeError):
            pass
    # Legacy raw-text marker: extract tool name and merge JSON from
    # the raw content (format: <|tool_call>call:<tool>{<json>})
    if "raw" in result:
        raw = result["raw"]
        # Extract tool name: call:<toolName>{
        tool_m = re.search(r"call:(\w+)\{", raw)
        if tool_m and "tool" not in result:
            result["tool"] = tool_m.group(1)
        # Extract key=value fields from Gemma-4 tool call format:
        #   <key>:<|"|><value><|"|>
        # JSON parsing won't work because keys are unquoted.
        for fv in re.finditer(r"(\w+):<\\?\|\\?\"\\?\|>(.+?)<\\?\|\\?\"\\?\|>", raw):
            result[fv.group(1)] = fv.group(2)
    return result


def _extract_tool_chip_name(log: str) -> str | None:
    """Extract the tool value from ChatViewModel's tool-chip marker."""
    match = LLM_TOOLS_TOOL_CHIP_PATTERN.search(log)
    return match.group(1) if match else None


def _extract_nested_intent(
    native_data: dict[str, str],
    legacy_data: dict[str, str],
) -> str | None:
    """Return the intent_name carried by run_intent's native/legacy request."""
    for data in (native_data, legacy_data):
        intent = data.get("intent_name") or data.get("nested_intent")
        if intent:
            return intent
    return None


# #2431: a get_weather place with no match falls through to the model. The NativeIntentHandler line for it is logged
# before the skill runs, so the fall-through marker is the only thing that excuses that line.
_WEATHER_SKILL_FALLTHROUGH_PATTERN = re.compile(
    r"ADB_ROUTE_DECISION commandId=\S+ result=skill_fallthrough intent=get_weather\b"
)


def _forbidden_triggered(forbidden: list[str], all_intents: list[str], logcat: str) -> list[str]:
    """Forbidden intents that really fired. get_weather is excused only when its skill fall-through marker is present."""
    excused = {"get_weather"} if _WEATHER_SKILL_FALLTHROUGH_PATTERN.search(logcat) else set()
    return [fi for fi in forbidden if fi in all_intents and fi not in excused]


def _route_marker_is_fallthrough(route_marker: str | None) -> bool:
    """Require explicit router fallthrough; native tool execution also logs its handler."""
    return bool(route_marker and re.search(r"\bresult=fallthrough\b", route_marker))


_ADB_INTENT_INPUT_PATTERN = re.compile(
    r"ADB_INTENT_TRACE commandId=\S+ input=(?P<input>.*?) submitMode=\S+"
)


def _case_input_failures(log: str, expected_message: str) -> list[str]:
    """Reject missing, duplicated, or foreign chat prompts inside a case boundary."""
    observed = [match.group("input") for match in _ADB_INTENT_INPUT_PATTERN.finditer(log)]
    if not observed:
        return ["No ADB_INTENT_TRACE prompt marker found after case boundary"]
    if len(observed) != 1:
        return [
            "Multiple ADB_INTENT_TRACE prompt markers found after case boundary; "
            "another device input may have contaminated this case"
        ]
    if observed[0] != expected_message[:120]:
        return ["ADB_INTENT_TRACE prompt does not match the selected case"]
    return []



def _missing_reply_terms(reply: str, expected_terms: list[str]) -> list[str]:
    """Return all required case-insensitive terms absent from a reply."""
    lowered = reply.lower()
    return [term for term in expected_terms if term.lower() not in lowered]


def _contains_raw_tool_content(reply: str) -> bool:
    """Detect tool protocol or loaded run_intent instructions in a visible reply."""
    lowered = reply.lower()
    return any(
        marker in lowered
        for marker in (
            "<|tool_call",
            "<|tool_result",
            "llm_tools_",
            "event_seq:",
            "run_intent: perform a native android device action",
            "available model-callable intents:",
            "parameters (pass as json",
        )
    ) or bool(
        re.search(
            r"(?:load_skill\s*\(|runintent\s*\(\s*intentname\s*=|"
            r'\{\s*"name"\s*:\s*"(?:load_skill|run_intent)")',
            reply,
            re.IGNORECASE,
        )
    )

def _poll_for_all_markers(
    patterns: dict[str, re.Pattern[str]],
    timeout: float = 120,
    poll_interval: float = 2.0,
    boundary: str | None = None,
    initial_logcat: str = "",
    expected_message: str | None = None,
) -> tuple[dict[str, str | None], str]:
    """Poll multiple markers from one log buffer, optionally after a fresh boundary.

    ``initial_logcat`` may contain the synchronized boundary snapshot collected
    before sending the prompt. Keeping it in the accumulated buffer makes the
    filter fail closed without racing queued preflight lines against the case.
    Accumulates a single log buffer across poll iterations so markers arriving
    together cannot be consumed by sequential readers. With ``boundary``, stale
    pre-case log lines are excluded before matching or returning evidence. A
    foreign or duplicate prompt marker ends polling immediately; the caller
    records the same contamination failure from the returned log.
    """
    deadline = time.time() + timeout
    accumulated = initial_logcat
    search_log = "__BOUNDARY_NOT_FOUND__" if boundary is not None else accumulated
    results: dict[str, str | None] = {k: None for k in patterns}
    while time.time() < deadline:
        time.sleep(poll_interval)
        accumulated += "\n" + read_logcat_all()
        search_log = (
            _filter_lines_after_boundary(accumulated, boundary)
            if boundary is not None
            else accumulated
        )
        # Do not accept or return any pre-case marker if the boundary is absent.
        if search_log != "__BOUNDARY_NOT_FOUND__":
            if expected_message is not None and _ADB_INTENT_INPUT_PATTERN.findall(search_log):
                if _case_input_failures(search_log, expected_message):
                    break
            for key, pat in patterns.items():
                if results[key] is not None:
                    continue
                m = pat.search(search_log)
                if m:
                    results[key] = m.group(1).strip() if m.lastindex else m.group(0).strip()
        # Keep screen on and app foregrounded (Android 15+ foreground service)
        run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(0.1)
        run_adb("shell", "input", "tap", "500", "1000")
        # Early exit if all markers found
        if all(v is not None for v in results.values()):
            break
    return results, search_log


def _clear_conversation() -> None:
    """Force-stop the app to clear conversation state and model caches."""
    run_adb("shell", "am", "force-stop", PACKAGE)
    time.sleep(1)

def _reset_app_process(reason: str) -> None:
    """Return to launcher, dismiss overlays, and force-stop the app.

    Safe isolation for suite and phase boundaries: preserves app data and
    downloaded models while clearing foreground UI and in-process routing state.
    """
    print(f"  [reset] {reason} — returning HOME, dismissing overlays, force-stopping app")
    run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(0.2)
    run_adb("shell", "input", "keyevent", "KEYCODE_HOME")
    time.sleep(0.5)
    dismiss_notifications()
    run_adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.2)
    run_adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.2)
    run_adb("shell", "am", "force-stop", PACKAGE)
    time.sleep(1)





def run_llm_tools(dry_run: bool = False, case_ids: list[str] | None = None) -> int:
    """Execute the llm_tools harness phase. Returns non-zero on failures.

    Args:
        dry_run: Print selected cases without device interaction.
        case_ids: Optional list of case names to filter on (matched against
            ``LLMToolsTestCase.name``). When None, runs all cases.

    When no filter is set, runs every case in ``LLM_TOOLS_CASES``.
    When *case_ids* is set, only cases whose ``.name`` appears in the list
    are executed (case-insensitive match).

    Requires runtime marker emission in the app code (ChatViewModel,
    ``llm_tools_route``, ``llm_tools_native_tool``, ``llm_tools_legacy_tool``,
    ``llm_tools_skill_result``, and ``llm_tools_message_toolcall_saved``).
    Without these markers the harness will fail every case.

    This runner is separate from run_tests() because it has different data models,
    observability requirements, and state management (conversation isolation per case).
    """
    # Build active cases (filtered by case_ids, or all)
    active_cases: list[LLMToolsTestCase] = LLM_TOOLS_CASES
    if case_ids:
        ids_lower = [c.lower() for c in case_ids]
        active_cases = [tc for tc in LLM_TOOLS_CASES if tc.name.lower() in ids_lower]
        if not active_cases:
            print(f"ERROR: --case filter {case_ids!r} matched no llm_tools cases. "
                  f"Available names: {[c.name for c in LLM_TOOLS_CASES]}", file=sys.stderr)
            return 1

    if dry_run:
        print("=" * 70)
        print("  LLM TOOLS E2E — DRY RUN (no device interaction)")
        print("=" * 70)
        print()
        if case_ids:
            print(f"  Filter: --case {','.join(case_ids)} ({len(active_cases)} of {len(LLM_TOOLS_CASES)} cases)")
            print()
        for i, tc in enumerate(active_cases, 1):
            print(f"  [{i:2d}] {tc.name}: \"{tc.message}\"")
            print(f"       expected → {tc.expected_top_level_tool}"
                  f"{f' (nested: {tc.expected_nested_intent})' if tc.expected_nested_intent else ''}")
            if tc.expected_fields:
                print(f"       fields   → {tc.expected_fields}")
            print(f"       expect: no_regex_match={tc.expect_no_regex_match}"
                  f" no_classifier={tc.expect_no_classifier_match}"
                  f" no_slot_fill={tc.expect_no_slot_fill}"
                  f" no_retry={tc.expect_no_retry}")
        print()
        print(f"  Total: {len(active_cases)} test case{'s' if len(active_cases) != 1 else ''}")
        print("=" * 70)
        return 0

    if not os.path.isfile(ADB):
        print(f"ERROR: ADB not found at {ADB}", file=sys.stderr)
        return 1
    suite_started_at = time.monotonic()

    print("=" * 70)
    print("  LLM TOOLS E2E TEST")
    print("=" * 70)
    # Start host-side logcat streaming (required for all read_logcat_all() calls below)
    logcat_start()
    # Keep screen on (30 min timeout) so the device doesn't lock mid-test
    run_adb("shell", "settings", "put", "system", "screen_off_timeout", "1800000")

    # Preflight: prove model stack ready and MiniLM ready.
    # Dismiss any notification overlays first (Samsung Calendar, etc.)
    dismiss_notifications()
    # Force-stop to ensure clean process state before warmup
    run_adb("shell", "am", "force-stop", PACKAGE)
    time.sleep(1)
    run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    run_adb("shell", "am", "start", "-n", ACTIVITY)
    time.sleep(3)
    clear_logcat()

    # Warmup probe: send a deterministic query so the model stack initializes.
    # Keep app in foreground until routing completes (Android 15+ constraint).
    # _keep_foreground_until_inference_starts() already proves the model stack is ready
    # by detecting OrchTest: or InferenceGenerationService markers.
    boundary = write_log_boundary()
    run_adb("shell", "am", "start", "-n", ACTIVITY, *harness_token_extras(), "--es", "chat_input", shlex.quote("what time is it"))
    _keep_foreground_until_inference_starts(boundary=boundary)

    # MiniLM readiness check: send a prompt that exercises MiniLM, wait for classifier result.
    # _keep_foreground_until_inference_starts() already proves routing works.
    print("  [preflight] Proving MiniLM ready ...", end=" ", flush=True)
    clear_logcat()
    run_adb("shell", "am", "force-stop", PACKAGE)
    time.sleep(1)
    boundary = write_log_boundary()
    run_adb("shell", "am", "start", "-n", ACTIVITY, *harness_token_extras(), "--es", "chat_input", shlex.quote("what time is it"))
    _keep_foreground_until_inference_starts(boundary=boundary)
    print("ready")
    # Pre-run cleanup: cancel Jandal clock alerts and silence any fired timers
    print("  [preflight] Cleaning up timers/alarms ...", end=" ", flush=True)
    if not cleanup_clock_alerts(force_stop_last=False):
        print("FAILED")
        print("  [preflight] ❌ Pre-run cleanup failed — aborting to avoid buzzing device.",
              file=sys.stderr)
        logcat_stop()
        return EXIT_CLEANUP_FAILED
    print("done")
    clear_logcat()
    time.sleep(WAIT_SECONDS)
    clear_logcat()
    time.sleep(1)
    print()

    # Run each golden prompt in isolation
    results: list[LLMToolsResult] = []
    total = len(active_cases)
    failures = 0

    for idx, tc in enumerate(active_cases, 1):
        print(f"  [{idx:2d}/{total}] {tc.name}: \"{tc.message}\" ...", end=" ", flush=True)

        # Isolate: force-stop, dismiss overlays, then send prompt
        _clear_conversation()
        # Dismiss any notification overlays (Samsung Calendar, etc.)
        run_adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.3)
        run_adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.3)
        clear_logcat()
        time.sleep(0.5)
        set_real_call_case_allowed(False)  # re-arm the per-case make_call hang-up
        case_boundary = f"__LLM_TOOLS_CASE_BOUNDARY_{tc.name}_{time.time_ns()}__"
        run_adb("shell", "log", "-t", LOGCAT_TAG, "-p", "i", case_boundary)
        # Synchronize the persistent stream before launching the case. Draining the
        # host buffer alone can let queued warmup lines arrive after this boundary.
        boundary_logcat = logcat_wait(case_boundary, timeout=10.0)

        # Send the prompt, then keep foreground until inference starts (Android 15+
        # requires the app to be foreground-eligible to start InferenceGenerationService).
        capture_started = begin_local_llm_tools_capture()
        if not capture_started:
            print(
                f"  [local transcript] capture unavailable for {tc.name}",
                file=sys.stderr,
            )
        test_message = (
            f"__orchtest:safe_run_intent:{tc.message}"
            if tc.safe_run_intent_test
            else tc.message
        )
        case_started_at = time.monotonic()
        send_text(test_message, wait_for_inference=False)
        _keep_foreground_until_inference_starts(timeout=120.0, boundary=case_boundary)
        # Poll for all markers simultaneously from a single accumulated buffer,
        # avoiding the log-draining bug where sequential _poll_for_marker calls
        # consume markers that arrived together.
        patterns = {
            "route": LLM_TOOLS_ROUTE_PATTERN,
            "native_tool": LLM_TOOLS_NATIVE_TOOL_PATTERN,
            "legacy_tool": LLM_TOOLS_LEGACY_TOOL_PATTERN,
            "skill_result": LLM_TOOLS_SKILL_RESULT_PATTERN,
            "message_saved": LLM_TOOLS_MESSAGE_SAVED_PATTERN,
        }
        if tc.expected_tool_sequence is not None:
            patterns["tool_chip"] = LLM_TOOLS_TOOL_CHIP_PATTERN
            patterns["tool_sequence"] = LLM_TOOLS_TOOL_SEQUENCE_PATTERN
        markers, final_log = _poll_for_all_markers(
            patterns,
            timeout=tc.post_start_marker_timeout_seconds,
            boundary=case_boundary,
            initial_logcat=boundary_logcat,
            expected_message=tc.message,
        )
        tool_events = extract_llm_tool_events(final_log)
        actual_tool_sequence, tool_sequence_marker = extract_llm_tool_sequence(final_log)
        route_marker = markers["route"]
        native_tool = markers["native_tool"]
        legacy_tool = markers["legacy_tool"]
        skill_result = markers["skill_result"]
        message_saved = markers["message_saved"]
        # Check for slot-fill and retry markers (from the same accumulated log)
        retry_seen = bool(LLM_TOOLS_RETRY_PATTERN.search(final_log))
        slot_fill_seen = bool(LLM_TOOLS_SLOT_FILL_PATTERN.search(final_log))
        # Extract tool info from markers
        native_data = _parse_tool_marker(native_tool)
        legacy_data = _parse_tool_marker(legacy_tool)
        actual_top_level = native_data.get("tool") or legacy_data.get("tool")
        actual_nested = _extract_nested_intent(native_data, legacy_data)

        # Parse ChatViewModel's `tool=<name>` chip marker to the bare tool name.
        chip_text = _extract_tool_chip_name(final_log)

        # Extract reply
        reply_text = extract_reply(final_log)

        # Build assertion failures
        failures_list: list[str] = []

        # #1074: When expect_no_tool_call is True, skip tool-specific checks
        if tc.expect_no_tool_call:
            if actual_top_level is not None:
                failures_list.append(
                    f"expected no tool call but got {actual_top_level!r}"
                )
        else:
            # Normal tool-call checks
            if not chip_text:
                failures_list.append("No tool_chip_visible marker found")

            if actual_top_level != tc.expected_top_level_tool:
                failures_list.append(
                    f"tool name: expected {tc.expected_top_level_tool!r}, got {actual_top_level!r}"
                )

            if tc.expected_nested_intent and actual_nested != tc.expected_nested_intent:
                failures_list.append(
                    f"nested intent: expected {tc.expected_nested_intent!r}, got {actual_nested!r}"
                )

            if not (native_tool or legacy_tool):
                failures_list.append("No native-tool or legacy-tool marker found")

            persistence_failure = _message_persistence_failure(tc, message_saved)
            if persistence_failure:
                failures_list.append(persistence_failure)

            if actual_top_level and not skill_result:
                failures_list.append("No skill_result marker found")

        # #1074: Log contains check (applies to both tool and no-tool cases)
        log_contains_match = False
        if tc.expect_log_contains is not None:
            log_contains_match = tc.expect_log_contains in final_log
            if not log_contains_match:
                failures_list.append(
                    f"log_contains: expected {tc.expect_log_contains!r} not found in logcat"
                )

        # #1074: Reply content assertion (applies to both tool and no-tool cases)
        reply_terms_match = False
        if tc.expected_reply_contains:
            if reply_text:
                reply_lower = reply_text.lower()
                reply_terms_match = any(
                    term.lower() in reply_lower
                    for term in tc.expected_reply_contains
                )
                if not reply_terms_match:
                    failures_list.append(
                        f"reply_content: expected one of {tc.expected_reply_contains!r} "
                        f"not found in reply ({reply_text[:120]!r})"
                    )
            else:
                failures_list.append(
                    f"reply_content: expected one of {tc.expected_reply_contains!r} "
                    f"but no reply text was extracted"
                )
        reply_terms_all_match = False
        if tc.expected_reply_contains_all:
            if reply_text:
                missing_reply_terms = _missing_reply_terms(
                    reply_text,
                    tc.expected_reply_contains_all,
                )
                reply_terms_all_match = not missing_reply_terms
                if missing_reply_terms:
                    failures_list.append(
                        f"reply_content: missing required terms {missing_reply_terms!r}"
                    )
            else:
                failures_list.append(
                    "reply_content: required terms could not be checked without reply text"
                )


        # Field checks (only when tools are called and fields are expected)
        if tc.expected_fields and actual_top_level:
            merged_data = {**native_data, **legacy_data}
            for k, v in tc.expected_fields.items():
                actual_v = merged_data.get(k)
                if actual_v is None:
                    failures_list.append(f"field {k!r}: missing")
                elif v.lower() not in actual_v.lower() and actual_v.lower() not in v.lower():
                    failures_list.append(f"field {k!r}: expected {v!r}, got {actual_v!r}")

        failures_list.extend(_case_input_failures(final_log, tc.message))

        if tc.expect_no_regex_match and not _route_marker_is_fallthrough(route_marker):
            failures_list.append(
                "Expected deterministic router fallthrough before Gemma; "
                f"got route marker {route_marker!r}"
            )

        if tc.expect_no_classifier_match and "ClassifierMatch" in final_log:
            failures_list.append("ClassifierMatch before Gemma generation")

        if tc.expect_no_slot_fill and slot_fill_seen:
            failures_list.append("Slot-fill path triggered before Gemma")

        if tc.expect_no_retry and retry_seen:
            failures_list.append("Model retry observed (raw_tool_call_retry_succeeded / hallucination_retry_succeeded)")

        # Route-decision marker (always required)
        if not route_marker:
            failures_list.append("No route-decision marker found")

        # Result mode check (only when tools are called)
        if tc.expected_result_mode != "unknown" and actual_top_level:
            skill_data = _parse_tool_marker(skill_result)
            mode = skill_data.get("mode", "unknown")
            if mode != tc.expected_result_mode:
                failures_list.append(f"result mode: expected {tc.expected_result_mode!r}, got {mode!r}")
        if tc.expected_tool_sequence is not None:
            failures_list.extend(
                validate_llm_tool_sequence(
                    tc.expected_tool_sequence,
                    actual_tool_sequence,
                    tool_events,
                    expected_load_skill_name=tc.expected_load_skill_name,
                    expected_nested_intent=tc.expected_nested_intent,
                )
            )
            skill_data = _parse_tool_marker(skill_result)
            if skill_data.get("success", "").lower() != "true":
                failures_list.append("Terminal skill_result marker did not report success")
            if chip_text != tc.expected_top_level_tool:
                failures_list.append(
                    f"terminal tool chip: expected {tc.expected_top_level_tool!r}, got {chip_text!r}"
                )
            if not reply_text:
                failures_list.append("No final user-visible reply found")
            elif _contains_raw_tool_content(reply_text):
                failures_list.append("Final reply exposed raw tool protocol or internal instructions")


        passed = len(failures_list) == 0
        result = LLMToolsResult(
            index=idx,
            name=tc.name,
            message=tc.message,
            expected_top_level_tool=tc.expected_top_level_tool,
            actual_top_level_tool=actual_top_level,
            actual_nested_intent=actual_nested,
            route_marker=route_marker,
            native_tool_marker=native_tool,
            legacy_tool_marker=legacy_tool,
            skill_result_marker=skill_result,
            message_saved_marker=message_saved,
            retry_seen=retry_seen,
            slot_fill_seen=slot_fill_seen,
            chip_text=chip_text,
            reply_text=reply_text,
            passed=passed,
            failures=failures_list,
            no_tool_call_requested=tc.expect_no_tool_call,
            log_contains_required=tc.expect_log_contains,
            log_contains_match=log_contains_match,
            expected_reply_terms=tc.expected_reply_contains,
            reply_terms_match=reply_terms_match,
            expected_reply_terms_all=tc.expected_reply_contains_all,
            reply_terms_all_match=reply_terms_all_match,
            expected_tool_sequence=(
                list(tc.expected_tool_sequence) if tc.expected_tool_sequence is not None else None
            ),
            actual_tool_sequence=actual_tool_sequence,
            tool_sequence_marker=tool_sequence_marker,
            tool_event_evidence=tool_events,
            elapsed_seconds=time.monotonic() - case_started_at,
        )
        results.append(result)

        if passed:
            print("✓")
        else:
            failures += 1
            print(f"✗ ({'; '.join(failures_list)})")
        if capture_started:
            transcript_path = save_local_llm_tools_transcript(
                case_index=idx,
                case_name=tc.name,
                harness_prompt=tc.message,
                outcome={
                    "passed": result.passed,
                    "failures": result.failures,
                    "expected_top_level_tool": result.expected_top_level_tool,
                    "actual_top_level_tool": result.actual_top_level_tool,
                    "actual_nested_intent": result.actual_nested_intent,
                    "route_marker": result.route_marker,
                    "native_tool_marker": result.native_tool_marker,
                    "legacy_tool_marker": result.legacy_tool_marker,
                    "skill_result_marker": result.skill_result_marker,
                    "message_saved_marker": result.message_saved_marker,
                    "retry_seen": result.retry_seen,
                    "slot_fill_seen": result.slot_fill_seen,
                    "chip_text": result.chip_text,
                    "harness_reply_text": result.reply_text,
                },
            )
            if transcript_path is None:
                print(
                    f"  [local transcript] unavailable for {tc.name}",
                    file=sys.stderr,
                )
            else:
                print(f"  [local transcript] saved → {transcript_path}", file=sys.stderr)


        # Brief pause between cases
        time.sleep(2)

    # Summary
    print()
    print("-" * 70)
    print(f"  {'#':>3}  {'RESULT':>6}  {'EXPECTED':<24}  {'ACTUAL':<24}  {'NAME':<30}")
    print("-" * 70)
    for r in results:
        icon = "  ✓" if r.passed else "  ✗"
        actual = r.actual_top_level_tool or "NO_MATCH"
        nested = f" (nested: {r.actual_nested_intent})" if r.actual_nested_intent else ""
        print(f"  {r.index:3d}  {icon:>6}  {r.expected_top_level_tool:<24}  {actual + nested:<24}  \"{r.message}\"")
    print("-" * 70)
    print(f"  PASSED: {total - failures}/{total}  FAILED: {failures}/{total}")
    print("=" * 70)

    # Save report
    run_ts = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H-%M-%SZ")
    report_path = save_llm_tools_report(
        results,
        elapsed=time.monotonic() - suite_started_at,
        partial=False,
        run_ts=run_ts,
    )
    print(f"  Report saved → {report_path}")
    return 1 if failures > 0 else 0

def _save_readiness_failure(evidence: ModelReadinessEvidence) -> None:
    """Persist model-readiness failure evidence to a JSON file before exit."""
    from datetime import datetime, timezone
    ts = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H-%M-%SZ")
    path = REPORTS_DIR / f"{ts}_model-readiness-failure.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        __import__("json").dumps(evidence.to_dict(), indent=2)
    )
    print(f"  [preflight] Failure evidence saved → {path}")



def _resolve_phases(phases: list[str] | None) -> list[str] | None:
    """Resolve --phases tokens to a list of selected phase names.

    Accepts phase names (e.g. ``"weather"``) or 1-based numeric indices
    (e.g. ``"3"``). Invalid tokens print an error and return ``[]``;
    ``None`` input returns ``None`` (all phases).

    Returns:
        Selected phase name list, ``None`` for all phases,
        or ``[]`` on error (caller should return 1).
    """
    if phases is None:
        return None

    phase_names = [name for name, _ in PHASES]
    selected_indices: set[int] = set()

    for token in phases:
        token = token.strip()
        if token.isdigit():
            n = int(token)
            if not (1 <= n <= len(PHASES)):
                print(
                    f"ERROR: --phases {token!r} out of range "
                    f"(1–{len(PHASES)}). Valid phases: "
                    f"{', '.join(f'{i+1}={n}' for i, (n, _) in enumerate(PHASES))}",
                    file=sys.stderr,
                )
                return []
            selected_indices.add(n - 1)
        else:
            if token not in phase_names:
                print(
                    f"ERROR: --phases {token!r} not recognised. "
                    f"Valid phases: {', '.join(phase_names)}",
                    file=sys.stderr,
                )
                return []
            selected_indices.add(phase_names.index(token))

    if not selected_indices:
        # No valid tokens — empty or all-whitespace input
        print(
            "ERROR: --phases requires at least one phase name or number.",
            file=sys.stderr,
        )
        print(f"  Valid phases: {', '.join(phase_names)}", file=sys.stderr)
        return []

    return [phase_names[i] for i in sorted(selected_indices)]

# ── Clock-item safety: teardown and misroute guard ─────────────────────────
_CLOCK_SET_INTENTS = frozenset({"set_alarm", "set_timer", "add_reminder", "add_minute_timer",
                                "start_timer", "start_alarm"})
_MAX_TEARDOWN_ALARM_CANCELS = 5
_ALARM_CANCELLED_RESULTS = frozenset({"success", "success_no_llm", "direct_reply"})
_clock_set_sent = False      # a clock-setting case was actually sent this run
_alarm_routes_run = 0        # set_alarm routes that actually ran this run
_reminder_tasks_run: list[str] = []  # reminder tasks sent this run, cleared by the teardown
_REMINDER_TASK_RE = re.compile(r"\bto\s+(.+)$", re.IGNORECASE)
# Trailing day/time words are not part of the reminder's task text.
_REMINDER_TIME_SUFFIX_RE = re.compile(
    r"\s+(?:at|on|tomorrow|tonight|next|this|monday|tuesday|wednesday|thursday|friday|saturday|sunday|morning|evening)\b.*$",
    re.IGNORECASE)


def _is_clock_setting(tc: TestCase) -> bool:
    return tc.expect_intent in _CLOCK_SET_INTENTS or any(
        a in _CLOCK_SET_INTENTS for a in (tc.allowed_intents or []))


def _reminder_task(message: str) -> str | None:
    """The task text of a reminder prompt: "remind me at 9am to call the dentist" -> "call the dentist"."""
    m = _REMINDER_TASK_RE.search(message)
    if m is None:
        return None
    task = _REMINDER_TIME_SUFFIX_RE.sub("", m.group(1)).strip()
    return task or None


def _begin_case(tc: TestCase, allow_real_calls: bool) -> None:
    """Called just before a case is sent: arms the teardown and the call guard."""
    global _clock_set_sent
    if _is_clock_setting(tc):
        _clock_set_sent = True
    if tc.expect_intent == "add_reminder":
        task = _reminder_task(tc.message)
        if task is not None:
            _reminder_tasks_run.append(task)
    set_real_call_case_allowed(allow_real_calls and places_real_call(tc))


def _count_alarm_route(actual_intent: str | None) -> None:
    global _alarm_routes_run
    if actual_intent == "set_alarm":
        _alarm_routes_run += 1


def _teardown_send(msg: str, intent: str) -> str:
    """Send a teardown utterance; capture until its ADB_TOOL_COMPLETE result line appears."""
    set_real_call_case_allowed(False)
    return capture_fresh_logcat(
        lambda: send_text(msg), timeout=WAIT_SECONDS,
        expected=f"intent={intent} result=", keep_foreground=False,
    )


def _last_result(logcat: str, intent: str) -> str | None:
    """The result= value of the last ADB_TOOL_COMPLETE line for *intent*, or None."""
    found = re.findall(rf"intent={re.escape(intent)} result=(\S+)", logcat)
    return found[-1] if found else None


def _clock_teardown() -> None:
    """Clear the timers, reminders and alarms this run set. Runs in a ``finally``, so aborted runs clean up too.

    Timers: "cancel all timers" (all=true). Reminders: there is no debug clear, so each reminder
    the run set is removed by a typed "remove <task> from my reminders" (to-do list, exact text).
    Alarms: the bare cancel removes only the NEXT alarm, so it is sent at most once per set_alarm
    route that actually ran, and stops at "No app alarms to cancel". With no alarm route run, no
    alarm cancel is sent. This can still remove an alarm that existed before the run.
    """
    print()
    print("  [teardown] clearing clock items the run set ...")
    try:
        result = _last_result(_teardown_send("cancel all timers", "cancel_timer"), "cancel_timer")
        if result is None:
            print("  [teardown] WARNING: \"cancel all timers\" returned no cancel_timer result — timers may remain")
        else:
            print(f"  [teardown]   cancel all timers -> {result}")
    except Exception as exc:
        print(f"  [teardown] WARNING: timer cancel failed: {exc}")

    for task in _reminder_tasks_run:  # one removal per recorded reminder case, in run order
        msg = f"remove {task} from my reminders"
        try:
            result = _last_result(_teardown_send(msg, "remove_from_list"), "remove_from_list")
        except Exception as exc:
            print(f"  [teardown] WARNING: reminder removal failed: {exc}")
            continue
        if result is None:
            print(f"  [teardown] WARNING: \"{msg}\" returned no remove_from_list result — reminder may remain")
        else:
            print(f"  [teardown]   {msg} -> {result}")

    if _alarm_routes_run == 0:
        print("  [teardown]   no set_alarm route ran — no alarm cancel sent")
        return
    for n in range(min(_alarm_routes_run, _MAX_TEARDOWN_ALARM_CANCELS)):
        try:
            result = _last_result(_teardown_send("cancel my alarm", "cancel_alarm"), "cancel_alarm")
        except Exception as exc:
            print(f"  [teardown] WARNING: alarm cancel failed: {exc}")
            return
        if result is None:
            print("  [teardown] WARNING: bare alarm cancel returned no cancel_alarm result — alarms may remain")
            return
        if result == "failure_no_llm":
            print(f"  [teardown]   no app alarms left after {n} cancel(s)")
            return
        if result not in _ALARM_CANCELLED_RESULTS:
            print(f"  [teardown] WARNING: unexpected cancel_alarm result {result!r} — alarms may remain")
            return
        print(f"  [teardown]   cancelled next alarm ({n + 1}/{_alarm_routes_run})")
    if _alarm_routes_run > _MAX_TEARDOWN_ALARM_CANCELS:
        print(f"  [teardown] WARNING: {_alarm_routes_run} alarms were set but only "
              f"{_MAX_TEARDOWN_ALARM_CANCELS} cancels were sent")


def _misroute_call_detected(tc: TestCase, logcat: str, allow_real_calls: bool) -> bool:
    """True if a case dialled a real call it must not. The device guard has already hung up.

    Allowed call cases (``--allow-real-calls`` plus a places_call case) are exempt.
    """
    if "NativeIntentHandler.handle: intent=make_call" not in logcat:
        return False
    if allow_real_calls and places_real_call(tc):
        return False
    print()
    print(f"  !!! MISROUTE: \"{tc.message}\" dialled a real call (make_call) — case FAILED !!!")
    return True


def _run_with_teardown(dry_run: bool, body, kwargs: dict) -> int:
    """Run *body*; always tear down clock items afterwards if any clock-setting case was sent."""
    global _clock_set_sent, _alarm_routes_run
    _clock_set_sent = False
    _alarm_routes_run = 0
    _reminder_tasks_run.clear()
    try:
        return body(dry_run=dry_run, **kwargs)
    finally:
        if not dry_run and _clock_set_sent:
            _clock_teardown()
        set_real_call_case_allowed(False)


def run_tests(dry_run: bool = False, **kwargs) -> int:
    """Run the cumulative suite; always clears clock items afterwards when any were selected."""
    return _run_with_teardown(dry_run, _run_tests_body, kwargs)


def _run_tests_body(dry_run: bool = False, post_pr: bool = False, start_phase: str | None = None,
              phases: list[str] | None = None, categories: list[str] | None = None,
              tags: list[str] | None = None, exclude_tags: list[str] | None = None,
              case_ids: list[str] | None = None, model_readiness: bool = False,
              serial: str | None = None, unlock_pin: str | None = None,
              timeout_download: float | None = None,
              timeout_engine: float | None = None,
              cumulative_reset_interval: int | None = None,
              allow_real_calls: bool = False,
              allow_long_clock: bool = False,
              allow_calendar: bool = False) -> int:

    """Execute all test cases. Returns non-zero on failures.

    Cases that would place a real call are skipped unless allow_real_calls is True.
    """

    if dry_run:
        print("=" * 80)
        print("  ADB SKILL TEST — DRY RUN (no device interaction)")
        print("=" * 80)
        print()

        # Resolve phase names for display — preserve existing --phases behaviour
        phase_names_dr = [name for name, _ in PHASES]
        selected_phase_names = _resolve_phases(phases)
        if selected_phase_names is None:
            selected_phase_names = phase_names_dr
        elif not selected_phase_names:  # [] = error
            return 1

        # Use _select_tests for composable filtering
        selected_tests = _select_tests(
            phases=PHASES,
            phase_filter=selected_phase_names,
            categories=categories,
            tags=tags,
            exclude_tags=exclude_tags,
            case_ids=case_ids,
            allow_real_calls=allow_real_calls,
            allow_long_clock=allow_long_clock,
        allow_calendar=allow_calendar,
        )

        # Print filter summary
        filter_parts: list[str] = []
        if selected_phase_names:
            filter_parts.append(f"phases={','.join(selected_phase_names)}")
        if categories:
            filter_parts.append(f"categories={','.join(categories)}")
        if tags:
            filter_parts.append(f"tags={','.join(tags)}")
        if exclude_tags:
            filter_parts.append(f"exclude_tags={','.join(exclude_tags)}")
        if case_ids:
            filter_parts.append(f"case_ids={','.join(case_ids)}")
        if filter_parts:
            print(f"  Filters: {' | '.join(filter_parts)}")
            print()

        # Print selected tests with metadata
        xfail_count = 0
        for i, (phase_idx, case_idx, tc) in enumerate(selected_tests, 1):
            phase_name = PHASES[phase_idx][0]
            xfail_marker = "~" if tc.xfail else " "
            print(f"  [{xfail_marker}{i:2d}] {phase_name:22s} [{tc.category:14s}] id:{tc.id}")
            print(f"       \"{tc.message}\"", end="")
            if tc.expect_intent:
                print(f" → {tc.expect_intent}", end="")
            if tc.xfail:
                print(f"  (xfail: {tc.xfail_reason})", end="")
            print()
            # Extra metadata on third line if non-empty
            extra: list[str] = []
            if tc.tags:
                extra.append(f"tags=[{','.join(tc.tags)}]")
            if tc.fixture:
                extra.append(f"fixture={tc.fixture}")
            effective = tc.effective_slot_replies
            if effective is not None:
                if len(effective) == 1:
                    extra.append(f"slot_reply={effective[0]!r}")
                else:
                    extra.append(f"slot_replies={effective!r}")

            if tc.confirm_reply:
                extra.append(f"confirm_reply={tc.confirm_reply!r}")
            if tc.forbidden_intents:
                extra.append(f"forbidden={tc.forbidden_intents}")
            if tc.allowed_intents:
                extra.append(f"allowed={tc.allowed_intents}")
            if tc.expect_llm_fallthrough:
                extra.append("expect_llm_fallthrough")
            if tc.expect_initial_log_contains:
                extra.append(f"init_log={tc.expect_initial_log_contains!r}")
            if tc.expect_log_contains:
                extra.append(f"log_contains={tc.expect_log_contains!r}")
            if tc.expect_reply_contains:
                extra.append(f"reply_contains={tc.expect_reply_contains!r}")
            if extra:
                print(f"       {' | '.join(extra)}")
            if tc.xfail:
                xfail_count += 1
        print()
        total_tests = len(TEST_CASES)
        not_selected = total_tests - len(selected_tests)
        if cumulative_reset_interval is not None:
            print(f"  Cumulative reset interval: {cumulative_reset_interval} tests (opt-in)")
        else:
            print("  Cumulative mode: no periodic force-stop; safe phase-boundary reset between phases")
        print(f"  Selected: {len(selected_tests)} / {total_tests}")
        print(f"  Not selected: {not_selected}")
        print(f"  Total: {len(selected_tests)} test cases"
              + (f" ({xfail_count} xfail)" if xfail_count else ""))
        print("=" * 80)
        return 0

    if not os.path.isfile(ADB):
        print(f"ERROR: ADB not found at {ADB}", file=sys.stderr)
        return 1

    # Start host-side logcat streaming (#1102) — avoids S21 buffer rotation failures.
    logcat_start()

    # ── Model readiness preflight (--model-readiness) ──────────────
    # After a fresh install the required conversation model may not yet be
    # downloaded. The preflight handles download wait, HuggingFace sign-in,
    # and engine initialisation.  Fails fast with MODEL_NOT_READY (44) so
    # the caller can distinguish setup failure from product failure.
    model_readiness_evidence = None

    if model_readiness:
        print()
        print("  ── Model readiness preflight ──")
        mr_kwargs = {}
        if serial is not None:
            mr_kwargs["serial"] = serial
        if unlock_pin is not None:
            mr_kwargs["unlock_pin"] = unlock_pin
        if timeout_download is not None:
            mr_kwargs["timeout_download"] = timeout_download
        if timeout_engine is not None:
            mr_kwargs["timeout_engine"] = timeout_engine
        evidence = preflight_model_readiness(verbose=True, **mr_kwargs)
        model_readiness_evidence = evidence
        if evidence.failure_bucket:
            # Persist failure evidence before early return
            _save_readiness_failure(evidence)
            print(f"  [preflight] ❌ ABORT: {evidence.failure_bucket}")
            print(f"  [preflight]    Model readiness failed after {evidence.readiness_wait_seconds:.0f}s")
            print(f"  [preflight]    Initial state was: {evidence.initial_state}")
            print(f"  [preflight]    Evidence: {evidence.to_dict()}")
            stop_keepalive()
            restore_run_stayon()
            run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")
            return EXIT_MODEL_NOT_READY

        print(f"  [preflight] ✅ Model ready ({evidence.readiness_wait_seconds:.0f}s)")
        print(f"  [preflight]    Initial state: {evidence.initial_state}")
        print(f"  [preflight]    Download triggered: {evidence.download_triggered}")
        print(f"  [preflight]    HF sign-in shown: {evidence.hf_signin_shown}")
        print()

    print("=" * 70)
    print("  ADB SKILL REGRESSION TEST")
    print("=" * 70)
    print()

    # Keep screen awake for the duration of the test run (restored on exit).
    # set_run_stayon(): S23U uses stayon true (any charger, incl. wireless pad); other devices use usb, which only works on USB charging;
    # background keepalive thread
    # sends KEYCODE_WAKEUP every 25 s as the primary mechanism, with max timeout as fallback.
    run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    set_run_stayon()
    run_adb("shell", "settings", "put", "system", "screen_off_timeout", "2147483647")
    start_keepalive()

    # Warm up: start from a clean launcher/app state, then send a dummy query to
    # trigger model load and wait for NativeIntentHandler to fire.
    # Cold starts (or post-OOM reloads) can take 90-120s; poll for 120s before giving up.
    print("  [init] Warming up model (this takes ~30s on first run) ...", end=" ", flush=True)
    _reset_app_process("suite preflight warmup")
    run_adb("shell", "am", "start", "-n", ACTIVITY)
    time.sleep(3)
    clear_logcat()
    run_adb("shell", "am", "start", "-n", ACTIVITY, *harness_token_extras(), "--es", "chat_input", shlex.quote("what time is it"))
    # Poll logcat until NativeIntentHandler fires (model loaded + QIR dispatched) or 120s timeout
    deadline = time.time() + 120
    warmed = False
    while time.time() < deadline:
        time.sleep(2)
        log = read_logcat()
        if "NativeIntentHandler.handle" in log:
            warmed = True
            break
    if not warmed:
        # Model may still be loading (e.g. post-OOM reload). Send a second probe and
        # wait an additional 30s before giving up entirely.
        print("no response yet — sending second warmup probe ...", end=" ", flush=True)
        clear_logcat()
        run_adb("shell", "am", "start", "-n", ACTIVITY, *harness_token_extras(), "--es", "chat_input", shlex.quote("what time is it"))
        deadline2 = time.time() + 30
        while time.time() < deadline2:
            time.sleep(2)
            log = read_logcat()
            if "NativeIntentHandler.handle" in log:
                warmed = True
                break
    print("ready" if warmed else "timeout (proceeding anyway)")
    print()

    # Pre-run cleanup: cancel Jandal clock alerts and silence any fired timers
    print("  [init] Cleaning up timers/alarms ...", end=" ", flush=True)
    if not cleanup_clock_alerts(force_stop_last=False):
        print("FAILED")
        print("  [init] ❌ Pre-run cleanup failed — aborting to avoid buzzing device.",
              file=sys.stderr)
        return EXIT_CLEANUP_FAILED
    print("done")
    time.sleep(1)

    # Insert contact alias fixture for alias resolution tests
    print("  [init] Setting up contact alias fixture ...", end=" ", flush=True)
    setup_contact_alias_fixture()
    print("done")
    # Insert family contacts for SMS/contact fixture tests
    print("  [init] Setting up family contact fixture ...", end=" ", flush=True)
    family_ok = setup_contact_family_fixture()
    print("done" if family_ok else "WARNING — contact seeding failed, fixture_missing may apply")
    print("  [init] Checking email account/contact fixture ...", end=" ", flush=True)
    email_account_ok = check_email_fixture()
    print(
        "present (heuristic only)"
        if email_account_ok
        else "WARNING — no account/contact evidence; email fixture_missing may apply"
    )
    known_missing_fixtures = _known_missing_fixtures(family_ok, email_account_ok)

    # ── Orchestrator warmup: wait for MiniLM phrase vectors to be fully built ──
    # Clear logcat first so we don't match a stale "Ready:" from a previous app run.
    clear_logcat()
    print("  [init] Warming up MiniLM classifier (up to 120s) ...", end=" ", flush=True)
    deadline = time.time() + 120
    warmed_ml = False
    while time.time() < deadline:
        time.sleep(3)
        log = read_logcat()
        if "Ready:" in log:
            warmed_ml = True
            break

    # ── Oracle preflight: confirm logcat observability is healthy ──
    # If the streaming logcat pipeline is broken (e.g. from adb logcat -c
    # on ADB-TLS), all test results would be untrustworthy false negatives.
    # This requires a clean pass before proceeding.
    if not check_oracle(timeout=30.0):
        print()
        print("  [oracle] ORACLE_UNHEALTHY — aborting test suite")
        print("  [oracle] All NO_MATCH/regex_or_qir_miss failures from earlier runs")
        print("  [oracle] are INVALID when the oracle is broken.")
        print("  [oracle] Fix the logcat pipeline and re-run.")
        print("=" * 70)
        stop_keepalive()
        restore_run_stayon()
        run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")
        return 42  # ORACLE_UNHEALTHY exit code

    # ── Streaming logcat health check ──
    # The oracle above proved fresh ``adb logcat -d`` works.  This proves
    # the persistent host-side streaming subprocess is also delivering new
    # lines, so the per-case ``logcat_wait()`` / ``read_logcat()`` path
    # will not stall after warmup.
    print("  [stream] Verifying host-side logcat stream ...", end=" ", flush=True)
    healthy = check_logcat_stream(timeout=5.0)
    print("healthy" if healthy else "STREAM_UNHEALTHY")
    if not healthy:
        print("  [stream] Persistent logcat stream did not deliver current lines.")
        print("  [stream] Aborting test suite to avoid false NO_MATCH evidence.")
        print("=" * 70)
        stop_keepalive()
        restore_run_stayon()
        run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")
        return 43  # STREAM_UNHEALTHY exit code
    print("ready" if warmed_ml else "timeout (proceeding anyway)")

    # Flush any logcat residue from the cleanup intents before starting tests.
    time.sleep(WAIT_SECONDS)
    clear_logcat()
    time.sleep(1)
    print()

    phase_names = [name for name, _ in PHASES]

    # Resolve --phases: comma-separated list of phase names or 1-based numbers.
    run_phase_filter: list[str] | None = None
    if phases is not None:
        run_phase_filter = _resolve_phases(phases)
        if not run_phase_filter:  # [] = error
            return 1
        print(f"  ── Running selected phases: {', '.join(run_phase_filter)} ──")
        print()

    # Resolve --start-phase: accept a phase name or 1-based number.
    start_phase_idx = 0  # 0 = run all phases (0-based offset into PHASES)
    if start_phase is not None:
        if start_phase.isdigit():
            n = int(start_phase)
            if not (1 <= n <= len(PHASES)):
                print(
                    f"ERROR: --start-phase {start_phase!r} out of range "
                    f"(1–{len(PHASES)}; valid names: {', '.join(phase_names)})",
                    file=sys.stderr,
                )
                return 1
            start_phase_idx = n - 1
        else:
            if start_phase not in phase_names:
                print(
                    f"ERROR: --start-phase {start_phase!r} not found. "
                    f"Valid phases: {', '.join(phase_names)}",
                    file=sys.stderr,
                )
                return 1
            start_phase_idx = phase_names.index(start_phase)
        skipped = sum(len(cases) for _, cases in PHASES[:start_phase_idx])
        print(f"  ── Resuming from phase {start_phase_idx + 1}/{len(PHASES)}"
              f" ({PHASES[start_phase_idx][0]}) — skipping first {skipped} tests ──")
        print()

    # Build the filtered test list using _select_tests for composable selectors.
    # Phase filter is already set from --phases above; --start-phase only applies
    # when --phases was not given.
    if run_phase_filter is None and start_phase is not None:
        run_phase_filter = phase_names[start_phase_idx:]

    selected_tests = _select_tests(
        phases=PHASES,
        phase_filter=run_phase_filter,
        categories=categories,
        tags=tags,
        exclude_tags=exclude_tags,
        case_ids=case_ids,
        allow_real_calls=allow_real_calls,
        allow_long_clock=allow_long_clock,
        allow_calendar=allow_calendar,
    )

    # Print filter summary if any non-phase filter is active
    filter_parts: list[str] = []
    if categories:   filter_parts.append(f"categories={','.join(categories)}")
    if tags:         filter_parts.append(f"tags={','.join(tags)}")
    if exclude_tags: filter_parts.append(f"exclude_tags={','.join(exclude_tags)}")
    if case_ids:     filter_parts.append(f"case_ids={','.join(case_ids)}")
    if filter_parts:
        print(f"  Filters: {' | '.join(filter_parts)}")
        print()

    run_ts = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H-%M-%SZ")
    suite_start = time.time()
    results: list[TestResult] = []
    case_cleanup_failed = False


    total_tests = len(selected_tests)

    # Group selected tests by phase for the phase-results loop
    for phase_idx, phase_group_iter in groupby(selected_tests, key=itemgetter(0)):
        phase_name = PHASES[phase_idx][0]
        phase_group = list(phase_group_iter)
        phase_start = time.time()
        phase_results: list[TestResult] = []
        if results:
            print(f"  [phase-reset] Preparing clean boundary before phase '{phase_name}' ...")
            _reset_app_process(f"between phases → {phase_name}")
            clear_logcat()
            time.sleep(1)

        for _phase_idx, _case_idx, tc in phase_group:
            global_index = len(results) + 1  # 1-based, runs only over selected tests
            print(f"  [{global_index:3d}/{total_tests}] \"{tc.message}\" ...", end=" ", flush=True)
            _begin_case(tc, allow_real_calls)

            first_turn_warn: str | None = None
            logcat = ""
            intent_signal = (
                f"NativeIntentHandler.handle: intent={tc.expect_intent}"
                if tc.expect_intent
                else None
            )
            final_signal = tc.expect_log_contains or intent_signal
            slot_replies = tc.effective_slot_replies
            if slot_replies is not None:
                # Slot-fill test: multi-turn flow.
                # 1. Send quick action → wait for initial NeedsSlot prompt
                # 2. For each intermediate slot reply (all but last):
                #    send reply, wait briefly for next slot to be primed
                # 3. For the final slot reply: wait for intent dispatch signal
                logcat1 = capture_fresh_logcat(
                    lambda: send_quick_action(tc.message),
                    timeout=WAIT_SECONDS,
                    expected=tc.expect_initial_log_contains,
                    keep_foreground=False,
                )
                if tc.expect_initial_log_contains is not None:
                    first_turn_ok = tc.expect_initial_log_contains in logcat1
                    if not first_turn_ok:
                        first_turn_warn = (
                            f"initial slot prompt '{tc.expect_initial_log_contains}' "
                            f"not found in first-turn logcat"
                        )
                # Send intermediate slot replies — brief wait between each
                # to let the app process the reply and prime the next slot.
                for reply in slot_replies[:-1]:
                    capture_fresh_logcat(
                        lambda r=reply: send_slot_reply(r),
                        timeout=5.0,
                        expected=None,
                        keep_foreground=False,
                    )
                # Send the final slot reply — this triggers the actual dispatch
                logcat = capture_fresh_logcat(
                    lambda: send_slot_reply(slot_replies[-1]),
                    timeout=WAIT_SECONDS,
                    expected=final_signal,
                    keep_foreground=False,
                )
            elif tc.confirm_reply is not None:
                # Confirmation test: AskConfirmation on turn 1, skill execution on turn 2.
                logcat1 = capture_fresh_logcat(
                    lambda: send_text(tc.message),
                    timeout=WAIT_SECONDS,
                    expected=tc.expect_log_contains,
                    keep_foreground=False,
                )
                if tc.expect_log_contains is not None:
                    log1_found = tc.expect_log_contains in logcat1
                    if not log1_found:
                        first_turn_warn = (
                            f"AskConfirmation not found (expected {tc.expect_log_contains!r})"
                        )
                logcat = capture_fresh_logcat(
                    lambda: send_text(tc.confirm_reply),
                    timeout=WAIT_SECONDS,
                    expected=final_signal,
                    keep_foreground=False,
                )
            elif tc.forbidden_intents:
                # False-positive test: send prompt, capture logcat with longer timeout
                # for LLM fallthrough, without waiting for a specific intent signal.
                logcat = capture_fresh_logcat(
                    lambda: send_text(tc.message),
                    timeout=max(WAIT_SECONDS * 2, 30),
                    expected=None,
                    keep_foreground=False,
                )
            else:
                logcat = capture_fresh_logcat(
                    lambda: send_text(tc.message),
                    timeout=WAIT_SECONDS,
                    expected=final_signal,
                    keep_foreground=False,
                )
            # ── Intent extraction & assertion ──
            # False-positive analysis state (populated only when forbidden_intents is set)
            allowed_intent_observed: str | None = None
            forbidden_intent_triggered = False
            forbidden_intent_observed: list[str] = []
            fallthrough_observed = False

            if tc.forbidden_intents:
                all_intents = re.findall(r"NativeIntentHandler\.handle: intent=(\S+)", logcat)
                actual_intent = all_intents[-1] if all_intents else None
                actual_params = {}
                triggered = _forbidden_triggered(tc.forbidden_intents, all_intents, logcat)
                forbidden_intent_triggered = len(triggered) > 0
                forbidden_intent_observed = triggered
                # Track allowed intent (safe native route) if present
                allowed_intent_observed = next(
                    (ai for ai in (tc.allowed_intents or []) if ai in all_intents),
                    None,
                )
                if tc.allowed_intents and allowed_intent_observed:
                    intent_passed = True
                else:
                    intent_passed = not forbidden_intent_triggered
                has_no_match = "NO_MATCH" in all_intents
                has_llm_generation = "Generation complete" in logcat
                fallthrough_observed = has_no_match or has_llm_generation
                params_ok = True
                param_failures = []
            else:
                actual_intent, actual_params = extract_intent(logcat)
                intent_passed = (actual_intent or "") == tc.expect_intent
                params_ok, param_failures = check_params(tc.expect_params, actual_params)
            misrouted = _misroute_call_detected(tc, logcat, allow_real_calls)
            if misrouted:
                intent_passed = False
            _count_alarm_route(actual_intent)

            # DirectReply verification — best-effort, warn but don't fail the test
            reply_warn: str | None = None
            if intent_passed and tc.expect_reply_contains is not None:
                reply_text = extract_reply(logcat)
                if reply_text is None:
                    reply_warn = "no DirectReply logged"
                elif not re.search(tc.expect_reply_contains, reply_text):
                    reply_warn = f"reply {reply_text!r} didn't match {tc.expect_reply_contains!r}"
            # Logcat content check (for orchestrator paths that don't fire NativeIntentHandler)
            log_check_warn: str | None = None
            if tc.expect_log_contains is not None:
                if tc.expect_log_contains not in logcat:
                    log_check_warn = f"expected log '{tc.expect_log_contains}' not found"
            # False-positive: warn if no fallthrough evidence and no safe native route
            if tc.forbidden_intents and not allowed_intent_observed and not fallthrough_observed and not forbidden_intent_triggered:
                fp_warn = "no fallthrough/LLM generation evidence"
                log_check_warn = fp_warn if log_check_warn is None else log_check_warn + "; " + fp_warn
            # Merge first-turn warning (e.g. AskConfirmation not found before confirm_reply)
            # into the final result so phase_results has exactly one entry per test.
            if first_turn_warn is not None:
                if log_check_warn is not None:
                    log_check_warn = first_turn_warn + "; " + log_check_warn
                else:
                    log_check_warn = first_turn_warn
            result = TestResult(
                index=global_index,
                message=tc.message,
                expect_intent=tc.expect_intent,
                actual_intent=actual_intent,
                expect_params=tc.expect_params,
                actual_params=actual_params,
                intent_passed=intent_passed,
                params_passed=params_ok,
                param_failures=param_failures,
                xfail=tc.xfail,
                reply_warn=reply_warn,
                log_check_warn=log_check_warn,
                first_turn_warn=first_turn_warn,
                phase=phase_name,
                case_id=tc.id,
                category=tc.category,
                tags=list(tc.tags),
                fixture=tc.fixture,
                xfail_reason=tc.xfail_reason,
                expect_log_contains=tc.expect_log_contains,
                forbidden_intents=tc.forbidden_intents,
                forbidden_intent_triggered=forbidden_intent_triggered,
                forbidden_intent_observed=forbidden_intent_observed,
                fallthrough_observed=fallthrough_observed,
                allowed_intent_observed=allowed_intent_observed,
                expect_llm_fallthrough=tc.expect_llm_fallthrough,
            )
            _mark_missing_fixture_xfail(result, known_missing_fixtures)
            result.status = "fail" if misrouted else derive_status(result)
            result.failure_bucket = derive_failure_bucket(result, known_missing_fixtures)
            phase_results.append(result)
            results.append(result)
            global_index += 1

            # Determine pass/fail display
            warnings = []
            if reply_warn: warnings.append(f"reply warn: {reply_warn}")
            if log_check_warn: warnings.append(log_check_warn)
            warn_suffix = f" [{'; '.join(warnings)}]" if warnings else ""

            status = result.status
            if status == "pass":
                print("✓" + warn_suffix)
            elif status == "xpass":
                reason = f": {result.xfail_reason}" if result.xfail_reason else ""
                print(f"✗ (unexpected pass — expected to fail{reason})")
            elif status == "xfail":
                bucket = result.failure_bucket
                bucket_suffix = f" [{bucket}]" if bucket else ""
                print(f"✗ (xfail — not yet implemented){bucket_suffix}")
            elif status == "indeterminate":
                bucket = result.failure_bucket
                bucket_suffix = f" [{bucket}]" if bucket else ""
                print(f"? (indeterminate — no fallthrough evidence)" + bucket_suffix)
            elif not result.intent_passed:
                bucket = result.failure_bucket
                bucket_suffix = f" [{bucket}]" if bucket else ""
                print(f"✗ (got {result.actual_intent or 'NO_MATCH'})" + warn_suffix + bucket_suffix)
            else:
                bucket = result.failure_bucket
                bucket_suffix = f" [{bucket}]" if bucket else ""
                print(f"✗ (params: {'; '.join(result.param_failures)})" + bucket_suffix)

            # Post-case timer/alarm cleanup: if this case created a timer or alarm
            # intent (allowed safe route, forbidden trigger, or direct intent match),
            # immediately cancel/stop the alert so it does not fire later or leave
            # the device buzzing.
            _timer_alarm_intents = {"set_timer", "set_alarm", "cancel_timer", "cancel_alarm",
                                    "dismiss_alarm", "snooze_alarm", "add_minute_timer",
                                    "start_timer", "start_alarm", "stop_timer", "stop_alarm"}
            _needs_cleanup = (
                (result.actual_intent or "") in _timer_alarm_intents
                or (tc.allowed_intents and any(
                    a in _timer_alarm_intents for a in tc.allowed_intents))
                or (tc.forbidden_intents and any(
                    f in _timer_alarm_intents for f in tc.forbidden_intents))
            )
            if _needs_cleanup:
                print("  [cleanup] timer/alarm route — cleaning up alerts ...", end=" ", flush=True)
                if not cleanup_clock_alerts(force_stop_last=True):
                    print("FAILED — continuing but will report cleanup failure")
                    print("  [cleanup]   Force-stopped Jandal intentionally for test safety after timer/alarm route.")
                    case_cleanup_failed = True
                else:
                    print("done")
                time.sleep(1)

            # Periodic app restart to prevent long-session routing degradation (#1293).
            # When --cumulative-reset-interval N is passed, force-stop the app
            # every N tests to clear accumulated GPU/cache state.
            # Default (cumulative_reset_interval=None): true cumulative mode —
            # no periodic reset; suitable for reproducing #1293.
            # See also: run_isolated_phases() for per-phase isolated mode.
            if cumulative_reset_interval is not None and global_index > 0 and global_index % cumulative_reset_interval == 0:
                print()
                print(f"  [reset#{global_index}] Periodic force-stop after {global_index} tests (interval={cumulative_reset_interval}) — clearing state")
                run_adb("shell", "am", "force-stop", PACKAGE)
                time.sleep(2)
                print(f"  [reset#{global_index}] App force-stopped, next test will relaunch")
                print()
        phase_elapsed = time.time() - phase_start
        n_xfail = sum(1 for r in phase_results if r.status == "xfail")
        n_xpass = sum(1 for r in phase_results if r.status == "xpass")
        n_fail  = sum(1 for r in phase_results if r.status == "fail")
        n_indet = sum(1 for r in phase_results if r.status == "indeterminate")
        n_pass  = len(phase_results) - n_fail - n_xfail - n_xpass - n_indet
        xpass_suffix = f"  {n_xpass} xpass" if n_xpass else ""
        indet_suffix = f"  {n_indet} indeterminate" if n_indet else ""
        print(
            f"  \u2192 {phase_name}: {n_pass} pass  {n_fail} fail  {n_xfail} xfail{xpass_suffix}{indet_suffix}"
            f"  ({phase_elapsed:.1f}s)"
        )

        # OOM / model-reset sanity check (#554): warn if every test returned the same intent
        actual_intents = [r.actual_intent for r in phase_results if r.actual_intent]
        if len(actual_intents) > 1 and len(set(actual_intents)) == 1:
            print(
                f"  ⚠ WARNING: all {len(actual_intents)} tests in {phase_name}"
                f" returned '{actual_intents[0]}' — possible OOM/model reset"
            )

        # Incremental report save so results are never lost on abort
        save_report(
            results,
            suite="skills",
            elapsed=time.time() - suite_start,
            partial=True,
            run_ts=run_ts,
        )
        print()

    # Summary table
    print()
    print("-" * 70)
    print(f"  {'#':>3}  {'RESULT':>6}  {'EXPECTED':<24}  {'ACTUAL':<24}")
    print("-" * 70)

    failures = 0
    xfails = 0
    xpasses = 0
    indeterminates = 0
    for r in results:
        status = r.status
        if status == "pass":
            icon = "  ✓"
        elif status == "indeterminate":
            icon = "  ?"
        else:
            icon = "  ✗"
        actual_str = r.actual_intent or "NO_MATCH"
        if status == "xfail":
            suffix = " (xfail)"
            detail = actual_str
            xfails += 1
        elif status == "xpass":
            suffix = " (xpass)"
            detail = actual_str
        elif status == "indeterminate":
            suffix = " (indeterminate)"
            detail = actual_str
            indeterminates += 1
        elif status == "fail":
            suffix = ""
            if not r.intent_passed:
                detail = actual_str
            elif not r.params_passed:
                detail = f"{actual_str} [param fail]"
            else:
                detail = actual_str
            failures += 1
        else:  # pass
            suffix = ""
            detail = actual_str
        _expect_str = r.expect_intent or "N/A"
        print(f"  {r.index:3d}  {icon:>6}  {_expect_str:<24}  {detail:<24}  \"{r.message}\"{suffix}")

    print("-" * 70)
    total = len(results)
    n_pass = total - failures - xfails - xpasses - indeterminates
    summary_parts = [f"PASSED: {n_pass}/{total}"]
    if xfails: summary_parts.append(f"XFAIL: {xfails}/{total}")
    if xpasses: summary_parts.append(f"XPASS: {xpasses}/{total}")
    if indeterminates: summary_parts.append(f"INDETERMINATE: {indeterminates}/{total}")
    if failures: summary_parts.append(f"FAILED: {failures}/{total}")
    print(f"  {'  '.join(summary_parts)}")
    print("=" * 70)
    print("=" * 70)

    analyse_results(results)
    check_oom_sanity(results)
    report_path = save_report(
        results,
        suite="skills",
        elapsed=time.time() - suite_start,
        partial=False,
        run_ts=run_ts,
        model_readiness_evidence=model_readiness_evidence.to_dict() if model_readiness_evidence else None,
    )
    print(f"  Report saved → {report_path}")
    print()

    if post_pr:
        post_pr_comment(results, time.time() - suite_start, report_path)

    # Post-run cleanup: cancel any timers/alarms set during testing
    print()
    print("  [cleanup] Cancelling timers/alarms ...", end=" ", flush=True)
    cleanup_ok = cleanup_clock_alerts(force_stop_last=True)
    print("done" if cleanup_ok else "FAILED — device may still be buzzing!")
    print("  [cleanup] Removing contact alias fixture ...", end=" ", flush=True)
    teardown_contact_alias_fixture()
    print("done")
    print("  [cleanup] Removing family contact fixture ...", end=" ", flush=True)
    teardown_contact_family_fixture()
    print("done")
    print("  [cleanup] Restoring screen-timeout behaviour ...", end=" ", flush=True)
    stop_keepalive()
    restore_run_stayon()
    run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")  # restore 60s
    print("done")

    xpass_is_failure = os.environ.get("XPASS_IS_FAILURE", "").strip() in ("1", "true", "yes")
    if not cleanup_ok:
        print()
        print("  [cleanup] ❌ CLEANUP FAILED — device may still have active alerts!")
        print("  [cleanup]    Run manually if buzzing persists:")
        print(f"  [cleanup]      adb shell am force-stop {PACKAGE}")
        return EXIT_CLEANUP_FAILED
    if case_cleanup_failed:
        print()
        print("  [cleanup] ❌ POST-CASE CLEANUP FAILED — timer/alarm alert may not have been stopped")
        print("  [cleanup]    Force-stop of Jandal failed. Returning EXIT_CLEANUP_FAILED.")
        return EXIT_CLEANUP_FAILED
    effective_exit = 1 if (
        failures > 0
        or indeterminates > 0
        or (xpass_is_failure and xpasses > 0)
    ) else 0
    return effective_exit




def run_profile_tests(dry_run: bool = False) -> int:
    """Execute all profile extraction test cases. Returns non-zero on failures."""
    if dry_run:
        print("=" * 70)
        print("  PROFILE EXTRACTION TEST — DRY RUN (no device interaction)")
        print("=" * 70)
        print()
        for i, tc in enumerate(PROFILE_TEST_CASES, 1):
            print(f"  [{i}] {tc.name}")
            print(f"       profile: {tc.profile_text[:60].replace(chr(10), ' ')}...")
            print(f"       expect_name={tc.expect_name}, "
                  f"role_contains={tc.expect_role_contains}, "
                  f"location_contains={tc.expect_location_contains}")
        print()
        print(f"  Total: {len(PROFILE_TEST_CASES)} profile test cases")
        print("=" * 70)
        return 0

    if not os.path.isfile(ADB):
        print(f"ERROR: ADB not found at {ADB}", file=sys.stderr)
        return 2

    logcat_start()

    print("=" * 70)
    print("  PROFILE EXTRACTION TEST")
    print("=" * 70)
    print()

    # Warm up: reset to a clean launcher/app state, then send a chat message and
    # wait for the inference engine to load.
    print("  Resetting app state ...", end=" ", flush=True)
    _reset_app_process("profile preflight")
    clear_logcat()
    print("done")
    print("  Warming up engine ...", end=" ", flush=True)
    send_text("hello")
    warm_start = time.time()
    warmed = False
    while time.time() - warm_start < 60:
        time.sleep(2)
        log = read_logcat_all()
        if "Generation complete" in log:
            warmed = True
            break
    print("ready" if warmed else "timeout (proceeding anyway)")
    print()

    results: list[TestResult] = []

    for i, tc in enumerate(PROFILE_TEST_CASES, 1):
        print(f"  [{i}/{len(PROFILE_TEST_CASES)}] {tc.name} ...", end=" ", flush=True)
        clear_logcat()
        send_profile(tc.profile_text)
        time.sleep(PROFILE_WAIT_SECONDS)
        logcat = read_logcat_all()
        harness_error: str | None = None
        try:
            extracted = extract_profile_result(logcat)
        except Exception as exc:
            harness_error = f"profile extraction parse error: {exc}"
            extracted = {
                "method": "HARNESS_ERROR",
                "name": None,
                "role": None,
                "location": None,
            }

        passed = harness_error is None
        if tc.expect_name and extracted["name"] != tc.expect_name:
            passed = False
        if tc.expect_role_contains and (
            not extracted["role"] or tc.expect_role_contains.lower() not in extracted["role"].lower()
        ):
            passed = False
        if tc.expect_location_contains and (
            not extracted["location"]
            or tc.expect_location_contains.lower() not in extracted["location"].lower()
        ):
            passed = False

        result = TestResult(
            index=i,
            message=tc.name,
            expect_intent=tc.name,
            actual_intent=extracted["method"],
            expect_params=None,
            actual_params={k: v for k, v in extracted.items() if v is not None},
            intent_passed=passed,
            params_passed=True,
            param_failures=[],
            xfail=False,
            reply_warn=None,
            log_check_warn=harness_error,
        )
        result.status = derive_status(result)
        result.failure_bucket = derive_failure_bucket(result)
        results.append(result)
        method_tag = f"[{extracted['method'] or 'NO_LOG'}]"
        if harness_error is not None:
            print("✗", method_tag, f"[{harness_error}]")
        else:
            print("✓" if passed else "✗", method_tag)

    # Summary
    print()
    print("-" * 70)
    failures = 0
    for r in results:
        icon = "  ✓" if r.intent_passed else "  ✗"
        print(f"  {icon}  {r.message}")
        print(f"       method={r.actual_intent}, "
              f"name={r.actual_params.get('name')!r}, "
              f"role={r.actual_params.get('role')!r}, "
              f"location={r.actual_params.get('location')!r}")
        if not r.intent_passed:
            failures += 1

    print("-" * 70)
    total = len(results)
    passed_count = total - failures
    print(f"  PASSED: {passed_count}/{total}  FAILED: {failures}/{total}")
    print("=" * 70)

    analyse_results(results)
    report_path = save_report(results, suite="profile")
    print(f"  Report saved → {report_path}")
    print()

    return 1 if failures > 0 else 0


def _fmt_elapsed(seconds: float) -> str:
    m, s = int(seconds) // 60, int(seconds) % 60
    return f"{m}m {s:02d}s" if m else f"{s}s"




# ═══════════════════════════════════════════════════════════════════════
# Phase-isolated runner
# ═══════════════════════════════════════════════════════════════════════

_ORACLE_UNHEALTHY = 42
_STREAM_UNHEALTHY = 43


def _isolated_warmup(serial: str | None = None, model_readiness: bool = False,
                      unlock_pin: str | None = None,
                      timeout_download: float | None = None,
                      timeout_engine: float | None = None) -> int:
    """Run the full warmup/preflight sequence for an isolated phase.

    Returns 0 on success, or one of the exit codes (_ORACLE_UNHEALTHY,
    _STREAM_UNHEALTHY, EXIT_MODEL_NOT_READY, EXIT_CLEANUP_FAILED).
    """
    # Model readiness preflight (optional, for fresh-install scenarios)
    if model_readiness:
        print()
        print("  ── Model readiness preflight ──")
        mr_kwargs = {}
        if serial is not None:
            mr_kwargs["serial"] = serial
        if unlock_pin is not None:
            mr_kwargs["unlock_pin"] = unlock_pin
        if timeout_download is not None:
            mr_kwargs["timeout_download"] = timeout_download
        if timeout_engine is not None:
            mr_kwargs["timeout_engine"] = timeout_engine
        evidence = preflight_model_readiness(verbose=True, **mr_kwargs)
        if evidence.failure_bucket:
            _save_readiness_failure(evidence)
            print(f"  [preflight] ❌ ABORT: {evidence.failure_bucket}")
            return EXIT_MODEL_NOT_READY
        print(f"  [preflight] ✅ Model ready ({evidence.readiness_wait_seconds:.0f}s)")
        print()

    # Keep screen awake
    run_adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    set_run_stayon()
    run_adb("shell", "settings", "put", "system", "screen_off_timeout", "2147483647")
    start_keepalive()

    # Warm up model from a clean launcher/app state.
    print("  [init] Warming up model (this takes ~30s on first run) ...", end=" ", flush=True)
    _reset_app_process("isolated phase warmup")
    run_adb("shell", "am", "start", "-n", ACTIVITY)
    time.sleep(3)
    clear_logcat()
    run_adb("shell", "am", "start", "-n", ACTIVITY, *harness_token_extras(), "--es", "chat_input", shlex.quote("what time is it"))
    deadline = time.time() + 120
    warmed = False
    while time.time() < deadline:
        time.sleep(2)
        log = read_logcat()
        if "NativeIntentHandler.handle" in log:
            warmed = True
            break
    if not warmed:
        print("no response yet — sending second warmup probe ...", end=" ", flush=True)
        clear_logcat()
        run_adb("shell", "am", "start", "-n", ACTIVITY, *harness_token_extras(), "--es", "chat_input", shlex.quote("what time is it"))
        deadline2 = time.time() + 30
        while time.time() < deadline2:
            time.sleep(2)
            log = read_logcat()
            if "NativeIntentHandler.handle" in log:
                warmed = True
                break
    print("ready" if warmed else "timeout (proceeding anyway)")
    print()

    # Pre-run clock cleanup
    print("  [init] Cleaning up timers/alarms ...", end=" ", flush=True)
    if not cleanup_clock_alerts(force_stop_last=False):
        print("FAILED")
        print("  [init] ❌ Pre-run cleanup failed — aborting.", file=sys.stderr)
        return EXIT_CLEANUP_FAILED
    print("done")
    time.sleep(1)

    # Contact alias fixture
    print("  [init] Setting up contact alias fixture ...", end=" ", flush=True)
    setup_contact_alias_fixture()
    print("done")
    print("  [init] Setting up family contact fixture ...", end=" ", flush=True)
    family_ok = setup_contact_family_fixture()
    print("done" if family_ok else "WARNING — contact seeding failed, fixture_missing may apply")
    print("  [init] Checking email account/contact fixture ...", end=" ", flush=True)
    email_account_ok = check_email_fixture()
    print(
        "present (heuristic only)"
        if email_account_ok
        else "WARNING — no account/contact evidence; email fixture_missing may apply"
    )
    global _isolated_known_missing
    _isolated_known_missing = _known_missing_fixtures(family_ok, email_account_ok)

    # Warm up MiniLM classifier
    clear_logcat()
    print("  [init] Warming up MiniLM classifier (up to 120s) ...", end=" ", flush=True)
    deadline = time.time() + 120
    warmed_ml = False
    while time.time() < deadline:
        time.sleep(3)
        log = read_logcat()
        if "Ready:" in log:
            warmed_ml = True
            break

    # Streaming logcat health check — run BEFORE oracle to detect
    # dead-logcat conditions that would produce false ORACLE_UNHEALTHY.
    print("  [stream] Verifying host-side logcat stream ...", end=" ", flush=True)
    healthy = check_logcat_stream(timeout=5.0)
    if healthy:
        print("healthy")
    else:
        print("FAILED")
        print("  [stream] Attempting logcat restart ...", end=" ", flush=True)
        recovered = logcat_restart()
        if recovered:
            print("recovered")
            print("  [stream] Re-verifying after restart ...", end=" ", flush=True)
            healthy = check_logcat_stream(timeout=5.0)
            if healthy:
                print("healthy")
            else:
                print("FAILED — aborting")
                stop_keepalive()
                restore_run_stayon()
                run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")
                return _STREAM_UNHEALTHY
        else:
            print("FAILED — aborting")
            stop_keepalive()
            restore_run_stayon()
            run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")
            return _STREAM_UNHEALTHY

    # Oracle preflight — logcat stream is confirmed healthy, so a failure here
    # is a real app/inference issue, not a logcat-stream contamination.
    if not check_oracle(timeout=30.0):
        print()
        print("  [oracle] ORACLE_UNHEALTHY — aborting (logcat stream was healthy)")
        stop_keepalive()
        restore_run_stayon()
        run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")
        return _ORACLE_UNHEALTHY

    print("ready" if warmed_ml else "timeout (proceeding anyway)")

    # Flush logcat residue before tests
    time.sleep(WAIT_SECONDS)
    clear_logcat()
    time.sleep(1)
    print()

    return 0  # success


def _isolated_teardown() -> None:
    """Restore device settings and stop keepalive after an isolated phase."""
    stop_keepalive()
    restore_run_stayon()
    run_adb("shell", "settings", "put", "system", "screen_off_timeout", "60000")


def _execute_isolated_test(tc: TestCase, phase_name: str, index: int,
                           total_tests: int, allow_real_calls: bool = False) -> tuple[TestResult, bool]:
    """Execute a single test case and return (TestResult, case_cleanup_failed).

    This is a self-contained version of the per-case execution loop from
    ``run_tests()``, extracted for use in the phase-isolated runner.
    """
    print(f"  [{index:3d}/{total_tests}] \"{tc.message}\" ...", end=" ", flush=True)
    _begin_case(tc, allow_real_calls)

    case_cleanup_failed = False
    first_turn_warn: str | None = None
    logcat = ""
    intent_signal = (
        f"NativeIntentHandler.handle: intent={tc.expect_intent}"
        if tc.expect_intent else None
    )
    final_signal = tc.expect_log_contains or intent_signal
    slot_replies = tc.effective_slot_replies

    if slot_replies is not None:
        # Slot-fill test
        logcat1 = capture_fresh_logcat(
            lambda: send_quick_action(tc.message),
            timeout=WAIT_SECONDS,
            expected=tc.expect_initial_log_contains,
            keep_foreground=False,
        )
        if tc.expect_initial_log_contains is not None:
            first_turn_ok = tc.expect_initial_log_contains in logcat1
            if not first_turn_ok:
                first_turn_warn = (
                    f"initial slot prompt '{tc.expect_initial_log_contains}' "
                    f"not found in first-turn logcat"
                )
        for reply in slot_replies[:-1]:
            capture_fresh_logcat(
                lambda r=reply: send_slot_reply(r),
                timeout=5.0, expected=None, keep_foreground=False,
            )
        logcat = capture_fresh_logcat(
            lambda: send_slot_reply(slot_replies[-1]),
            timeout=WAIT_SECONDS,
            expected=final_signal,
            keep_foreground=False,
        )
    elif tc.confirm_reply is not None:
        # Confirmation test
        logcat1 = capture_fresh_logcat(
            lambda: send_text(tc.message),
            timeout=WAIT_SECONDS,
            expected=tc.expect_log_contains,
            keep_foreground=False,
        )
        if tc.expect_log_contains is not None:
            log1_found = tc.expect_log_contains in logcat1
            if not log1_found:
                first_turn_warn = (
                    f"AskConfirmation not found (expected {tc.expect_log_contains!r})"
                )
        logcat = capture_fresh_logcat(
            lambda: send_text(tc.confirm_reply),
            timeout=WAIT_SECONDS, expected=final_signal, keep_foreground=False,
        )
    elif tc.forbidden_intents:
        logcat = capture_fresh_logcat(
            lambda: send_text(tc.message),
            timeout=max(WAIT_SECONDS * 2, 30),
            expected=None, keep_foreground=False,
        )
    else:
        logcat = capture_fresh_logcat(
            lambda: send_text(tc.message),
            timeout=WAIT_SECONDS, expected=final_signal, keep_foreground=False,
        )

    # Intent extraction and assertion
    allowed_intent_observed: str | None = None
    forbidden_intent_triggered = False
    forbidden_intent_observed: list[str] = []
    fallthrough_observed = False

    if tc.forbidden_intents:
        all_intents = re.findall(r"NativeIntentHandler\.handle: intent=(\S+)", logcat)
        actual_intent = all_intents[-1] if all_intents else None
        actual_params = {}
        triggered = _forbidden_triggered(tc.forbidden_intents, all_intents, logcat)
        forbidden_intent_triggered = len(triggered) > 0
        forbidden_intent_observed = triggered
        allowed_intent_observed = next(
            (ai for ai in (tc.allowed_intents or []) if ai in all_intents), None,
        )
        if tc.allowed_intents and allowed_intent_observed:
            intent_passed = True
        else:
            intent_passed = not forbidden_intent_triggered
        has_no_match = "NO_MATCH" in all_intents
        has_llm_generation = "Generation complete" in logcat
        fallthrough_observed = has_no_match or has_llm_generation
        params_ok = True
        param_failures = []
    else:
        actual_intent, actual_params = extract_intent(logcat)
        intent_passed = (actual_intent or "") == tc.expect_intent
        params_ok, param_failures = check_params(tc.expect_params, actual_params)
    misrouted = _misroute_call_detected(tc, logcat, allow_real_calls)
    if misrouted:
        intent_passed = False
    _count_alarm_route(actual_intent)

    # Reply verification
    reply_warn: str | None = None
    if intent_passed and tc.expect_reply_contains is not None:
        reply_text = extract_reply(logcat)
        if reply_text is None:
            reply_warn = "no DirectReply logged"
        elif not re.search(tc.expect_reply_contains, reply_text):
            reply_warn = f"reply {reply_text!r} didn't match {tc.expect_reply_contains!r}"

    # Logcat content check
    log_check_warn: str | None = None
    if tc.expect_log_contains is not None:
        if tc.expect_log_contains not in logcat:
            log_check_warn = f"expected log '{tc.expect_log_contains}' not found"
    if tc.forbidden_intents and not allowed_intent_observed and not fallthrough_observed and not forbidden_intent_triggered:
        fp_warn = "no fallthrough/LLM generation evidence"
        log_check_warn = fp_warn if log_check_warn is None else log_check_warn + "; " + fp_warn
    if first_turn_warn is not None:
        if log_check_warn is not None:
            log_check_warn = first_turn_warn + "; " + log_check_warn
        else:
            log_check_warn = first_turn_warn

    result = TestResult(
        index=index,
        message=tc.message,
        expect_intent=tc.expect_intent,
        actual_intent=actual_intent,
        expect_params=tc.expect_params,
        actual_params=actual_params,
        intent_passed=intent_passed,
        params_passed=params_ok,
        param_failures=param_failures,
        xfail=tc.xfail,
        reply_warn=reply_warn,
        log_check_warn=log_check_warn,
        first_turn_warn=first_turn_warn,
        phase=phase_name,
        case_id=tc.id,
        category=tc.category,
        tags=list(tc.tags),
        fixture=tc.fixture,
        xfail_reason=tc.xfail_reason,
        expect_log_contains=tc.expect_log_contains,
        forbidden_intents=tc.forbidden_intents,
        forbidden_intent_triggered=forbidden_intent_triggered,
        forbidden_intent_observed=forbidden_intent_observed,
        fallthrough_observed=fallthrough_observed,
        allowed_intent_observed=allowed_intent_observed,
        expect_llm_fallthrough=tc.expect_llm_fallthrough,
    )
    _mark_missing_fixture_xfail(result, _isolated_known_missing)
    result.status = "fail" if misrouted else derive_status(result)
    result.failure_bucket = derive_failure_bucket(result, _isolated_known_missing)

    # Display result
    warnings = []
    if reply_warn: warnings.append(f"reply warn: {reply_warn}")
    if log_check_warn: warnings.append(log_check_warn)
    warn_suffix = f" [{'; '.join(warnings)}]" if warnings else ""

    status = result.status
    if status == "pass":
        print("✓" + warn_suffix)
    elif status == "xpass":
        reason = f": {result.xfail_reason}" if result.xfail_reason else ""
        print(f"✗ (unexpected pass — expected to fail{reason})")
    elif status == "xfail":
        bucket = result.failure_bucket
        bucket_suffix = f" [{bucket}]" if bucket else ""
        print(f"✗ (xfail — not yet implemented){bucket_suffix}")
    elif status == "indeterminate":
        bucket = result.failure_bucket
        bucket_suffix = f" [{bucket}]" if bucket else ""
        print(f"? (indeterminate — no fallthrough evidence)" + bucket_suffix)
    elif not result.intent_passed:
        bucket = result.failure_bucket
        bucket_suffix = f" [{bucket}]" if bucket else ""
        print(f"✗ (got {result.actual_intent or 'NO_MATCH'})" + warn_suffix + bucket_suffix)
    else:
        bucket = result.failure_bucket
        bucket_suffix = f" [{bucket}]" if bucket else ""
        print(f"✗ (params: {'; '.join(result.param_failures)})" + bucket_suffix)

    # Post-case timer/alarm cleanup
    _timer_alarm_intents = {"set_timer", "set_alarm", "cancel_timer", "cancel_alarm",
                            "dismiss_alarm", "snooze_alarm", "add_minute_timer",
                            "start_timer", "start_alarm", "stop_timer", "stop_alarm"}
    _needs_cleanup = (
        (result.actual_intent or "") in _timer_alarm_intents
        or (tc.allowed_intents and any(a in _timer_alarm_intents for a in tc.allowed_intents))
        or (tc.forbidden_intents and any(f in _timer_alarm_intents for f in tc.forbidden_intents))
    )
    if _needs_cleanup:
        print("  [cleanup] timer/alarm route — cleaning up alerts ...", end=" ", flush=True)
        if not cleanup_clock_alerts(force_stop_last=True):
            print("FAILED — continuing but will report cleanup failure")
            case_cleanup_failed = True
        else:
            print("done")
        time.sleep(1)

    return result, case_cleanup_failed


def run_isolated_phases(dry_run: bool = False, **kwargs) -> int:
    """Run the phase-isolated suite; always clears clock items afterwards when any were selected."""
    return _run_with_teardown(dry_run, _run_isolated_body, kwargs)


def _run_isolated_body(dry_run: bool = False,
                         phases: list[str] | None = None,
                         categories: list[str] | None = None,
                         tags: list[str] | None = None,
                         exclude_tags: list[str] | None = None,
                         case_ids: list[str] | None = None,
                         model_readiness: bool = False,
                         serial: str | None = None,
                         unlock_pin: str | None = None,
                         timeout_download: float | None = None,
                         timeout_engine: float | None = None,
                         allow_real_calls: bool = False,
                         allow_long_clock: bool = False,
                         allow_calendar: bool = False) -> int:
    """Run each selected phase as an isolated unit with app restart between phases.

    Each phase gets its own warmup, test execution, and cleanup cycle.
    The app is force-stopped between phases to reset model/session/routing state.
    Downloaded models and HF auth are preserved (no re-download).

    Returns non-zero if any phase failed.
    """

    # ── Phase selection (uses shared _resolve_phases) ──
    selected_phase_names: list[str] | None = None
    if phases is not None:
        selected_phase_names = _resolve_phases(phases)
        if not selected_phase_names:  # [] = error
            return 1

    selected_tests = _select_tests(
        phases=PHASES,
        phase_filter=selected_phase_names,
        categories=categories,
        tags=tags,
        exclude_tags=exclude_tags,
        case_ids=case_ids,
        allow_real_calls=allow_real_calls,
        allow_long_clock=allow_long_clock,
        allow_calendar=allow_calendar,
    )

    if not selected_tests:
        print("No tests selected.")
        return 1

    # Group tests by phase
    phase_groups: dict[str, list[tuple[int, int, TestCase]]] = {}
    for phase_idx, case_idx, tc in selected_tests:
        pname = PHASES[phase_idx][0]
        phase_groups.setdefault(pname, []).append((phase_idx, case_idx, tc))

    if not dry_run and not os.path.isfile(ADB):
        print(f"ERROR: ADB not found at {ADB}", file=sys.stderr)
        return 1

    run_ts = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H-%M-%SZ")
    suite_start = time.time()
    all_results: list[TestResult] = []
    phase_summaries: list[dict] = []
    overall_exit = 0

    # Pre-run: start host-side logcat streaming
    if not dry_run:
        logcat_start()

    phase_names = [name for name, _ in PHASES]

    phase_order = [p for p in phase_names if p in phase_groups]
    total_phases = len(phase_order)

    for phase_idx, phase_name in enumerate(phase_order, 1):
        p_tests = phase_groups[phase_name]
        print(f"\n{'='*70}")
        print(f"  PHASE {phase_idx}/{total_phases}: {phase_name} "
              f"({len(p_tests)} tests, isolated mode)")
        print(f"{'='*70}")

        if dry_run:
            print(f"  [dry-run] Would run {len(p_tests)} tests in phase '{phase_name}'")
            continue

        # ── Reset: force-stop app and clear logcat ──
        print(f"\n  [isolated] Resetting app state for phase '{phase_name}' ...",
              end=" ", flush=True)
        run_adb("shell", "am", "force-stop", PACKAGE)
        time.sleep(2)
        clear_logcat()
        time.sleep(1)
        print("done")
        print()

        # ── Warmup ──
        warmup_rc = _isolated_warmup(
            serial=serial, model_readiness=model_readiness,
            unlock_pin=unlock_pin,
            timeout_download=timeout_download,
            timeout_engine=timeout_engine,
        )
        if warmup_rc != 0:
            print(f"\n  [isolated] ❌ Warmup failed for phase '{phase_name}' "
                  f"(exit {warmup_rc}) — skipping phase")
            _isolated_teardown()
            overall_exit = warmup_rc
            continue

        # ── Execute phase tests ──
        phase_results: list[TestResult] = []
        phase_case_cleanup_failed = False
        phase_start = time.time()
        total_in_phase = len(p_tests)

        for i, (_phase_idx, _case_idx, tc) in enumerate(p_tests, 1):
            result, ccf = _execute_isolated_test(tc, phase_name, i, total_in_phase,
                                                 allow_real_calls=allow_real_calls)
            phase_results.append(result)
            all_results.append(result)
            if ccf:
                phase_case_cleanup_failed = True

        # ── Phase summary line ──
        phase_elapsed = time.time() - phase_start
        n_xfail = sum(1 for r in phase_results if r.status == "xfail")
        n_xpass = sum(1 for r in phase_results if r.status == "xpass")
        n_fail  = sum(1 for r in phase_results if r.status == "fail")
        n_indet = sum(1 for r in phase_results if r.status == "indeterminate")
        n_pass  = len(phase_results) - n_fail - n_xfail - n_xpass - n_indet
        xpass_suffix = f"  {n_xpass} xpass" if n_xpass else ""
        indet_suffix = f"  {n_indet} indeterminate" if n_indet else ""
        print()
        print(f"  → {phase_name}: {n_pass} pass  {n_fail} fail  {n_xfail} xfail"
              f"{xpass_suffix}{indet_suffix}  ({phase_elapsed:.1f}s)")

        # OOM sanity check (#554): warn only when expected intents VARY but actual
        # is stuck on one value — uniform phases (e.g. all get_weather) are valid.
        actual_intents = [r.actual_intent for r in phase_results if r.actual_intent]
        if len(actual_intents) > 1 and len(set(actual_intents)) == 1:
            expected_in_phase = {r.expect_intent for r in phase_results if r.expect_intent}
            if len(expected_in_phase) > 1:
                print(f"  ⚠ WARNING: all {len(actual_intents)} tests in {phase_name}"
                      f" returned '{actual_intents[0]}' — possible OOM/model reset")

        # ── Save per-phase report ──
        from adb_harness.reporting import save_isolated_phase_report
        phase_report_path = save_isolated_phase_report(
            phase_name, phase_results,
            elapsed=phase_elapsed,
            run_ts=run_ts,
        )
        print(f"  Phase report → {phase_report_path}")

        # Track phase summary
        phase_summaries.append({
            "phase": phase_name,
            "total": len(phase_results),
            "pass": n_pass,
            "fail": n_fail,
            "xfail": n_xfail,
            "xpass": n_xpass,
            "indeterminate": n_indet,
            "elapsed_seconds": round(phase_elapsed, 1),
            "cleanup_failed": phase_case_cleanup_failed,
        })

        # ── Post-phase cleanup ──
        print(f"\n  [isolated] Post-phase cleanup for '{phase_name}' ...")
        cleanup_ok = cleanup_clock_alerts(force_stop_last=True)
        print(f"  [isolated] Clock alerts: {'ok' if cleanup_ok else 'FAILED'}")
        teardown_contact_alias_fixture()
        print(f"  [isolated] Contact fixture: removed")
        teardown_contact_family_fixture()
        print(f"  [isolated] Family contact fixture: removed")
        _isolated_teardown()
        print()

        # If cleanup failed, keep going but mark overall
        if not cleanup_ok or phase_case_cleanup_failed:
            overall_exit = EXIT_CLEANUP_FAILED

    # ── Combined summary across all phases ──
    if not dry_run:
        print("=" * 70)
        print("  PHASE-ISOLATED RUN — COMBINED SUMMARY")
        print("=" * 70)
        print()
        print(f"  {'Phase':<20} {'Tests':>6} {'Pass':>6} {'Fail':>6} "
              f"{'XFail':>6} {'XP':>5} {'Indet':>6} {'Time':>8}")
        print(f"  {'-'*20} {'-'*6} {'-'*6} {'-'*6} {'-'*6} {'-'*5} {'-'*6} {'-'*8}")

        total_t = total_f = total_xf = total_xp = total_i = 0
        for ps in phase_summaries:
            print(f"  {ps['phase']:<20} {ps['total']:>6} {ps['pass']:>6} "
                  f"{ps['fail']:>6} {ps['xfail']:>6} {ps['xpass']:>5} "
                  f"{ps['indeterminate']:>6} {ps['elapsed_seconds']:>7.1f}s")
            total_t += ps['total']
            total_f += ps['fail']
            total_xf += ps['xfail']
            total_xp += ps['xpass']
            total_i += ps['indeterminate']
        total_p = total_t - total_f - total_xf - total_xp - total_i
        print(f"  {'-'*20} {'-'*6} {'-'*6} {'-'*6} {'-'*6} {'-'*5} {'-'*6} {'-'*8}")
        print(f"  {'TOTAL':<20} {total_t:>6} {total_p:>6} {total_f:>6} "
              f"{total_xf:>6} {total_xp:>5} {total_i:>6}")
        print()

        # Save combined report
        from adb_harness.reporting import save_isolated_summary_report
        combined_path = save_isolated_summary_report(
            all_results, phase_summaries,
            elapsed=time.time() - suite_start,
            run_ts=run_ts,
        )
        print(f"  Combined report → {combined_path}")
        print()

    print("=" * 70)
    return overall_exit
