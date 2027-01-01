#!/usr/bin/env python3
# vim: set et ts=4 sw=4:
# =============================================================================
# Libellus Potionis - Privacy-Friendly Alcohol Tracker
# Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
# =============================================================================
#
# This program is free software: you can redistribute it and/or modify it under
# the terms of the GNU General Public License as published by the Free Software
# Foundation, either version 3 of the License, or (at your option) any later
# version.
#
# This program is distributed in the hope that it will be useful, but WITHOUT
# ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
# FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
# details.
#
# You should have received a copy of the GNU General Public License along with
# this program.  If not, see <https://www.gnu.org/licenses/>.
#
# In addition, as permitted by section 7 of the GNU General Public License,
# this program may carry additional permissions; any such permissions that
# apply to it are stated in the accompanying COPYING.md file.
# =============================================================================

"""
device-test-summary.py -- say how many Android device tests ran, and fail if none did.

WHY
    `connectedDebugAndroidTest` prints "BUILD SUCCESSFUL" and no number. A log
    that says no more cannot tell a full run from one that skipped half of its
    tests, and after a failure the names are easier to find in one place than
    between the stack traces. On iOS xcodebuild prints both by itself.

    "BUILD SUCCESSFUL" does not even say that a test ran. The test engine of the
    Android Gradle Plugin (read in version 1.0.8) catches every exception of its
    runner, logs it and ends the run as if it were complete. If adb cannot reach the
    device, for example, the result file holds no test and Gradle succeeds.

WHAT IT READS
    The Android Gradle Plugin writes one JUnit-style XML file per device,
    `TEST-*.xml`, somewhere below app/build/outputs/androidTest-results/. The
    directory between depends on the build variant, so the files are searched for
    rather than named. Another directory can be given as the argument.

    The <testcase> elements are counted, not the totals in the <testsuite>
    attributes: the same pass that counts them also yields the names.

WHAT IT PRINTS
    One line with the totals, then one line for each failed and each skipped test:

        device-test-summary: <n> test(s): <p> passed, <f> failed, <s> skipped
        device-test-summary: FAILED  <class>.<method>
        device-test-summary: skipped <class>.<method>

EXIT
    0 when at least one test ran and none failed. 1 in every other case:

    - There is no result file, or none of the tests in it ran. Skipped tests do not
      count: a run that skips everything has checked nothing.
    - A test failed. Gradle reports most of these itself, but not a run that breaks
      off between two tests. For that the engine adds a failed entry with the name
      `testRunFailed` to the file, and only the file shows it.
    - A result file cannot be read.
"""

import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

from potillus_repo import repo_root

RESULTS = "android/app/build/outputs/androidTest-results"


def outcome(case):
    """"failed", "skipped" or "passed" for one <testcase> element.

    JUnit XML marks a test by a child element and a passed one by its absence.
    <error> is an unexpected exception and <failure> a missed assertion; for the
    reader of the log both are a failed test.
    """
    children = {child.tag for child in case}
    if children & {"failure", "error"}:
        return "failed"
    return "skipped" if "skipped" in children else "passed"


def main():
    directory = Path(sys.argv[1]) if len(sys.argv) > 1 else repo_root() / RESULTS
    files = sorted(directory.rglob("TEST-*.xml"))
    if not files:
        print(
            f"device-test-summary: no test results below {directory}; no test has run.",
            file=sys.stderr,
        )
        return 1

    names = {"passed": [], "failed": [], "skipped": []}
    for path in files:
        try:
            root = ElementTree.parse(path).getroot()
        except (ElementTree.ParseError, OSError) as error:
            print(f"device-test-summary: cannot read {path}: {error}", file=sys.stderr)
            return 1
        for case in root.iter("testcase"):
            names[outcome(case)].append(f"{case.get('classname')}.{case.get('name')}")

    print(
        f"device-test-summary: {sum(map(len, names.values()))} test(s): "
        f"{len(names['passed'])} passed, {len(names['failed'])} failed, "
        f"{len(names['skipped'])} skipped"
    )
    for name in names["failed"]:
        print(f"device-test-summary: FAILED  {name}")
    for name in names["skipped"]:
        print(f"device-test-summary: skipped {name}")
    if not names["passed"] and not names["failed"]:
        print(
            "device-test-summary: no test has run. The output of Gradle above names the cause.",
            file=sys.stderr,
        )
        return 1
    return 1 if names["failed"] else 0


if __name__ == "__main__":
    sys.exit(main())
