"""Unit checks for scoring, route parsing, mic-open detection and report in stt_word_capture.py (#2285).

Run: python3 -m unittest scripts.tests.test_stt_word_capture
"""
import argparse
import contextlib
import io
import json
import sys
import tempfile
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import stt_word_capture as sw  # noqa: E402
from stt_word_capture import (  # noqa: E402
    is_valid_trial,
    mic_open_index,
    normalise,
    observed_route,
    report,
    score,
    tap_ptt,
    wait_listening,
)

AUTO_ASR = "1796407100.1 15015 15015 I SelectableVoiceInput: Auto STT route=Asr4all mode=Dictation native=skipped"
AUTO_NATIVE = "1796407100.1 15015 15015 I SelectableVoiceInput: Auto STT route=Native mode=Dictation native=true"
ASR_ENGINE = "1796407101.0 15015 15100 I Asr4allSTT: asr4all engine loaded size=M threads=4"
ASR_RELEASED = "1796407099.0 15015 15100 I Asr4allSTT: asr4all engine released"
HANDOFF = "1796407101.5 15015 15015 W SelectableVoiceInput: Android native failed (x); handing capture to asr4all for this session"
NATIVE_READY = "1796407101.0 15015 15015 I NativeVoiceInput: Android native STT ready: sessionId=7 mode=Dictation backend=Platform"
NATIVE_TIMING = "1796407101.0 15015 15015 I NativeVoiceInput: STT_START_TIMING ready sessionId=7 mode=Dictation backend=Platform"
NOISE = "1796407101.0 15015 15015 D ChatViewModel: voice error — silent retry 1/1"

APP_PID = 29726
OUR_PIDS = {APP_PID}
# Focus request by the app: the caller pid is in the message (system_server logs it with its own pid first).
FOCUS_APP = ("1796435163.439  3535  7196 I MediaFocusControl: requestAudioFocus() from uid/pid 11001/29726 "
             "AA=USAGE_VOICE_COMMUNICATION/CONTENT_TYPE_SPEECH clientId=android.media.AudioManager@5a92698c")
FOCUS_OTHER_APP = ("1796435163.440  3535  7196 I MediaFocusControl: requestAudioFocus() from uid/pid 11005/999 "
                   "AA=USAGE_VOICE_COMMUNICATION/CONTENT_TYPE_SPEECH clientId=com.other")
FOCUS_RESTARTED_APP = ("1796435163.441  3535  7196 I MediaFocusControl: requestAudioFocus() from uid/pid 11001/40404 "
                       "AA=USAGE_VOICE_COMMUNICATION/CONTENT_TYPE_SPEECH clientId=x callingPack=ai.jandal.assistant.debug")
NATIVE_START_LINE = ("1796435114.004 29726 7441 I NativeVoiceInput: STT_START_TIMING start sessionId=30 mode=Dictation "
                     "backend=OnDevice localeStatus=ok liveCheck=false localeCheckMs=3")
NATIVE_READY_LINE = ("1796435120.100 29726 7441 I NativeVoiceInput: STT_START_TIMING ready sessionId=30 mode=Dictation "
                     "backend=OnDevice startToReadyMs=6096")


class FakeLog(SimpleNamespace):
    """Stand-in for Logcat: lines plus the time each one arrived, which is what wait_listening reads."""

    def add(self, line: str, at: float) -> None:
        self.arrivals.append(at)
        self.lines.append(line)


def fake_log(lines=(), at: float = 0.0) -> FakeLog:
    lines = list(lines)
    return FakeLog(lines=lines, arrivals=[at] * len(lines), pids=OUR_PIDS)


class ScoreTest(unittest.TestCase):
    def test_normalise_drops_macrons_case_and_punctuation(self):
        self.assertEqual(normalise("Whānau!"), "whanau")

    def test_exact_when_corrected_equals_target_after_normalise(self):
        self.assertEqual(score({"target": "whānau", "corrected": "Whanau."}), (True, True))

    def test_overlap_without_exact_when_one_word_matches(self):
        self.assertEqual(score({"target": "kia ora", "corrected": "kia kaha"}), (False, True))

    def test_no_overlap_when_no_shared_word(self):
        self.assertEqual(score({"target": "kia ora", "corrected": "fano"}), (False, False))

    def test_substring_match_is_not_overlap(self):
        # "ora" is inside "orange" but is not a shared word.
        self.assertEqual(score({"target": "kia ora", "corrected": "orange"}), (False, False))


