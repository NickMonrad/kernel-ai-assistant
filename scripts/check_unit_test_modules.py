#!/usr/bin/env python3
"""Fail CI when a Gradle module that has unit tests is missing from the unit-test step (#2706 item 1).

A module counts when it is included in settings.gradle.kts and has a `src/test` directory. Each one must appear as
`:<module>:testDebugUnitTest` in the workflow file, so a new module with tests cannot be skipped silently.
"""

import argparse
import pathlib
import re
import sys

INCLUDE_RE = re.compile(r'include\(\s*"(:[^"]+)"\s*\)')


def included_modules(settings_text):
    return [m.group(1) for m in INCLUDE_RE.finditer(settings_text)]


def modules_with_unit_tests(root, settings_text):
    return [m for m in included_modules(settings_text) if (root / m[1:].replace(":", "/") / "src" / "test").is_dir()]


def missing_from_workflow(modules, workflow_text):
    return [m for m in modules if f"{m}:testDebugUnitTest" not in workflow_text]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", default=".", help="repository root")
    parser.add_argument("--workflow", default=".github/workflows/ci.yml")
    args = parser.parse_args(argv)
    root = pathlib.Path(args.root)
    settings = (root / "settings.gradle.kts").read_text(encoding="utf-8")
    workflow = (root / args.workflow).read_text(encoding="utf-8")
    modules = modules_with_unit_tests(root, settings)
    missing = missing_from_workflow(modules, workflow)
    if missing:
        print("Modules with src/test that the unit-test step does not run:")
        for m in missing:
            print(f"  {m}: add {m}:testDebugUnitTest to the Unit tests step in {args.workflow}")
        return 1
    print(f"unit-test coverage OK: {len(modules)} modules with src/test are in the unit-test step")
    return 0


if __name__ == "__main__":
    sys.exit(main())
