"""Regression gate for #2256: no fast-path classifier hit at the router gate may carry the wrong label.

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

# Known wrong-label probe hits: already wrong on origin/main and not fixed by the #2256 phrase change.
# Any other wrong-label probe hit fails the test.
KNOWN_PROBE_RESIDUALS = {
    "deactivate quiet mode",  # probe_fast_path_2.json
    "play the next song",  # probe_fast_path_2.json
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
    assert report["fast_hits_wrong_label"] == 0, _describe(report["wrong_label_hits"])


def test_held_out_probe_fast_path_hits_have_no_new_wrong_label(report: dict) -> None:
    new_wrong = [r for r in report["probe_wrong_label_hits"] if r["text"] not in KNOWN_PROBE_RESIDUALS]
    assert not new_wrong, _describe(new_wrong)
