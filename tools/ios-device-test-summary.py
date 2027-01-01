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
ios-device-test-summary.py -- say how many tests of the iOS app ran, and fail if none did.

WHY
    `make device-tests-ios` has to fail if no test ran. xcodebuild fails when a test
    fails or the simulator is missing, but this project does not rely on it to notice
    an empty run. device-test-summary.py is the counterpart for Android.

WHAT IT READS
    The result bundle that `xcodebuild test -resultBundlePath <path>` writes. It is a
    directory in a format of Apple's own; `xcrun xcresulttool` turns it into JSON. The
    fields used here belong to the schema of `get test-results summary`, which
    `xcrun xcresulttool help get test-results summary` prints:

        result            "Passed", "Failed", "Skipped", "Expected Failure", "unknown"
        passedTests       integer
        failedTests       integer
        skippedTests      integer
        expectedFailures  integer, tests that failed as announced by XCTExpectFailure

    The console output is not parsed: it is meant for people, and XCTest and Swift
    Testing word their totals differently.

WHAT IT PRINTS
    One line with the totals. xcodebuild names the failed tests itself.

        ios-device-test-summary: <n> test(s): <p> passed, <f> failed, <s> skipped

    An expected failure counts as passed, as it does for xcodebuild.

USAGE
    tools/ios-device-test-summary.py <bundle>.xcresult

EXIT
    0 when at least one test ran and none failed. 1 in every other case, also when the
    bundle cannot be read or a field is missing. A later Xcode that renames a field
    therefore fails the target, and the message names the field.
"""

import json
import subprocess
import sys

NAME = "ios-device-test-summary"


def read_summary(bundle):
    """The summary of the result bundle as a dictionary.

    Raises OSError if xcrun cannot be started, CalledProcessError if it fails and
    ValueError if its output is no JSON.
    """
    command = ["xcrun", "xcresulttool", "get", "test-results", "summary", "--path", bundle]
    # stderr is not captured, so that the tool's own message reaches the log.
    output = subprocess.run(command, check=True, stdout=subprocess.PIPE).stdout
    return json.loads(output)


def main():
    if len(sys.argv) != 2:
        print(f"usage: {NAME}.py <bundle>.xcresult", file=sys.stderr)
        return 1
    bundle = sys.argv[1]

    try:
        summary = read_summary(bundle)
        passed = summary["passedTests"] + summary["expectedFailures"]
        failed = summary["failedTests"]
        skipped = summary["skippedTests"]
        result = summary["result"]
    except (OSError, subprocess.CalledProcessError, ValueError) as error:
        print(f"{NAME}: cannot read {bundle}: {error}", file=sys.stderr)
        return 1
    except KeyError as error:
        print(f"{NAME}: the summary of {bundle} has no field {error}.", file=sys.stderr)
        return 1

    print(
        f"{NAME}: {passed + failed + skipped} test(s): "
        f"{passed} passed, {failed} failed, {skipped} skipped"
    )
    if passed + failed == 0:
        print(f"{NAME}: no test has run.", file=sys.stderr)
        return 1
    # `result` covers what the counts do not show, such as a run that broke off.
    if failed or result not in ("Passed", "Expected Failure"):
        print(f"{NAME}: the result of the run is \"{result}\".", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
