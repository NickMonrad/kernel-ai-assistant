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

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from stt_word_capture import (  # noqa: E402
    is_valid_trial,
    mic_open_index,
    normalise,
    observed_route,
    report,
    score,
    wait_listening,
)

AUTO_ASR = "1796407100.1 15015 15015 I SelectableVoiceInput: Auto STT route=Asr4all mode=Dictation native=skipped"
AUTO_NATIVE = "1796407100.1 15015 15015 I SelectableVoiceInput: Auto STT route=Native mode=Dictation native=true"
ASR_ENGINE = "1796407101.0 15015 15100 I Asr4allSTT: asr4all engine loaded size=M threads=4"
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
        lc = SimpleNamespace(lines=[FOCUS_APP, NATIVE_START_LINE], pids=OUR_PIDS)
        # Timeout under 1 s, so the UI fallback (which needs a device) is never reached.
        self.assertIsNone(wait_listening("unused", lc, 0, time.monotonic(), 0.2))

    def test_wait_listening_native_ready_returns_seconds_and_index(self):
        lc = SimpleNamespace(lines=[FOCUS_APP, NATIVE_START_LINE, NATIVE_READY_LINE], pids=OUR_PIDS)
        seconds, idx = wait_listening("unused", lc, 0, time.monotonic(), 0.2)
        self.assertEqual(idx, 2)
        self.assertLess(seconds, 0.2)


class ValidTrialTest(unittest.TestCase):
    def test_mic_not_open_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "MIC_NOT_OPEN"}))

    def test_route_mismatch_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "ROUTE_MISMATCH"}))

    def test_no_ptt_button_is_invalid(self):
        self.assertFalse(is_valid_trial({"result": "NO_PTT_BUTTON"}))

    def test_no_transcript_stays_valid(self):
        self.assertTrue(is_valid_trial({"result": "NO_TRANSCRIPT"}))

    def test_ok_stays_valid(self):
        self.assertTrue(is_valid_trial({"result": "OK"}))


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
        self.assertIn("L | AndroidNative | - | 0 | 0 |", out)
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
        self.assertIn("L | Asr4all | M | 1 | 1 | 1/1 | 1/1 | 0 | asr4all=1 | MIC_NOT_OPEN=1", out)


if __name__ == "__main__":
    unittest.main()
