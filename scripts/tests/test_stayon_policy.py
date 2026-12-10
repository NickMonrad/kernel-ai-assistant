#!/usr/bin/env python3
"""Tests for the harness stay-awake policy (#2423).

The S23 Ultra (SM-S918B) must only ever be set to ``svc power stayon true``
(reads back as stay_on_while_plugged_in=15) and must never be set to
``stayon false`` or ``stayon usb``. Other devices keep ``usb`` during a run and
``false`` on restore.

adb is mocked at ``subprocess.run``; the recorded argv after ``shell`` is
asserted, so these tests cover the real command construction.
"""

from __future__ import annotations

import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

HERE = Path(__file__).resolve().parent
SCRIPT_DIR = HERE.parent
sys.path.insert(0, str(SCRIPT_DIR))

from adb_harness import device, runners
from adb_harness.device import (
    S23U_MODEL,
    restore_run_stayon,
    set_run_stayon,
)

GETPROP = ["getprop", "ro.product.model"]
NON_S23U_MODEL = "SM-G991B"  # any device other than the S23 Ultra


class _FakeAdb:
    """Stands in for subprocess.run: answers getprop, records every adb shell call."""

    def __init__(self, model: str) -> None:
        self.model = model
        self.shell_calls: list[list[str]] = []

    def __call__(self, cmd: list[str], **_kwargs: object) -> MagicMock:
        args = cmd[cmd.index("shell") + 1:]
        self.shell_calls.append(args)
        stdout = f"{self.model}\n" if args == GETPROP else ""
        return MagicMock(returncode=0, stdout=stdout, stderr="")

    def stayon_values(self) -> list[str]:
        return [c[-1] for c in self.shell_calls if c[:3] == ["svc", "power", "stayon"]]


class StayonPolicyTest(unittest.TestCase):

    def setUp(self) -> None:
        device._MODEL_CACHE.clear()

    def _run(self, model: str, fn) -> list[list[str]]:
        fake = _FakeAdb(model)
        with patch("adb_harness.device.subprocess.run", side_effect=fake):
            fn()
        return fake.shell_calls

    def test_set_run_stayon_s23u_uses_true(self) -> None:
        calls = self._run(S23U_MODEL, set_run_stayon)
        self.assertEqual(calls, [GETPROP, ["svc", "power", "stayon", "true"]])

    def test_set_run_stayon_other_device_keeps_usb(self) -> None:
        calls = self._run(NON_S23U_MODEL, set_run_stayon)
        self.assertEqual(calls, [GETPROP, ["svc", "power", "stayon", "usb"]])

    def test_restore_run_stayon_s23u_leaves_true(self) -> None:
        calls = self._run(S23U_MODEL, restore_run_stayon)
        self.assertEqual(calls, [GETPROP, ["svc", "power", "stayon", "true"]])

    def test_restore_run_stayon_other_device_uses_false(self) -> None:
        calls = self._run(NON_S23U_MODEL, restore_run_stayon)
        self.assertEqual(calls, [GETPROP, ["svc", "power", "stayon", "false"]])

    def test_s23u_only_ever_receives_stayon_true(self) -> None:
        """No S23U helper or runner teardown writes stayon false or usb."""
        for fn in (set_run_stayon, restore_run_stayon, runners._isolated_teardown):
            with self.subTest(fn=fn.__name__):
                fake = _FakeAdb(S23U_MODEL)
                with patch("adb_harness.device.subprocess.run", side_effect=fake):
                    fn()
                self.assertTrue(fake.stayon_values(), "expected a stayon write")
                self.assertEqual(set(fake.stayon_values()), {"true"})

    def test_isolated_teardown_s23u_sequence(self) -> None:
        calls = self._run(S23U_MODEL, runners._isolated_teardown)
        self.assertEqual(calls, [
            GETPROP,
            ["svc", "power", "stayon", "true"],
            ["settings", "put", "system", "screen_off_timeout", "60000"],
        ])

    def test_isolated_teardown_other_device_sequence(self) -> None:
        calls = self._run(NON_S23U_MODEL, runners._isolated_teardown)
        self.assertEqual(calls, [
            GETPROP,
            ["svc", "power", "stayon", "false"],
            ["settings", "put", "system", "screen_off_timeout", "60000"],
        ])

    def test_unknown_model_writes_no_stayon(self) -> None:
        """(a) A failed getprop (empty output) must not write any stayon value."""
        fake = _FakeAdb("")
        with patch("adb_harness.device.subprocess.run", side_effect=fake):
            set_run_stayon()
            restore_run_stayon()
        self.assertEqual(fake.stayon_values(), [])

    def test_unknown_model_after_s23u_keeps_true(self) -> None:
        """(b) S23U is cached by set_run_stayon; a later restore with getprop failing still writes true."""
        self._run(S23U_MODEL, set_run_stayon)
        fake = _FakeAdb("")
        with patch("adb_harness.device.subprocess.run", side_effect=fake):
            restore_run_stayon()
        self.assertEqual(fake.stayon_values(), ["true"])

    def test_runners_has_no_raw_stayon_literal(self) -> None:
        """(c) runners.py must not write stayon directly; all writes go through device helpers."""
        source = Path(runners.__file__).read_text()
        self.assertNotIn('"stayon"', source)
        self.assertNotIn("'stayon'", source)


if __name__ == "__main__":
    unittest.main()