class ObservedRouteTest(unittest.TestCase):
    def test_auto_decision_wins_over_engine_lines(self):
        self.assertEqual(observed_route([NATIVE_READY, AUTO_ASR]), "asr4all")

    def test_auto_native_decision(self):
        self.assertEqual(observed_route([AUTO_NATIVE, ASR_ENGINE]), "native")

    def test_last_auto_decision_in_window_is_used(self):
        self.assertEqual(observed_route([AUTO_NATIVE, AUTO_ASR]), "asr4all")

    def test_fixed_asr4all_attributed_by_engine_line(self):
        self.assertEqual(observed_route([NOISE, ASR_ENGINE]), "asr4all")

    def test_fixed_native_attributed_by_native_ready_line(self):
        self.assertEqual(observed_route([NOISE, NATIVE_READY]), "native")

    def test_native_start_timing_line_counts_as_native(self):
        self.assertEqual(observed_route([NATIVE_TIMING]), "native")

    def test_engine_release_from_previous_trial_is_not_asr4all(self):
        # A native trial releases the engine an earlier hand-off loaded. That release is not an Asr4all route.
        self.assertEqual(observed_route([ASR_RELEASED, NATIVE_START_LINE, NATIVE_READY_LINE]), "native")

    def test_handoff_line_attributes_asr4all(self):
        self.assertEqual(observed_route([NATIVE_START_LINE, HANDOFF]), "asr4all")

    def test_no_route_line_gives_none(self):
        self.assertIsNone(observed_route([NOISE]))

    def test_empty_window_gives_none(self):
        self.assertIsNone(observed_route([]))


class MicOpenTest(unittest.TestCase):
    def test_native_start_without_ready_is_not_open(self):
        # Focus is requested before the recogniser is ready. Start with no ready line is a trial that never opened.
        lines = [FOCUS_APP, NATIVE_START_LINE]
        self.assertIsNone(mic_open_index(lines, 0, OUR_PIDS))

    def test_native_start_with_ready_opens_at_the_ready_line(self):
        lines = [FOCUS_APP, NATIVE_START_LINE, NATIVE_READY_LINE]
        self.assertEqual(mic_open_index(lines, 0, OUR_PIDS), 2)

    def test_native_takeover_focus_after_start_opens(self):
        # native_not_ready hands the capture to Asr4all, which requests focus again.
        lines = [FOCUS_APP, NATIVE_START_LINE, FOCUS_APP]
        self.assertEqual(mic_open_index(lines, 0, OUR_PIDS), 2)

    def test_asr4all_focus_alone_opens(self):
        self.assertEqual(mic_open_index([NOISE, FOCUS_APP], 0, OUR_PIDS), 1)

    def test_other_apps_focus_is_ignored(self):
        self.assertIsNone(mic_open_index([FOCUS_OTHER_APP], 0, OUR_PIDS))

    def test_restarted_app_matched_by_calling_pack(self):
        self.assertEqual(mic_open_index([FOCUS_RESTARTED_APP], 0, OUR_PIDS), 0)

    def test_window_start_excludes_the_previous_trial(self):
        lines = [FOCUS_APP, NATIVE_READY_LINE]
        self.assertIsNone(mic_open_index(lines, 2, OUR_PIDS))

    def test_wait_listening_native_without_ready_gives_no_mic(self):
        lc = fake_log([FOCUS_APP, NATIVE_START_LINE])
        # Timeout under 1 s, so the UI fallback (which needs a device) is never reached.
        self.assertIsNone(wait_listening("unused", lc, 0, time.monotonic(), 0.2))

    def test_wait_listening_native_ready_returns_seconds_and_index(self):
        lc = fake_log([FOCUS_APP, NATIVE_START_LINE, NATIVE_READY_LINE])
        seconds, idx = wait_listening("unused", lc, 0, time.monotonic(), 0.2)
        self.assertEqual(idx, 2)
        self.assertLess(seconds, 0.2)

    def test_focus_hit_is_rejected_when_native_start_arrives_during_recheck(self):
        # Native's focus request is logged before its start line. The start line lands during the 0.2 s recheck.
        lc = fake_log([FOCUS_APP])

        def start_arrives(_):
            if NATIVE_START_LINE not in lc.lines:
                lc.add(NATIVE_START_LINE, 0.0)

        with mock.patch.object(sw.time, "sleep", side_effect=start_arrives):
            self.assertIsNone(wait_listening("unused", lc, 0, time.monotonic(), 0.5))

    def test_focus_hit_is_kept_when_native_stays_silent(self):
        lc = fake_log([FOCUS_APP])
        _, idx = wait_listening("unused", lc, 0, time.monotonic(), 2.0)
        self.assertEqual(idx, 0)


