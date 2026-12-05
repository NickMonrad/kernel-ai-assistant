"""Classifier-level regression gate for #2256: no fast-path classifier hit at the router gate may carry the wrong label,
except the items listed below, which QuickIntentRouter handles before the classifier (regex) or confirms (see
QuickIntentRouterFastPathAmbiguityTest). Manual tool, not wired into CI.

Runs the shipped int8 MiniLM model on the host (LiteRT, CPU). Needs no device.
    uv run --project tools/minilm-phrase-eval pytest tools/minilm-phrase-eval -q
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent))

from measure import PROBES, measure_rows, summarise  # noqa: E402
from minilm_host import NON_CALENDAR_CORPUS, Encoder, load_gates, load_phrase_intents  # noqa: E402

# Classifier-level wrong-label hits that the router handles at route level, mapped text -> the classifier top-1 measured on
# this corpus. Verified in the route harness and in QuickIntentRouterFastPathAmbiguityTest: a regex takes the phrase first,
# or a classifier track/flashlight match confirms. Any other wrong-label hit, or a changed top-1, fails the test.
# #2355: "can you turn on/off the light" are now flashlight rows, so each LOO-matches its on/off sibling. The regex takes both first (RegexMatch toggle_flashlight_on/off).
ROUTE_HANDLED_LOO = {"skip back": "next_track", "can you turn off the light": "toggle_flashlight_on", "can you turn on the light": "toggle_flashlight_off"}
KNOWN_PROBE_RESIDUALS = {
    "deactivate quiet mode": "toggle_dnd_on",
    "disable quiet mode": "toggle_dnd_on",
    "turn off quiet mode please": "toggle_dnd_on",
    "play the next track": "previous_track",
    "play the next song": "previous_track",
    "lights off please": "toggle_flashlight_off",
}


@pytest.fixture(scope="module")
def report() -> dict:
    gates = load_gates()
    probe = [item for path in PROBES for item in json.loads(path.read_text(encoding="utf-8"))["items"]]
    rows = measure_rows(
        Encoder(),
        gates,
        load_phrase_intents(),
        json.loads(NON_CALENDAR_CORPUS.read_text(encoding="utf-8")),
        probe,
    )
    return summarise(rows, gates)


def _describe(rows: list[dict]) -> str:
    return "\n".join(f"{r['confidence']:.3f} {r['label']} -> {r['top1']} | {r['text']}" for r in rows)


def test_leave_one_out_fast_path_hits_have_correct_label(report: dict) -> None:
    new_wrong = [r for r in report["wrong_label_hits"] if ROUTE_HANDLED_LOO.get(r["text"]) != r["top1"]]
    assert not new_wrong, _describe(new_wrong)


def test_probe_fast_path_hits_have_no_new_wrong_label(report: dict) -> None:
    new_wrong = [r for r in report["probe_wrong_label_hits"] if KNOWN_PROBE_RESIDUALS.get(r["text"]) != r["top1"]]
    assert not new_wrong, _describe(new_wrong)
