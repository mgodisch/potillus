#!/usr/bin/env python3
# vim: set et ts=4:
# =============================================================================
# Libellus Potionis - Privacy-Friendly Alcohol Tracker
# Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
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
#

# =============================================================================
# Fails if a view holds a user-facing string literal that is not routed through
# `Loc.string`. Path (A) — the in-app language picker — only works if EVERY such
# string is looked up against the chosen locale; a stray `Text("New label")` would
# silently show in the system language, and only in that one spot, which is the
# confusing half-translated screen this whole mechanism exists to prevent. The scan
# covers the display calls below plus alert/confirmationDialog titles and the
# accessibilityLabel/Hint/Value strings a screen reader speaks, and is multiline so
# a title on the line after `.alert(` is caught too.
#
# It also fails if a literal passed to `Loc.string` is no key of the String
# Catalog. The lookup does not complain about an unknown key, it returns the key,
# so the text appears in English in all languages. One character is enough: two
# sentences in the settings had a straight apostrophe where their keys have a
# typographic one.
#
# WHAT IS ALLOWED
#   - `Loc.string("...")`            the routed form
#   - the app's proper name          "Libellus Potionis"
#   - pure interpolation / numbers   "\(x)", "%lld", "5 ml"
#   - systemImage / SF Symbol names  never user-visible
#   - the startup failure view       renders before the locale exists (see its note)
# =============================================================================

import re
import sys
from pathlib import Path

from potillus_repo import repo_root

ROOT = repo_root()
VIEWS = sorted((ROOT / "ios" / "Potillus").glob("*.swift"))

CALLS = (
    r"(?:Text|Label|Button|Toggle|navigationTitle|Section|ContentUnavailableView"
    r"|Picker|LabeledContent|TextField|DatePicker|Stepper"
    # Modifiers whose first argument is user-facing but which the earlier version
    # of this linter missed: alert and dialog titles and the accessibility strings
    # a screen reader speaks. They are matched here so a raw literal in any of them
    # fails the build, the same as a stray Text("…").
    r"|alert|confirmationDialog|accessibilityLabel|accessibilityHint|accessibilityValue)"
)
# DOTALL so the `\s*` between the call's `(` and its first `"` may span lines: an
# `.alert(\n    "Title")` is as much a raw literal as a single-line one, and the
# per-line scan this replaced could not see it. Line numbers are recovered from the
# match offset in offenders().
LITERAL = re.compile(CALLS + r'\(\s*"([^"]+)"', re.DOTALL)

# The TERNARY shape, `call(cond ? "A" : "B" …)`: both branches are user-facing
# strings at runtime, but the quote sits after the condition, so LITERAL cannot
# see them — the hole through which the drink editor's raw ternary title slipped
# (0.84.0 QA round). Branches may be `+`-concatenations; the runtime string is
# the join. `Loc.string(cond ? "A" : "B", …)` matches too and is then excused by
# the same Loc-window check LITERAL's matches go through.
QUOTED_CONCAT = r'"[^"]*"(?:\s*\+\s*"[^"]*")*'
TERNARY = re.compile(
    CALLS + r'\(\s*[^"()?]*?\?\s*(' + QUOTED_CONCAT + r')\s*:\s*('
    + QUOTED_CONCAT + r')'
)


def join_concat(fragment):
    """The runtime string of a `"…" + "…"` sequence: the quoted parts, joined."""
    return "".join(re.findall(r'"([^"]*)"', fragment))

# Whole files that are English BY DESIGN, and are therefore not scanned.
#
#   Localization.swift  the lookup itself: its literals ARE the keys.
#   AboutScreen.swift   an English legal document. Its body is the GPL notice and
#                       the App Store Distribution Exception, verbatim; license
#                       text is a legal artifact, and a translated license is not
#                       the license. Once the prose is fixed English, translating
#                       the headings AROUND it would give a screen that switches
#                       language halfway down — so the chapter titles ("License",
#                       "Open-source components"), the "Version" row and the
#                       screen's own navigation title are English too. The
#                       OVERFLOW-MENU entry that leads there IS localised, in
#                       AppOverflowMenu.swift, which this linter still scans.
#                       Android states the same rule in AboutScreen.kt's header.
UNLOCALISED_VIEWS = {
    "Localization.swift",
    "AboutScreen.swift",
}

ALLOWED_EXACT = {
    "Libellus Potionis",                       # proper noun
    "Libellus Potionis could not start",       # pre-locale failure view (documented)
    "Libellus Potionis is locked",             # cover, localised via Loc elsewhere
    "GRDB.swift",                              # proper noun: the dependency's name
}
# (An unused `NEUTRAL` one-regex variant of is_pure_interpolation was removed in
# the 0.84.0 QA round: its character class contained `a-zA-Z`, so it classified
# every pure-word literal as neutral. Nothing consulted it — the live filter is
# is_pure_interpolation below — but a future caller would have inherited the
# hole.)