class TapWindowTest(unittest.TestCase):
    def test_window_starts_at_the_tap_so_a_previous_retry_is_excluded(self):
        # PTT is absent for one poll; the previous trial's silent retry logs native focus, start and ready meanwhile.
        lc = SimpleNamespace(lines=[NOISE], pids=OUR_PIDS)
        stale = [FOCUS_APP, NATIVE_START_LINE, NATIVE_READY_LINE]

        def retry_logs_during_wait(_):
            if not lc.lines[1:]:
                lc.lines.extend(stale)

        with mock.patch.object(sw, "ptt_point", side_effect=[None, (100, 200)]), \
                mock.patch.object(sw, "cancel_point", return_value=None), \
                mock.patch.object(sw, "focus_is_jandal", return_value=True), \
                mock.patch.object(sw, "adb") as adb, \
                mock.patch.object(sw.time, "sleep", side_effect=retry_logs_during_wait):
            start, _ = tap_ptt("unused", lc)
        self.assertEqual(start, 1 + len(stale))
        adb.assert_called_with("unused", "shell", "input", "tap", "100", "200")
        self.assertIsNone(mic_open_index(lc.lines, start, OUR_PIDS))
        self.assertIsNone(observed_route(lc.lines[start:]))

    def test_focus_line_arriving_during_the_tap_gives_a_non_negative_listen_time(self):
        # The tap itself takes 0.1 s on the fake clock, and the focus line lands 0.02 s into it. t0 must be the instant
        # just before the tap, so the hit reads 0.02 s, not a negative time from a t0 taken after the tap returned.
        clock = {"t": 5.0}
        lc = fake_log(lines=[NOISE], at=0.0)

        def tap_logs_focus_then_takes_time(*_args):
            lc.add(FOCUS_APP, clock["t"] + 0.02)
            clock["t"] += 0.1

        with mock.patch.object(sw, "ptt_point", return_value=(100, 200)), \
                mock.patch.object(sw, "focus_is_jandal", return_value=True), \
                mock.patch.object(sw, "adb", side_effect=tap_logs_focus_then_takes_time), \
                mock.patch.object(sw.time, "monotonic", side_effect=lambda: clock["t"]), \
                mock.patch.object(sw.time, "sleep"), \
                mock.patch.object(sw, "ui_dump", return_value=""):
            start, t_tap = tap_ptt("unused", lc)
            opened = wait_listening("unused", lc, start, t_tap, sw.LISTEN_TIMEOUT)
        self.assertIsNotNone(opened)
        listen_s, _ = opened
        self.assertAlmostEqual(listen_s, 0.02, places=6)
        self.assertGreaterEqual(listen_s, 0.0)

    def test_missing_ptt_returns_none_without_tapping(self):
        lc = SimpleNamespace(lines=[], pids=OUR_PIDS)
        with mock.patch.object(sw, "ptt_point", return_value=None), \
                mock.patch.object(sw, "cancel_point", return_value=None), \
                mock.patch.object(sw, "adb") as adb, \
                mock.patch.object(sw.time, "sleep"), \
                mock.patch.object(sw.time, "time", side_effect=[0.0, 0.0, 25.0]):
            self.assertIsNone(tap_ptt("unused", lc))
        adb.assert_not_called()

    def test_tap_is_refused_when_jandal_does_not_have_focus(self):
        # Every tap checks mCurrentFocus first: a tap into another app (the Play Store, once) must never happen.
        lc = SimpleNamespace(lines=[], pids=OUR_PIDS)
        with mock.patch.object(sw, "ptt_point", return_value=(100, 200)), \
                mock.patch.object(sw, "focus_is_jandal", return_value=False), \
                mock.patch.object(sw, "adb") as adb:
            with self.assertRaises(SystemExit):
                tap_ptt("unused", lc)
        adb.assert_not_called()

    def test_focus_check_reads_mcurrentfocus_for_the_app_package(self):
        dump = f"  mCurrentFocus=Window{{1 u0 {sw.PKG}/.MainActivity}}\n"
        with mock.patch.object(sw, "adb", return_value=SimpleNamespace(stdout=dump)):
            self.assertTrue(sw.focus_is_jandal("unused"))
        other = "  mCurrentFocus=Window{1 u0 com.android.vending/.AssetBrowser}\n"
        with mock.patch.object(sw, "adb", return_value=SimpleNamespace(stdout=other)):
            self.assertFalse(sw.focus_is_jandal("unused"))


# Real app lines from the 2026-12-11 asr4all smoke (#2361): the S23U logged no Asr4allSTT line from this build, so the
# mic-open focus request by Asr4allVoiceInputController is the only asr4all evidence in the window.
ASR4ALL_FOCUS_REAL = ("1796944440.602  3642  5825 I MediaFocusControl: requestAudioFocus() from uid/pid 11001/24417 "
                      "AA=USAGE_VOICE_COMMUNICATION/CONTENT_TYPE_SPEECH clientId=android.media.AudioManager@bacb6eccom."
                      "kernel.ai.core.voice.Asr4allVoiceInputController$$ExternalSyntheticLambda0@b9b16af "
                      "callingPack=ai.jandal.assistant.debug req=4 flags=0x0 sdk=36")


