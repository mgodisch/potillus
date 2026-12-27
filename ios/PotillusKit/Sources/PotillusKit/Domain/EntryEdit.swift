// vim: set et ts=4:
// =============================================================================
// Libellus Potionis - Privacy-Friendly Alcohol Tracker
// Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
// =============================================================================
//
// This program is free software: you can redistribute it and/or modify it under
// the terms of the GNU General Public License as published by the Free Software
// Foundation, either version 3 of the License, or (at your option) any later
// version.
//
// This program is distributed in the hope that it will be useful, but WITHOUT
// ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
// FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
// details.
//
// You should have received a copy of the GNU General Public License along with
// this program.  If not, see <https://www.gnu.org/licenses/>.
//
// In addition, as permitted by section 7 of the GNU General Public License,
// this program may carry additional permissions; any such permissions that
// apply to it are stated in the accompanying COPYING.md file.
//
// =============================================================================

import Foundation

// =============================================================================
// EntryEdit.swift – what saving the edit sheet does to a stored entry
// =============================================================================
//
// THE PROBLEM THIS SOLVES
//   A `ConsumptionEntry` is a snapshot: drink name, alcohol content and grams
//   are copied from the drink at log time, so that editing the drink later does
//   not rewrite history. The edit sheet, however, works with the drink
//   CATALOGUE — its picker lists the current definitions — and the Today and
//   Calendar screens used to copy name and alcohol content from whatever
//   definition the picker held. Changing only the note of a three-month-old
//   beer therefore re-stamped it with the beer's current strength, and its
//   grams moved with it.
//
//   The sheet also composes the reading from a date and an hour:minute pair, so
//   an untouched reading came back with its seconds and milliseconds cut off.
//   That alone moved the entry's timestamp, and with it the MERGE duplicate key
//   of `BackupImporter`: an older backup merged after such an edit brought the
//   entry in twice.
//
// THE RULE
//   An edit changes what the user changed, and nothing else:
//     - same drink as before  → name, alcohol content and (for an unchanged
//                               volume) grams stay as recorded;
//     - another drink chosen  → the entry takes that drink's current snapshot,
//                               exactly as a new entry would;
//     - reading left alone    → the recorded timestamp stays, to the millisecond.
//
// Android carries the same function under the same name (`EntryEdit.apply` in
// the domain package), so both platforms' screens call one definition each.
// =============================================================================

public enum EntryEdit {

    private static let millisPerMinute: Int64 = 60_000

    /// The alcohol content an edit of `entry` works with when `drink` is picked.
    ///
    /// The entry's own recorded value while the drink is the one it was logged
    /// with; the drink's current value once the user picked another. The sheet's
    /// gram preview uses this too, so the preview shows what will be saved.
    ///
    /// - Parameters:
    ///   - entry: The entry being edited, or `nil` for a new entry, which always
    ///     takes the drink's value.
    ///   - drink: The drink the sheet's picker holds.
    public static func alcoholPercent(entry: ConsumptionEntry?, drink: DrinkDefinition) -> Double {
        if let entry, entry.drinkId == drink.id { return entry.alcoholPercent }
        return drink.alcoholPercent
    }

    /// `entry` as the sheet's save turns it into, following the rule in the
    /// file header.
    ///
    /// - Parameters:
    ///   - entry: The stored entry being edited.
    ///   - drink: The drink the sheet's picker holds on save.
    ///   - volumeMl: The volume field.
    ///   - timestampMillis: The instant the sheet composed (minute precision).
    ///   - utcOffsetSeconds: The frame the sheet composed it in.
    ///   - note: The note field as the sheet hands it over.
    public static func apply(
        _ entry: ConsumptionEntry,
        drink: DrinkDefinition,
        volumeMl: Int,
        timestampMillis: Int64,
        utcOffsetSeconds: Int,
        note: String
    ) -> ConsumptionEntry {
        let sameDrink = entry.drinkId == drink.id
        let percent = alcoholPercent(entry: entry, drink: drink)
        var edited = entry
        edited.drinkId = drink.id
        edited.drinkName = sameDrink ? entry.drinkName : drink.name
        edited.volumeMl = volumeMl
        edited.alcoholPercent = percent
        // The stored grams are kept verbatim where nothing they derive from
        // changed: an entry imported from a backup may carry a value that is
        // within the reader's 0.1 g tolerance of the formula, not equal to it.
        if !(sameDrink && volumeMl == entry.volumeMl) {
            edited.gramsAlcohol = AlcoholCalculator.calculateGrams(
                volumeMl: volumeMl, alcoholPercent: percent
            )
        }
        // The sheet shows the recorded reading truncated to the minute and, left
        // alone, composes exactly that truncation in the recorded frame. Seeing
        // it come back means the user did not touch date or time.
        let readingUntouched = utcOffsetSeconds == entry.utcOffsetSeconds
            && timestampMillis == minuteFloor(entry.timestampMillis, utcOffsetSeconds: entry.utcOffsetSeconds)
        if !readingUntouched { edited.timestampMillis = timestampMillis }
        edited.utcOffsetSeconds = utcOffsetSeconds
        edited.note = note
        return edited
    }

    /// `timestampMillis` truncated to the start of its minute AS READ in the
    /// frame `utcOffsetSeconds` — the instant the sheet composes from the
    /// hour:minute it displays.
    ///
    /// Truncating the wall-clock value rather than the UTC value keeps this
    /// right for any offset, including historical ones that are not whole
    /// minutes. The remainder is made non-negative by hand because Swift's `%`
    /// keeps the dividend's sign, which would be wrong before 1970.
    private static func minuteFloor(_ timestampMillis: Int64, utcOffsetSeconds: Int) -> Int64 {
        let wallClock = timestampMillis + Int64(utcOffsetSeconds) * 1_000
        let remainder = ((wallClock % millisPerMinute) + millisPerMinute) % millisPerMinute
        return timestampMillis - remainder
    }
}