# Units that carry no translation: they are the same token in every language this
# app ships. A string that is only interpolation plus these is language-neutral.
NEUTRAL_UNITS = ("ml", "g", "%", "‰")  # ‰ = permille, universal like %


def is_pure_interpolation(text):
    """True when nothing translatable survives once interpolations and units go.

    `"\\(x) ml"` leaves `" ml"`, which is a bare unit — neutral. `"\\(x) is used
    by"` leaves `" is used by"`, which is words — not neutral. The catalogue marks
    the neutral ones `shouldTranslate=false`; this mirrors that so the linter and
    the catalogue agree on which literals need no lookup.
    """
    stripped = re.sub(r"\\\((?:[^()]|\([^()]*\))*\)", "", text)
    for unit in NEUTRAL_UNITS:
        stripped = stripped.replace(unit, "")
    # The en dash joins two interpolated dates ("from – to"); like the middle
    # dot it is a language-neutral joiner, not a word (0.84.0 QA round, found
    # when the ternary scan first saw that literal).
    return re.fullmatch(r"[\d %lld@\$/·.\s–]*", stripped) is not None


def offenders():
    problems = []
    for path in VIEWS:
        if path.name in UNLOCALISED_VIEWS:
            continue
        source = path.read_text(encoding="utf-8")
        for match in LITERAL.finditer(source):
            start = match.start()
            # Already routed if this call wraps a Loc.string(...): then the first
            # character after the `(` is `L`, not `"`, so LITERAL cannot match in
            # the first place. The window check remains a belt-and-braces guard.
            if "Loc.string(" in source[max(0, start - 12):start + 30]:
                continue
            literal = match.group(1)
            if literal in ALLOWED_EXACT:
                continue
            if is_pure_interpolation(literal):
                continue
            line = source.count("\n", 0, start) + 1
            problems.append(
                f"{path.name}:{line}: raw literal {literal!r} — route it through Loc.string"
            )
        # The ternary shape: same excusals, applied to each branch's runtime
        # string. A `Loc.string(cond ? … : …)` match is excused by the window
        # check — here the call NAME itself is the window's "Loc.string(".
        for match in TERNARY.finditer(source):
            start = match.start()
            if "Loc.string(" in source[max(0, start - 12):start + 30]:
                continue
            for fragment in (match.group(1), match.group(2)):
                literal = join_concat(fragment)
                if not literal or literal in ALLOWED_EXACT:
                    continue
                if is_pure_interpolation(literal):
                    continue
                line = source.count("\n", 0, start) + 1
                problems.append(
                    f"{path.name}:{line}: raw literal {literal!r} in a ternary — "
                    "route it through Loc.string"
                )
    return problems


def plural_placeholder_problems():
    """Every plural form must carry the same %lld placeholders as its English other.

    A harvested plural form with a dropped or added placeholder would crash or
    mis-format at runtime, and only in the language and count that triggers that
    form — the hardest kind of bug to see. This reads the built catalogue and
    fails if any form disagrees with its English `other`.
    """
    import json
    catalogue = ROOT / "ios" / "Potillus" / "Localizable.xcstrings"
    if not catalogue.exists():
        return []
    strings = json.loads(catalogue.read_text(encoding="utf-8"))["strings"]
    problems = []
    for key, entry in strings.items():
        # A String Catalog entry may legitimately carry no `localizations` key at
        # all — e.g. one marked `shouldTranslate: false`, or a freshly harvested key
        # Xcode has not localized yet. Treat that as "no plurals to check" rather
        # than crashing the whole run on a KeyError.
        localizations = entry.get("localizations", {})
        english = localizations.get("en", {})
        plural = english.get("variations", {}).get("plural")
        if not plural:
            continue
        other = plural["other"]["stringUnit"]["value"]
        want = len(re.findall(r"%\d*\$?lld", other))
        for lang, loc in localizations.items():
            for form, unit in loc.get("variations", {}).get("plural", {}).items():
                value = unit["stringUnit"]["value"]
                got = len(re.findall(r"%\d*\$?lld", value))
                if got != want:
                    problems.append(
                        f"{key!r} [{lang}/{form}]: {got} placeholder(s), "
                        f"expected {want} — {value!r}"
                    )
    return problems


# A literal as the first argument of `Loc.string`, multi-line form first: its three
# quotes would otherwise read as an empty string followed by a quote.
ROUTED = re.compile(
    r'Loc\.string\(\s*(?:"""\n(?P<block>.*?)\n\s*"""|"(?P<line>(?:[^"\\\n]|\\.)*)")',
    re.DOTALL,
)