class RouteFromRealLogTest(unittest.TestCase):
    def test_asr4all_focus_request_from_the_smoke_is_route_asr4all(self):
        self.assertEqual(sw.observed_route([ASR4ALL_FOCUS_REAL]), "asr4all")

    def test_asr4all_route_is_found_in_a_trial_window_with_other_lines(self):
        self.assertEqual(sw.observed_route([NOISE, ASR4ALL_FOCUS_REAL, NOISE]), "asr4all")

    def test_a_native_focus_request_is_not_read_as_asr4all(self):
        native = ASR4ALL_FOCUS_REAL.replace("Asr4allVoiceInputController", "NativeVoiceInput")
        self.assertNotEqual(sw.observed_route([native]), "asr4all")


class PlayerWakeTest(unittest.TestCase):
    def test_play_wakes_the_player_before_starting_vlc(self):
        # 2026-12-11: a dozing S21 with the shade down denied VLC's audio focus, so the clip never played (NO_TRANSCRIPT).
        with mock.patch.object(sw, "adb", return_value=SimpleNamespace(stdout="", stderr="", returncode=0)) as adb:
            ok = sw.play("player-serial", "stt2285/af_heart_W01.wav")
        calls = [c.args[1:] for c in adb.call_args_list]
        self.assertEqual(calls[0], ("shell", "input", "keyevent", "KEYCODE_WAKEUP"))
        self.assertEqual(calls[1], ("shell", "wm", "dismiss-keyguard"))
        self.assertEqual(calls[2], ("shell", "cmd", "statusbar", "collapse"))
        self.assertEqual(calls[3], ("shell", "dumpsys", "window"))
        self.assertEqual(calls[4][:4], ("shell", "am", "start", "-n"))
        self.assertIn("file:///sdcard/Music/stt2285/af_heart_W01.wav", calls[4])
        self.assertTrue(ok)


def fake_adb(am_stdout: str = "", am_rc: int = 0, window: str = ""):
    def run(serial, *args, **kwargs):
        if args[:2] == ("shell", "am"):
            return SimpleNamespace(stdout=am_stdout, stderr="", returncode=am_rc)
        if args[:3] == ("shell", "dumpsys", "window"):
            return SimpleNamespace(stdout=window, stderr="", returncode=0)
        return SimpleNamespace(stdout="", stderr="", returncode=0)
    return run


VLC_GRANT_LINE = ("12-11 10:23:25:294 requestAudioFocus() from uid/pid 10292/16573 AA=USAGE_UNKNOWN/CONTENT_TYPE_MUSIC "
                  "clientId=android.media.AudioManager@e5a3bfcorg.videolan.vlc.util.VLCAudioFocusHelper callingPack=org.videolan.vlc req=1")
VLC_DENIED_LINE = ("12-11 10:22:20:725 Focus request DENIED for uid:10292 clientId:android.media.AudioManager@e5a3bfcorg."
                   "videolan.vlc.util.VLCAudioFocusHelper req:1 procState:10")
SUMMARY_LINE = ("1796948852.594 30891 30891 D KernelAI: asr4all capture summary id=3 end=NO_SPEECH audio_ms=10400 "
                "peak_rms=0.0123 vad=false text=false chars=0")


VLC_NEW_GRANT = VLC_GRANT_LINE.replace("12-11 10:23:25:294", "12-11 10:25:00:000")


class PlayerFocusTest(unittest.TestCase):
    def test_newest_event_is_chosen_by_stamp_not_by_position(self):
        # The grant (10:23) is newer than the denial (10:22), though the denial is listed after it.
        dump = "Audio Focus stack entries:\n" + VLC_GRANT_LINE + "\n" + VLC_DENIED_LINE + "\n"
        self.assertEqual(sw.newest_vlc_focus(dump)[1], "grant")

    def test_other_apps_focus_lines_are_not_vlc(self):
        other = VLC_GRANT_LINE.replace("org.videolan.vlc", "com.example.other")
        self.assertIsNone(sw.newest_vlc_focus(other))

    def test_a_new_grant_after_the_snapshot_is_seen(self):
        before = VLC_DENIED_LINE + "\n"
        after = before + VLC_NEW_GRANT + "\n"
        replies = [SimpleNamespace(stdout=before), SimpleNamespace(stdout=before), SimpleNamespace(stdout=after)]
        with mock.patch.object(sw, "adb", side_effect=replies), mock.patch.object(sw.time, "sleep"):
            snap = sw.player_focus("player")["newest"]
            got = sw.await_player_focus("player", snap)
        self.assertEqual(got["event"], "grant")

    def test_rollover_with_unchanged_counts_still_sees_the_new_event(self):
        # The dump is bounded: the oldest grant drops out as a new denial arrives. Counts are 1 grant and 1 denial on both
        # sides, so a count difference would miss it; the newest stamp moved from the denial to the new grant.
        before = VLC_GRANT_LINE + "\n" + VLC_DENIED_LINE + "\n"
        after = VLC_DENIED_LINE + "\n" + VLC_NEW_GRANT + "\n"
        replies = [SimpleNamespace(stdout=before), SimpleNamespace(stdout=before), SimpleNamespace(stdout=after)]
        with mock.patch.object(sw, "adb", side_effect=replies), mock.patch.object(sw.time, "sleep"):
            snap = sw.player_focus("player")["newest"]
            got = sw.await_player_focus("player", snap)
        self.assertEqual(got["event"], "grant")

    def test_no_new_event_within_the_wait_is_none(self):
        self.assertEqual(sw.FOCUS_WAIT_S, 3.0)
        dump = VLC_DENIED_LINE + "\n"
        # Four polls at 0, 1, 2 and 3.5 s: the 3 s budget ends on the fourth check.
        clock = [0.0, 0.0, 1.0, 2.0, 3.5, 3.5]
        with mock.patch.object(sw, "adb", return_value=SimpleNamespace(stdout=dump)), \
                mock.patch.object(sw.time, "time", side_effect=clock), mock.patch.object(sw.time, "sleep"):
            got = sw.await_player_focus("player", sw.newest_vlc_focus(dump))
        self.assertEqual(got["event"], "none")


