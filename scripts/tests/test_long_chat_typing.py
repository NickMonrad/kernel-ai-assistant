#!/usr/bin/env python3
"""Tests for typing long follow-up texts in scripts/device/long_chat_thinking_driver.py (#2879).

`input text` cuts a long text short on the phone, so type_follow_up sends a long text in pieces of at most
TYPE_PIECE characters. adb is mocked; no phone is used.
"""

from __future__ import annotations

import shlex
import sys
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR / "device"))

import long_chat_thinking_driver as driver  # noqa: E402

FIELD = {"cls": "android.widget.EditText", "center": (540, 2000)}


def type_and_record(text):
    """Runs type_follow_up with adb, focus, UI dump, send and sleeps mocked.

    Returns (the raw argument of each `input text`, the result of type_follow_up).
    """
    sent = []

    def fake_adb(serial, *args, timeout=60):
        if args[:3] == ("shell", "input", "text"):
            sent.append(args[3])
        return ""

    with mock.patch.object(driver, "adb", side_effect=fake_adb), \
            mock.patch.object(driver, "require_focus", return_value=None), \
            mock.patch.object(driver, "dump_nodes", return_value=[FIELD]), \
            mock.patch.object(driver, "composer_text", return_value=driver._norm(text)), \
            mock.patch.object(driver, "send_turn", return_value="sent"), \
            mock.patch.object(driver.time, "sleep", return_value=None):
        result = driver.type_follow_up("FAKE-SERIAL", text)
    return sent, result


class TypeFollowUpPiecesTest(unittest.TestCase):
    def test_a_2050_character_text_goes_in_pieces_that_join_to_the_whole_text(self) -> None:
        text = "".join("7 " if i % 5 else "42" for i in range(2050))[:2050]
        self.assertEqual(len(text), 2050)
        pieces, result = type_and_record(text)
        self.assertEqual(result, "sent")
        self.assertEqual(len(pieces), 9)  # ceil(2050 / 250)
        decoded = [shlex.split(p)[0].replace("%s", " ") for p in pieces]
        self.assertTrue(all(len(d) <= driver.TYPE_PIECE for d in decoded))
        self.assertEqual("".join(decoded), text)

    def test_a_text_with_spaces_is_sent_with_percent_s_for_each_space(self) -> None:
        text = "remember my test llama is called Dottie"
        pieces, result = type_and_record(text)
        self.assertEqual(result, "sent")
        self.assertEqual(pieces, [shlex.quote(text.replace(" ", "%s"))])
        self.assertEqual(shlex.split(pieces[0])[0], text.replace(" ", "%s"))


if __name__ == "__main__":
    unittest.main()
