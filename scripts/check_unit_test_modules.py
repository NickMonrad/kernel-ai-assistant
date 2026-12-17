#!/usr/bin/env python3
"""Fail CI when a Gradle module that has unit tests is missing from the unit-test step (#2706 item 1).

A module counts when it is included in settings.gradle.kts and has a `src/test` directory. Each one must appear as
`:<module>:testDebugUnitTest` in the `run:` line of the workflow's `Unit tests` step. The check fails when it finds no
modules, or no `Unit tests` step with a `run:` line, so a broken check cannot pass silently.
"""

import argparse
import pathlib
import re
import sys

INCLUDE_RE = re.compile(r'include\(\s*"(:[^"]+)"\s*\)')
STEP_NAME = "- name: Unit tests"


def included_modules(settings_text):
    return [m.group(1) for m in INCLUDE_RE.finditer(settings_text)]


def modules_with_unit_tests(root, settings_text):
    return [m for m in included_modules(settings_text) if (root / m[1:].replace(":", "/") / "src" / "test").is_dir()]


def unit_test_run_line(workflow_text):
    """The `run:` line of the step named `Unit tests`, or None when the step or its run line is not found."""
    lines = workflow_text.splitlines()
    for i, line in enumerate(lines):
        if line.strip() == STEP_NAME:
            for later in lines[i + 1:]:
                if later.lstrip().startswith("- name:"):
                    return None
                if later.lstrip().startswith("run:"):
                    return later
    return None


def missing_from_workflow(modules, run_line):
    return [m for m in modules if f"{m}:testDebugUnitTest" not in run_line]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", default=".", help="repository root")
    parser.add_argument("--workflow", default=".github/workflows/ci.yml")
    args = parser.parse_args(argv)
    root = pathlib.Path(args.root)
    settings = (root / "settings.gradle.kts").read_text(encoding="utf-8")
    workflow = (root / args.workflow).read_text(encoding="utf-8")
    modules = modules_with_unit_tests(root, settings)
    if not modules:
        print("no Gradle module with src/test was found: the check cannot run")
        return 1
    run_line = unit_test_run_line(workflow)
    if run_line is None:
        print(f"no `{STEP_NAME}` step with a run: line in {args.workflow}: cannot check module coverage")
        return 1
    missing = missing_from_workflow(modules, run_line)
    if missing:
        print("Modules with src/test that the unit-test step does not run:")
        for m in missing:
            print(f"  {m}: add {m}:testDebugUnitTest to the Unit tests step in {args.workflow}")
        return 1
    print(f"unit-test coverage OK: {len(modules)} modules with src/test are in the unit-test step")
    return 0


if __name__ == "__main__":
    sys.exit(main())