class KeyguardAndInstallTest(unittest.TestCase):
    def test_keyguard_showing_is_detected_from_the_window_dump(self):
        self.assertTrue(sw.keyguard_showing("  isKeyguardShowing=true"))
        self.assertTrue(sw.keyguard_showing("  isStatusBarKeyguardShowing=true"))
        self.assertFalse(sw.keyguard_showing("  isStatusBarKeyguardShowing=false"))

    def test_wake_aborts_with_a_clear_message_when_the_keyguard_stays_up(self):
        clock = iter([0.0, 0.0, 2.5])
        with mock.patch.object(sw, "adb", side_effect=fake_adb(window="isKeyguardShowing=true")), \
                mock.patch.object(sw.time, "time", side_effect=lambda: next(clock)), mock.patch.object(sw.time, "sleep"):
            with self.assertRaises(SystemExit) as cm:
                sw.wake_player("player")
        self.assertIn("Keyguard still up", str(cm.exception))

    def test_a_missing_vlc_package_fails_the_preflight(self):
        self.assertFalse(sw.player_installed(""))
        self.assertFalse(sw.player_installed("Error: package not found\n"))

    def test_an_installed_vlc_package_passes_the_preflight(self):
        self.assertTrue(sw.player_installed("package:/data/app/org.videolan.vlc-1/base.apk\n"))

    def test_am_start_error_text_is_a_failed_launch(self):
        with mock.patch.object(sw, "adb", side_effect=fake_adb(am_stdout="Error: Activity not started, unable to resolve")):
            self.assertFalse(sw.play("player", "stt2285/x.wav"))

    def test_am_start_nonzero_exit_is_a_failed_launch(self):
        with mock.patch.object(sw, "adb", side_effect=fake_adb(am_rc=1)):
            self.assertFalse(sw.play("player", "stt2285/x.wav"))


class CaptureSummaryTest(unittest.TestCase):
    def test_parses_the_app_summary_line_into_fields(self):
        got = sw.capture_summaries([NOISE, SUMMARY_LINE])
        self.assertEqual(got, [{"end": "NO_SPEECH", "audio_ms": 10400, "peak_rms": 0.0123,
                                "vad": False, "text": False, "chars": 0}])

    def test_no_summary_in_the_window_gives_no_captures(self):
        self.assertEqual(sw.capture_summaries([NOISE]), [])


class PlaybackOutcomeTest(unittest.TestCase):
    def test_no_summary_lines_give_no_label(self):
        # AndroidNative does not log the summary, so there is nothing to judge the recogniser on.
        rec = {"result": "NO_TRANSCRIPT", "player_focus": {"event": "grant"}, "captures": []}
        self.assertEqual(sw.playback_outcome(rec), "")

    def test_denied_focus_is_playback_failed(self):
        rec = {"result": "NO_TRANSCRIPT", "player_focus": {"event": "denied"}, "captures": [{"vad": True, "chars": 0}]}
        self.assertEqual(sw.playback_outcome(rec), "playback failed")

    def test_no_focus_event_is_playback_failed(self):
        rec = {"result": "NO_TRANSCRIPT", "player_focus": {"event": "none"}, "captures": [{"vad": False, "chars": 0}]}
        self.assertEqual(sw.playback_outcome(rec), "playback failed")

    def test_failed_am_start_is_playback_failed_even_with_a_grant(self):
        rec = {"result": "NO_TRANSCRIPT", "am_start": "failed", "player_focus": {"event": "grant"},
               "captures": [{"vad": True, "chars": 0}]}
        self.assertEqual(sw.playback_outcome(rec), "playback failed")

    def test_vad_miss_with_focus_granted_is_a_recogniser_finding_not_playback_failed(self):
        rec = {"result": "NO_TRANSCRIPT", "am_start": "ok", "player_focus": {"event": "grant"},
               "captures": [{"vad": False, "chars": 0}, {"vad": False, "chars": 0}]}
        self.assertEqual(sw.playback_outcome(rec), "recogniser: no speech detected")

    def test_audible_speech_with_empty_text_is_a_recogniser_finding(self):
        rec = {"result": "NO_TRANSCRIPT", "player_focus": {"event": "grant"}, "captures": [{"vad": True, "chars": 0}]}
        self.assertEqual(sw.playback_outcome(rec), "recogniser returned empty on audible speech")

    def test_a_trial_with_a_transcript_has_no_label(self):
        rec = {"result": "OK", "player_focus": {"event": "grant"}, "captures": [{"vad": True, "chars": 4}]}
        self.assertEqual(sw.playback_outcome(rec), "")


