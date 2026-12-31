#!/usr/bin/env python3
# vim: set et ts=4:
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
#
# =============================================================================
"""check-comment-history.py — a comment explains the code, not its past.

WHY THIS EXISTS
    A comment that tells who found a defect, in which round, and what the line
    looked like before is read by everyone who opens the file and helps none of
    them.  It ages as well: the next change makes half of it untrue, and nobody
    notices, because no compiler reads it.  git blame and CHANGELOG.md keep that
    story, and they keep it correctly.

    What a comment must keep is the REASON.  "Filled here, because a file written
    before the column existed lacks it" warns the next reader; "found in the
    0.84.0 QA round" does not.  A version number is fine where it says what data
    in the field looks like: a migration, an old backup, a repair of entries that
    an earlier version wrote.

WHAT IT CHECKS
    Three phrasings that have no use but the story, in every source, build and
    tool file:

      * a QA round, a QA fix, a QA regression;
      * a version tied to a review, a round, a pass or a fix, as in "the 1.2.3
        review";
      * a numbered patch, as in "patch -59".

    It reads whole lines rather than parsing comments out of a dozen languages: a
    string literal with one of these phrases deserves the same look.

WHAT IT DOES NOT CHECK
    Whether a comment looks back in other words ("used to", "until then").  Those
    have legitimate uses, and a check that cries wolf gets switched off.  Markdown
    is left alone too: CHANGELOG.md is the place for the story.

WHICH FILES ARE CONSIDERED
    What git tracks, plus new files that are not in the index yet: those are the
    ones under review.  What .gitignore names is left out, because scratch
    directories, build output and vendored gems are not the project's comments.
    Outside a git checkout (an exported tarball, say) the tool walks the tree and
    skips the directories in SKIP_DIRS.

USAGE
    python3 tools/check-comment-history.py

    Exit status: 0 = clean, 1 = at least one line tells the story.
"""

import os
import re
import subprocess
import sys

from potillus_repo import repo_root

# Each pattern with the words the report uses for it.
PATTERNS = (
    (
        re.compile(r"\bQA (?:round|fix|regression)s?\b|\d\.\d+\.\d+ QA\b"),
        "names a QA round",
    ),
    (
        re.compile(
            r"\bv?\d+\.\d+\.\d+ (?:[\w-]+ ){0,2}(?:round|review|pass|audit|fix)\b"
        ),
        "ties a version to a review",
    ),
    (re.compile(r"\b[Pp]atch -\d+\b"), "names a numbered patch"),
)

# The file types that carry comments. Anything else is data, prose or a binary.
SUFFIXES = (
    ".kt", ".kts", ".swift", ".py", ".sh", ".mk", ".xml", ".html", ".yml",
    ".yaml", ".toml", ".properties", ".pro",
)
BASENAMES = {
    "Makefile", "Fastfile", "Appfile", "Snapfile", "Screengrabfile", ".gitignore",
    ".editorconfig",
}

# Build output, checked-out dependencies and generated documents. Used only where
# git cannot answer; see walked_files().
SKIP_DIRS = {
    ".git", ".gradle", ".build", ".vendor", ".kotlin", "build", "DerivedData",
    "raw", "Resources", "__pycache__",
}

# These two have to spell the phrases out: this file to describe them, the other
# because it bans the same ones from the badge answers.
EXEMPT = {"tools/check-comment-history.py", "tools/check-bestpractices-levels.py"}


def git_files(root):
    """Every tracked or new, not ignored file, relative to `root`.

    `--others --exclude-standard` adds the files that are not in the index yet and
    leaves the matching of .gitignore to git. Empty outside a checkout, or without
    git.
    """
    try:
        result = subprocess.run(
            [
                "git", "-C", root, "ls-files", "-z",
                "--cached", "--others", "--exclude-standard",
            ],
            capture_output=True, check=True,
        )
    except (OSError, subprocess.CalledProcessError):
        return []
    return [name for name in result.stdout.decode("utf-8").split("\0") if name]


def walked_files(root):
    """Fallback for a tree that is not a git checkout."""
    for directory, subdirs, names in os.walk(root):
        subdirs[:] = [d for d in subdirs if d not in SKIP_DIRS]
        for name in names:
            path = os.path.relpath(os.path.join(directory, name), root)
            yield path.replace(os.sep, "/")


def files(root):
    """Yields the repository-relative path of every file to read, sorted.

    A name without a readable file behind it is passed over: git lists a file that
    was deleted but not yet committed, and a symbolic link can point nowhere.
    """
    for path in sorted(set(git_files(root) or walked_files(root))):
        name = os.path.basename(path)
        if name not in BASENAMES and not name.endswith(SUFFIXES):
            continue
        if path not in EXEMPT and os.path.isfile(os.path.join(root, path)):
            yield path


def main():
    root = str(repo_root())
    problems = count = 0
    for path in files(root):
        count += 1
        with open(os.path.join(root, path), encoding="utf-8") as handle:
            for number, line in enumerate(handle, 1):
                for pattern, reason in PATTERNS:
                    match = pattern.search(line)
                    if match:
                        problems += 1
                        print(
                            f"{path}:{number}: {reason}: {match.group(0)!r}",
                            file=sys.stderr,
                        )
    if problems:
        print(
            f"check-comment-history: {problems} line(s) tell the story of a change; "
            "say why the code is as it is, and leave the story to CHANGELOG.md.",
            file=sys.stderr,
        )
        return 1
    print(f"check-comment-history: OK ({count} files)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
