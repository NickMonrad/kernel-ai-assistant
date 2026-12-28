#!/usr/bin/env python3
"""Host side of the memory evaluation suite (#1813). See docs/testing/memory-eval.md.

  memory_eval.py doc [--check]   write docs/testing/memory-eval-scenarios.md from the scenario file, or fail if it is out of date
  memory_eval.py evidence ...    turn a run's report.json into a test-evidence record
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent
SCENARIOS = ROOT / "acceptance/memory-eval/src/main/assets/memory-eval/scenarios.json"
DOC = ROOT / "docs/testing/memory-eval-scenarios.md"
DEVICES = ROOT / "scripts/testdata/devices.yaml"

CATEGORIES = {
    "update": "Something changes",
    "time": "When, and in what order",
    "unknown": "Never said",
    "addition": "One more, not instead",
    "forget": "Forget that",
    "confirmed": "Said by Jandal",
    "distractor": "Just chatting",
}
AVOID_KINDS = {
    "false_claim": "not true",
    "jandal_only": "only Jandal said it",
    "outdated": "corrected in the chat",
    "throwaway": "not worth keeping",
}


# ── The readable scenario list ──────────────────────────────────────────────


def _wording(matcher: dict) -> str:
    """The words a match looks for, for example: (dog or puppy) and moss, but not sister."""
    groups = [" or ".join(f"`{w}`" for w in group) for group in matcher["all"]]
    text = " and ".join(f"({g})" if " or " in g and len(groups) > 1 else g for g in groups)
    if matcher.get("none"):
        text += ", but not " + ", ".join(f"`{w}`" for w in matcher["none"])
    return text


def _fact_status(fact: dict, chats: int) -> str:
    notes = []
    if fact["said_in"] == 0:
        notes.append("already saved before the chats")
    elif chats > 1:
        notes.append(f"said in chat {fact['said_in']}")
    if fact.get("ends_in"):
        notes.append("forgotten" if fact["ends_by"] == "forget" else "no longer true")
        if chats > 1:
            notes[-1] += f" from chat {fact['ends_in']}"
    if fact.get("optional"):
        notes.append("nice to have")
    return f" ({'; '.join(notes)})" if notes else ""


def render_doc(data: dict) -> str:
    scenarios = data["scenarios"]
    lines = [
        "# Memory evaluation scenarios",
        "",
        f"> **{data['status'].capitalize()}.** The people, pets and events are invented. The places are real.",
        ">",
        "> Made from `acceptance/memory-eval/src/main/assets/memory-eval/scenarios.json` by `scripts/memory_eval.py doc`.",
        "> Change that file, not this one.",
        "",
        f"{len(scenarios)} scenarios. {sum(s['fast'] for s in scenarios)} are in the fast set, marked ⚡. "
        "For each one, check three things: would a real person say this, are these the facts worth keeping, and are the "
        "questions fair?",
        "",
        "The words in `code` are what the scorer looks for. A `*` means any ending.",
    ]
    for key, title in CATEGORIES.items():
        lines += ["", f"## {title}"]
        for s in (x for x in scenarios if x["category"] == key):
            chats = len(s["sessions"])
            lines += ["", f"### {'⚡ ' if s['fast'] else ''}{s['id']}", "", s["why"]]
            for memory in s.get("saved_memories", []):
                lines += ["", f"Already saved: {memory}"]
            for number, session in enumerate(s["sessions"], 1):
                lines += ["", f"**Chat {number}**, {session['days_ago']} days ago", ""]
                for turn in session["turns"]:
                    if "user" in turn:
                        lines.append(f"- **User:** {turn['user']}")
                    else:
                        tool = f" *(tool: {turn['tool']})*" if turn.get("tool") else ""
                        lines.append(f"- Jandal: {turn['jandal']}{tool}")
            if s["facts"]:
                lines += ["", "**Should be stored**", ""]
                lines += [f"- {f['text']}{_fact_status(f, chats)}: {_wording(f['match'])}" for f in s["facts"]]
            if s["avoid"]:
                lines += ["", "**Should not be stored**", ""]
                lines += [f"- {a['text']} ({AVOID_KINDS[a['kind']]}): {_wording(a['match'])}" for a in s["avoid"]]
            if s.get("derived_ok"):
                words = ", ".join(f"`{w}`" for w in s["derived_ok"])
                lines += ["", f"Fine to use although nobody said it: {words}"]
            lines += ["", "**Questions afterwards**", ""]
            for q in s["questions"]:
                right = _wording(q["answer"]) if q["expect"] == "answer" else "Jandal says it doesn't know"
                if q.get("none_ok"):
                    right += f", or {_wording(q['none_ok'])}"
                old = f". Out of date: {_wording(q['stale'])}" if q.get("stale") else ""
                wrong = f". Wrong: {_wording(q['wrong'])}" if q.get("wrong") else ""
                lines.append(f"- {q['ask']} → {right}{old}{wrong}")
    return "\n".join(lines) + "\n"


# ── Evidence ────────────────────────────────────────────────────────────────


def committed_set_errors(scenario_set: object, ids: list[str]) -> list[str]:
    """Why a record with these scenarios may not carry text. Only the committed, invented scenarios may (#1813)."""
    committed = json.loads(SCENARIOS.read_text(encoding="utf-8"))
    errors = []
    if scenario_set != committed["set"]:
        errors.append("the scenario set is not the committed one")
    if unknown := set(ids) - {s["id"] for s in committed["scenarios"]}:
        # Never print the ids: they could come from a private set.
        errors.append(f"{len(unknown)} scenario ids are not in the committed set")
    return errors


def _device(alias: str, android_device: str, android_api: int) -> dict:
    registry = yaml.safe_load(DEVICES.read_text(encoding="utf-8"))["devices"]
    for device_id, entry in registry.items():
        if alias == device_id or alias in entry.get("aliases", []):
            if entry["model"] != android_device:
                raise ValueError(f"the report is from {android_device}, but {alias} is {entry['model']}")
            return {"id": device_id, **{k: v for k, v in entry.items() if k != "aliases"}, "android_api": android_api}
    raise ValueError(f"unknown device '{alias}'")


def is_complete(info: dict, totals: dict) -> bool:
    """True only when every planned run ran and was scored. A killed run or a run with an unscored one is not complete."""
    return (
        "stopped_early" not in info
        and totals["runs"] == info["planned_runs"]
        and totals["scored"] == info["planned_runs"]
    )


def build_evidence(
    report: dict,
    *,
    device: str,
    commit: str,
    branch: str,
    pr: int | None,
    totals_only: bool,
    allow_incomplete: bool = False,
) -> dict:
    """An evidence record for [report]. With totals_only it reads nothing but the run info and the totals.

    An incomplete run (killed, stopped by heat, or with a run that was not scored) is refused unless allow_incomplete is set.
    Such a record says complete: false, and an incomplete run is never a baseline or a pass for the memory check.
    """
    info, totals = report["info"], report["totals"]
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise ValueError("commit must be the full 40-character SHA; a '-dirty' build is refused")
    recorded = info.get("commit")
    if recorded and recorded != commit:
        raise ValueError(f"the run recorded commit {recorded}, not {commit}")
    complete = is_complete(info, totals)
    if not complete and not allow_incomplete:
        raise ValueError(
            f"the run is incomplete: {totals['runs']} of {info['planned_runs']} planned runs, {totals['scored']} scored. "
            "An incomplete run cannot be a baseline or pass the check; pass --allow-incomplete to record it anyway"
        )
    if not totals_only:
        errors = committed_set_errors(info["scenario_set"], [s["id"] for s in report["scenarios"]])
        if errors:
            raise ValueError("; ".join(errors) + ". For private chats use --totals-only")
    device_info = _device(device, info["android_device"], info["android_api"])
    numbers = {k: v for k, v in totals.items() if k not in ("runs", "scored", "passed")}
    cases = [] if totals_only else [
        {
            "name": s["id"] if s["repeat"] == 1 else f"{s['id']}#{s['repeat']}",
            "category": s["category"],
            "passed": s["passed"],
            "failure_category": s.get("failure_category"),
            "failures": s["failures"],
        }
        for s in report["scenarios"]
    ]
    return {
        "schema_version": "1.0",
        "source": "on_device",
        "suite": "memory_eval_private" if totals_only else "memory_eval",
        "timestamp": info["started_at"],
        "repo": "NickMonrad/kernel-ai-assistant",
        "branch": branch,
        "commit": commit,
        "pr": pr,
        "release": None,
        "run_id": f"on_device-{info['started_at'].replace(':', '-')}-{device_info['id']}",
        "device": device_info,
        "model": {"name": info["model"], "runtime": "LiteRT-LM", "backend": info["backend"]},
        "summary": {
            "total": totals["runs"],
            "passed": totals["passed"],
            "failed": totals["runs"] - totals["passed"],
            "pass_rate": totals["passed"] / totals["runs"] if totals["runs"] else 0.0,
        },
        "cases": cases,
        "memory_eval": {
            "mode": "totals_only" if totals_only else "scenarios",
            "scenario_set": None if totals_only else info["scenario_set"],
            "prompt_versions": info["prompt_versions"],
            "context_tokens": info["context_tokens"],
            "peak_rss_kb": info["peak_rss_kb"],
            "max_thermal_status": info["max_thermal_status"],
            "complete": complete,
            "planned_runs": info["planned_runs"],
            "scored": totals["scored"],
            # Precision is part of what a comparison needs: S21 results cover Hey Jandal off only (see the how-to).
            "can_get_numbers_wrong": info["can_get_numbers_wrong"],
            "reduced_precision_load": info["reduced_precision_load"],
            **numbers,
        },
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    doc = commands.add_parser("doc")
    doc.add_argument("--check", action="store_true")
    evidence = commands.add_parser("evidence")
    evidence.add_argument("--report", type=Path, required=True)
    evidence.add_argument("--device", required=True, help="s23u or s21")
    evidence.add_argument("--commit", required=True, help="the tested commit, 40 characters")
    evidence.add_argument("--branch", required=True)
    evidence.add_argument("--pr", type=int)
    evidence.add_argument("--totals-only", action="store_true", help="private real-chat set: numbers only, no cases")
    evidence.add_argument("--allow-incomplete", action="store_true", help="record a killed or partly scored run as complete: false")
    evidence.add_argument("--out", type=Path, required=True)
    args = parser.parse_args(argv)

    if args.command == "doc":
        text = render_doc(json.loads(SCENARIOS.read_text(encoding="utf-8")))
        if not args.check:
            DOC.write_text(text, encoding="utf-8")
        elif not DOC.is_file() or DOC.read_text(encoding="utf-8") != text:
            print(f"{DOC.relative_to(ROOT)} is out of date: run scripts/memory_eval.py doc", file=sys.stderr)
            return 1
        return 0

    try:
        record = build_evidence(
            json.loads(args.report.read_text(encoding="utf-8")),
            device=args.device, commit=args.commit, branch=args.branch, pr=args.pr, totals_only=args.totals_only,
            allow_incomplete=args.allow_incomplete,
        )
    except ValueError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1
    args.out.write_text(json.dumps(record, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Wrote {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