class PlaybackFailedTest(unittest.TestCase):
    def test_denied_or_missing_focus_or_failed_am_start_is_a_playback_failure(self):
        self.assertTrue(sw.playback_failed({"player_focus": {"event": "denied"}}))
        self.assertTrue(sw.playback_failed({"player_focus": {"event": "none"}}))
        self.assertTrue(sw.playback_failed({"am_start": "failed", "player_focus": {"event": "grant"}}))

    def test_granted_focus_is_not_a_playback_failure(self):
        self.assertFalse(sw.playback_failed({"am_start": "ok", "player_focus": {"event": "grant"}}))

    def test_a_trial_that_never_played_is_not_a_playback_failure(self):
        self.assertFalse(sw.playback_failed({"result": "MIC_NOT_OPEN"}))

    def test_three_in_a_row_aborts_the_run(self):
        self.assertFalse(sw.playback_abort(2))
        self.assertTrue(sw.playback_abort(3))


class ValidTrialTest(unittest.TestCase):
    def test_mic_not_open_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "MIC_NOT_OPEN"}))

    def test_route_mismatch_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "ROUTE_MISMATCH"}))

    def test_playback_failed_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "PLAYBACK_FAILED"}))

    def test_no_ptt_button_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "NO_PTT_BUTTON"}))

    def test_no_transcript_stays_valid(self):
        self.assertTrue(is_valid_trial({"result": "NO_TRANSCRIPT"}))

    def test_ok_stays_valid(self):
        self.assertTrue(is_valid_trial({"result": "OK"}))


ASR4ALL_SESSION = ("1796407102.0 15015 15015 D Asr4allSTT: asr4all capture session id=9 mode=Dictation")


class SessionRouteTest(unittest.TestCase):
    def test_asr4all_session_line_attributes_asr4all_without_an_engine_load(self):
        # A trial that reuses a loaded engine logs no engine-load line; the per-session line still shows the route.
        self.assertEqual(observed_route([ASR4ALL_SESSION]), "asr4all")


class RouteMismatchTest(unittest.TestCase):
    def test_android_native_transcript_with_no_route_line_is_a_mismatch(self):
        self.assertTrue(sw.route_mismatch("AndroidNative", "none", "OK"))

    def test_android_native_without_transcript_and_no_route_is_valid(self):
        self.assertFalse(sw.route_mismatch("AndroidNative", "none", "NO_TRANSCRIPT"))

    def test_asr4all_transcript_with_no_route_line_is_now_a_mismatch(self):
        # Item 2 logs a route line for every asr4all session, so the old "none" exemption is gone.
        self.assertTrue(sw.route_mismatch("Asr4all", "none", "OK"))

    def test_matching_route_is_valid(self):
        self.assertFalse(sw.route_mismatch("AndroidNative", "native", "OK"))
        self.assertFalse(sw.route_mismatch("Asr4all", "asr4all", "OK"))

    def test_other_recogniser_is_a_mismatch(self):
        self.assertTrue(sw.route_mismatch("AndroidNative", "asr4all", "OK"))
        self.assertTrue(sw.route_mismatch("Asr4all", "native", "NO_TRANSCRIPT"))

    def test_auto_is_not_a_fixed_engine(self):
        self.assertFalse(sw.route_mismatch("Auto", "asr4all", "OK"))


class NoPttAbortTest(unittest.TestCase):
    def test_aborts_only_at_the_streak_limit(self):
        self.assertFalse(sw.no_ptt_abort(0))
        self.assertFalse(sw.no_ptt_abort(sw.NO_PTT_ABORT_STREAK - 1))
        self.assertTrue(sw.no_ptt_abort(sw.NO_PTT_ABORT_STREAK))


