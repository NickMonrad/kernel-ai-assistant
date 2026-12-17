#!/usr/bin/env python3
"""List the failing unit tests in the JUnit XML reports and write them to the CI step summary (#2706 item 6).

Reads every `build/test-results/testDebugUnitTest/*.xml` under the root. Failed and errored cases are listed by
class and name, so nobody has to dig through the Gradle log. Writes to the file named by $GITHUB_STEP_SUMMARY when set,
otherwise to stdout. Always exits 0: it reports, the test step decides the build result.
"""

import argparse
import glob
import os
import pathlib
import sys
import xml.etree.ElementTree as ET

REPORT_GLOB = "**/build/test-results/testDebugUnitTest/*.xml"


def failing_cases(xml_text):
    """(classname, name, kind) for each failed or errored testcase in one JUnit XML document."""
    out = []
    root = ET.fromstring(xml_text)
    for case in root.iter("testcase"):
        for kind in ("failure", "error"):
            if case.find(kind) is not None:
                out.append((case.get("classname", ""), case.get("name", ""), kind))
                break
    return out


def summarise(root):
    failures = []
    reports = sorted(glob.glob(str(pathlib.Path(root) / REPORT_GLOB), recursive=True))
    for path in reports:
        try:
            failures += failing_cases(pathlib.Path(path).read_text(encoding="utf-8"))
        except ET.ParseError as e:
            failures.append((path, f"unreadable report: {e}", "error"))
    lines = ["## Failing unit tests", ""]
    if not failures:
        lines.append(f"None in {len(reports)} report(s).")
    else:
        lines.append(f"{len(failures)} failing test(s) in {len(reports)} report(s):")
        lines.append("")
        for classname, name, kind in failures:
            lines.append(f"- `{classname}` > {name} ({kind})")
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", default=".")
    args = parser.parse_args(argv)
    text = summarise(args.root)
    target = os.environ.get("GITHUB_STEP_SUMMARY")
    if target:
        with open(target, "a", encoding="utf-8") as f:
            f.write(text)
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
