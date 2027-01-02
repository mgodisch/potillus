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
keep-unchanged-screenshots.py -- restore screenshots that differ invisibly from git's.

WHY
    Two runs of `make screenshots-ios` on the same code do not give the same files.
    iOS draws the glass behind the toolbar buttons itself, and the result varies from
    run to run, in about 9 of 168 images by at most 2 of 255 levels in a few hundred
    pixels. Nobody can see that, but `git status` lists the files, and a real change
    would be hard to find among them.

WHAT IT DOES
    It compares every PNG below the given directory with the version in git's INDEX.
    If no channel of any pixel differs by more than TOLERANCE, the file gets the bytes
    from the index back. All other images stay as they were captured, as do new ones.

    The index is what `git status` compares the working tree with. It holds the
    committed version, or the one that `git add` has put there since.

LIMITS
    A deliberate change of at most TOLERANCE levels is undone as well. Should a color
    ever change by so little, delete the images from the index first
    (`git rm --cached`), or the old ones come back.

USAGE
    tools/keep-unchanged-screenshots.py <directory>

EXIT
    0 also outside a git checkout, where there is nothing to compare with. 1 if the
    directory is missing or an image cannot be read.
"""

import io
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageChops

from potillus_repo import repo_root

NAME = "keep-unchanged-screenshots"

# The largest difference per color channel, on a scale of 0 to 255, that counts as
# unchanged. Measured: 1 in the toolbar of "Today", 2 in that of the settings.
TOLERANCE = 2


def indexed_version(root, path):
    """The bytes of `path` in git's index, or None if the index does not have it.

    `:<path>` names the index entry. The path is relative to the repository root, and
    git wants forward slashes, hence as_posix().
    """
    result = subprocess.run(
        ["git", "cat-file", "blob", f":{path.relative_to(root).as_posix()}"],
        cwd=root,
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    return result.stdout if result.returncode == 0 else None


def looks_the_same(old, new):
    """Whether two PNG files, given as bytes, differ by at most TOLERANCE."""
    with Image.open(io.BytesIO(old)) as a, Image.open(io.BytesIO(new)) as b:
        if a.size != b.size or a.mode != b.mode:
            return False
        # getextrema() gives one (min, max) pair per channel, but a bare pair for an
        # image with a single channel. Converting to RGBA first makes it four pairs.
        difference = ImageChops.difference(a.convert("RGBA"), b.convert("RGBA"))
        return all(high <= TOLERANCE for _, high in difference.getextrema())


def main():
    if len(sys.argv) != 2:
        print(f"usage: {NAME}.py <directory>", file=sys.stderr)
        return 1
    root = repo_root()
    directory = (root / sys.argv[1]).resolve()
    if not directory.is_dir():
        print(f"{NAME}: no such directory: {directory}", file=sys.stderr)
        return 1

    restored = 0
    changed = []
    for path in sorted(directory.rglob("*.png")):
        old = indexed_version(root, path)
        new = path.read_bytes()
        if old == new:
            continue
        name = path.relative_to(directory)
        if old is None:
            changed.append(f"{name} (not in git)")
            continue
        try:
            same = looks_the_same(old, new)
        except OSError as error:
            print(f"{NAME}: cannot read {name}: {error}", file=sys.stderr)
            return 1
        if same:
            path.write_bytes(old)
            restored += 1
        else:
            changed.append(str(name))

    print(f"{NAME}: {restored} image(s) restored, {len(changed)} changed")
    for name in changed:
        print(f"{NAME}: changed {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