class ListenDeadlineTest(unittest.TestCase):
    def _run_with_hit_at(self, hit_s: float) -> tuple[float, int] | None:
        """The focus line arrives at `hit_s` on a fake clock; the poll loop and the 0.2 s recheck advance that clock."""
        clock = {"t": 0.0}
        lc = fake_log()

        def fake_sleep(seconds):
            clock["t"] += seconds
            if not lc.lines and clock["t"] >= hit_s:
                lc.add(FOCUS_APP, hit_s)

        with mock.patch.object(sw.time, "monotonic", side_effect=lambda: clock["t"]), \
                mock.patch.object(sw.time, "sleep", side_effect=fake_sleep), \
                mock.patch.object(sw, "ui_dump", return_value=""):
            return wait_listening("unused", lc, 0, 0.0, sw.LISTEN_TIMEOUT)

    def test_focus_hit_just_before_the_deadline_reports_its_arrival_time(self):
        # Arrives at 7.9 s; the poll notices it at 8.0 s and the recheck ends at 8.2 s. listen_ms must be 7.9 s.
        seconds, idx = self._run_with_hit_at(7.9)
        self.assertEqual(idx, 0)
        self.assertAlmostEqual(seconds, 7.9)

    def test_focus_hit_after_the_deadline_is_a_miss(self):
        self.assertIsNone(self._run_with_hit_at(8.1))

    def test_focus_hit_before_the_recheck_reports_the_hit_time(self):
        # A focus hit at 7.5 s is confirmed after a 0.2 s recheck. listen_ms must stay 7.5 s, not 7.7 s.
        seconds, idx = self._run_with_hit_at(7.5)
        self.assertEqual(idx, 0)
        self.assertAlmostEqual(seconds, 7.5)


class ManifestTest(unittest.TestCase):
    def _dir(self, clips: list[dict], make_files: bool = True) -> Path:
        tmp = Path(tempfile.mkdtemp())
        (tmp / "manifest.json").write_text(json.dumps({"schema_version": 1, "clips": clips}))
        if make_files:
            for c in clips:
                (tmp / c["file"]).parent.mkdir(parents=True, exist_ok=True)
                (tmp / c["file"]).write_bytes(b"")
        return tmp

    def _clip(self, **kw) -> dict:
        base = {"file": "owner/W01.wav", "word_id": "W01", "text": "tēnā koe", "voice": "owner"}
        base.update(kw)
        return base

    def test_valid_manifest_returns_clips_of_the_requested_voice(self):
        d = self._dir([self._clip(), self._clip(file="owner/W01_carrier.wav", variant="carrier"),
                       self._clip(file="mi/W02.wav", word_id="W02", voice="mi")])
        self.assertEqual(len(sw.load_manifest(d, ["owner"])), 2)
        self.assertEqual(len(sw.load_manifest(d)), 3)

    def test_missing_file_is_an_error(self):
        d = self._dir([self._clip()], make_files=False)
        with self.assertRaisesRegex(SystemExit, "not on disk"):
            sw.load_manifest(d)

    def test_unknown_word_id_is_an_error(self):
        d = self._dir([self._clip(word_id="W99")])
        with self.assertRaisesRegex(SystemExit, "not in stt_te_reo_words"):
            sw.load_manifest(d)

    def test_file_must_be_one_directory_deep_wav(self):
        d = self._dir([self._clip(file="owner/nested/W01.wav")])
        with self.assertRaisesRegex(SystemExit, "must be '<dir>/<name>.wav'"):
            sw.load_manifest(d)

    def test_generator_manifest_shape_is_accepted(self):
        # generate_te_reo_tts_clips.py writes the espeak command as `voice`, plus sha256 and a synthetic flag.
        d = self._dir([self._clip(file="mi/W01.wav", voice="espeak-ng -v mi", sha256="ab")])
        self.assertEqual(len(sw.load_manifest(d, ["mi"])), 1)

    def test_duplicate_file_is_an_error(self):
        d = self._dir([self._clip(), self._clip()])
        with self.assertRaisesRegex(SystemExit, "duplicate file"):
            sw.load_manifest(d)

    def test_bad_schema_version_is_an_error(self):
        d = self._dir([])
        (d / "manifest.json").write_text(json.dumps({"schema_version": 2, "clips": []}))
        with self.assertRaisesRegex(SystemExit, "schema_version 1"):
            sw.load_manifest(d)

    def test_bad_variant_is_an_error(self):
        d = self._dir([self._clip(variant="whisper")])
        with self.assertRaisesRegex(SystemExit, "variant must be"):
            sw.load_manifest(d)