SWIFT_ESCAPES = {"n": "\n", "t": "\t", '"': '"', "'": "'", "\\": "\\"}


def swift_value(match):
    """The runtime value of the literal ROUTED found, or None if it interpolates."""
    if match["line"] is not None:
        text = match["line"]
    else:
        lines = match["block"].split("\n")
        indent = min(len(line) - len(line.lstrip()) for line in lines if line.strip())
        # A backslash at the end of a line joins it with the next one.
        text = "\n".join(line[indent:] for line in lines).replace("\\\n", "")
    if "\\(" in text:
        return None
    text = re.sub(r"\\u\{([0-9A-Fa-f]+)\}", lambda m: chr(int(m[1], 16)), text)
    return re.sub(r"\\(.)", lambda m: SWIFT_ESCAPES.get(m[1], m[0]), text)


def unknown_key_problems():
    """Every literal passed to `Loc.string` must be a key of the UI catalogue.

    A key that reaches `Loc.string` through a variable is out of reach here, as is
    one assembled by interpolation.
    """
    import json
    catalogue = ROOT / "ios" / "Potillus" / "Localizable.xcstrings"
    if not catalogue.exists():
        return []
    keys = json.loads(catalogue.read_text(encoding="utf-8"))["strings"]
    problems = []
    for path in VIEWS:
        source = path.read_text(encoding="utf-8")
        for match in ROUTED.finditer(source):
            value = swift_value(match)
            if value is not None and value not in keys:
                line = source.count("\n", 0, match.start()) + 1
                problems.append(f"{path.name}:{line}: {value!r} is no key of {catalogue.name}")
    return problems


def catalogue_completeness_problems():
    """Every key of every String Catalog must carry every language that catalogue
    ships.

    WHY BOTH CATALOGUES
        The app has two: `Localizable.xcstrings` for the UI, and
        `InfoPlist.xcstrings` for the strings iOS itself renders — the Face ID
        usage description above all, which appears in a system permission dialog.
        Until the 0.84.0 QA round no gate read the second one. Its content was in
        fact complete; nothing was watching, which is how the first one drifted
        would have gone unseen too. `check-l10n-parity.py` cannot cover the gap:
        it compares against Android's `strings.xml`, and an Info.plist usage
        description has no Android counterpart to compare with.

    WHAT COUNTS AS COMPLETE
        The expected set of languages is the union over ALL catalogues, not over
        each one separately, and no hard-coded list — so adding a language cannot
        leave this check behind. The union must be global because `InfoPlist`
        carries a single key: taken per catalogue, dropping a language from that one
        key would also drop it from the expectation, and the check would pass on the
        very file class it was added for. That is not hypothetical — it is what the
        first version of this function did, and the probe caught it.

        A key marked `shouldTranslate: false` is a language-invariant technical
        string and is skipped: that is a deliberate Xcode mechanism, not a gap.

    A missing catalogue is not a failure: a partial source drop skips it, like the
    other iOS arms of this tool.
    """
    import json
    catalogues = {}
    for relative in ("Localizable.xcstrings", "InfoPlist.xcstrings"):
        path = ROOT / "ios" / "Potillus" / relative
        if path.exists():
            catalogues[relative] = json.loads(path.read_text(encoding="utf-8"))["strings"]

    languages = set()
    for strings in catalogues.values():
        for entry in strings.values():
            languages |= set(entry.get("localizations", {}).keys())

    problems = []
    for relative, strings in catalogues.items():
        for key, entry in sorted(strings.items()):
            if entry.get("shouldTranslate") is False:
                continue
            missing = languages - set(entry.get("localizations", {}).keys())
            if missing:
                problems.append(
                    f"{relative}: {key!r} is missing "
                    f"{', '.join(sorted(missing))}"
                )
    return problems


def main():
    found = offenders()
    for line in found:
        print(f"check-l10n: {line}", file=sys.stderr)
    plural_problems = plural_placeholder_problems()
    for line in plural_problems:
        print(f"check-l10n: {line}", file=sys.stderr)
    key_problems = unknown_key_problems()
    for line in key_problems:
        print(f"check-l10n: {line}", file=sys.stderr)
    completeness_problems = catalogue_completeness_problems()
    for line in completeness_problems:
        print(f"check-l10n: {line}", file=sys.stderr)
    total = (len(found) + len(plural_problems) + len(key_problems)
             + len(completeness_problems))
    if total:
        print(f"check-l10n: {len(found)} unlocalised literal(s), "
              f"{len(plural_problems)} plural placeholder problem(s), "
              f"{len(key_problems)} unknown key(s), "
              f"{len(completeness_problems)} incomplete key(s)", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