class ReportTest(unittest.TestCase):
    def _report(self, rows: list[dict]) -> str:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "results_l.jsonl"
            path.write_text("".join(json.dumps(r) + "\n" for r in rows))
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                report(argparse.Namespace(out=tmp))
            return buf.getvalue()

    def test_all_invalid_label_still_listed_with_excluded_counts(self):
        rows = [{"label": "L", "engine": "AndroidNative", "size": None, "word_id": "W01", "target": "kia ora",
                 "result": "ROUTE_MISMATCH", "route": "asr4all"} for _ in range(2)]
        out = self._report(rows)
        self.assertIn("L | alone | AndroidNative | - | 0 | 0 |", out)
        self.assertIn("invalid", out.splitlines()[0])
        self.assertIn("ROUTE_MISMATCH=2", out)

    def test_valid_trial_counts_and_excluded_trials_are_both_reported(self):
        rows = [
            {"label": "L", "engine": "Asr4all", "size": "M", "word_id": "W01", "target": "kia ora",
             "result": "OK", "route": "asr4all", "raw": "kia ora", "corrected": "kia ora"},
            {"label": "L", "engine": "Asr4all", "size": "M", "word_id": "W02", "target": "kia ora",
             "result": "MIC_NOT_OPEN", "route": "none"},
        ]
        out = self._report(rows)
        self.assertIn("L | alone | Asr4all | M | 1 | 1 | 1/1 | 1/1 | 0 | asr4all=1 | MIC_NOT_OPEN=1", out)

    def test_carrier_and_alone_clips_are_reported_as_separate_rows(self):
        rows = [
            {"label": "L", "engine": "Asr4all", "size": "M", "word_id": "W01", "target": "tēnā koe",
             "variant": "alone", "result": "OK", "route": "asr4all", "raw": "tena koe", "corrected": "tena koe"},
            {"label": "L", "engine": "Asr4all", "size": "M", "word_id": "W01", "target": "tēnā koe",
             "variant": "carrier", "result": "OK", "route": "asr4all", "raw": "I said tena koe",
             "corrected": "I said tena koe"},
        ]
        out = self._report(rows)
        self.assertIn("L | alone | Asr4all | M | 1 | 1 | 1/1 | 1/1 | 0 | asr4all=1 | -", out)
        self.assertIn("L | carrier | Asr4all | M | 1 | 1 | 1/1 | 1/1 | 0 | asr4all=1 | -", out)
        self.assertIn("L | carrier | W01 | tēnā koe | 1 | 1 | 1", out)


class CarrierScoreTest(unittest.TestCase):
    def test_carrier_is_exact_when_the_last_tokens_are_the_word(self):
        self.assertEqual(score({"target": "tēnā koe", "corrected": "I said tena koe", "variant": "carrier"}), (True, True))

    def test_carrier_with_a_wrong_word_is_not_exact(self):
        self.assertEqual(score({"target": "tēnā koe", "corrected": "I said kia ora", "variant": "carrier"}), (False, False))

    def test_carrier_word_not_at_the_end_is_not_exact(self):
        self.assertEqual(score({"target": "tēnā koe", "corrected": "tena koe I said", "variant": "carrier"}), (False, True))

    def test_alone_clip_still_needs_the_whole_transcript(self):
        self.assertEqual(score({"target": "tēnā koe", "corrected": "I said tena koe", "variant": "alone"}), (False, True))
        self.assertEqual(score({"target": "tēnā koe", "corrected": "tena koe"}), (True, True))


class RunAbortTest(unittest.TestCase):
    def test_three_consecutive_no_ptt_stops_the_run_and_still_restores_the_probe(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            clips = tmp / "clips"
            (clips / "owner").mkdir(parents=True)
            manifest = {"schema_version": 1, "clips": []}
            for k in range(1, 6):
                name = f"owner/W0{k}.wav"
                (clips / name).write_bytes(b"")
                manifest["clips"].append({"file": name, "word_id": f"W0{k}", "text": "kia ora", "voice": "owner"})
            (clips / "manifest.json").write_text(json.dumps(manifest))
            args = argparse.Namespace(listener="L", player="P", engine="Asr4all", size=None, label="t",
                                      clips=str(clips), voices="owner", out=str(tmp / "out"), timeout=1.0, gap=0.0)
            with mock.patch.object(sw, "probe", return_value=("Auto", None)) as probe, \
                    mock.patch.object(sw, "device_epoch", return_value=0.0), \
                    mock.patch.object(sw, "Logcat") as logcat, \
                    mock.patch.object(sw, "pids", return_value={1}), \
                    mock.patch.object(sw, "tap_ptt", return_value=None) as tap, \
                    mock.patch.object(sw, "ui_dump", return_value=""), \
                    mock.patch.object(sw, "adb"):
                logcat.return_value.lines = []
                with self.assertRaises(SystemExit):
                    sw.run(args)
            self.assertEqual(tap.call_count, sw.NO_PTT_ABORT_STREAK)
            self.assertEqual(probe.call_args_list[-1], mock.call("L", "Auto", None))  # restore in the finally block
            self.assertEqual(probe.call_count, 2)
            self.assertEqual(len((tmp / "out" / "results_t.jsonl").read_text().splitlines()), sw.NO_PTT_ABORT_STREAK)


if __name__ == "__main__":
    unittest.main()
