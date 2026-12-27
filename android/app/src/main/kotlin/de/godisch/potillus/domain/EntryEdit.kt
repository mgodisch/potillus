/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026 Martin A. Godisch <martin@godisch.de>
 * =============================================================================
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more
 * details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * In addition, as permitted by section 7 of the GNU General Public License,
 * this program may carry additional permissions; any such permissions that
 * apply to it are stated in the accompanying COPYING.md file.
 *
 * =============================================================================
 */
package de.godisch.potillus.domain

import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkDefinition

// =============================================================================
// EntryEdit.kt – what saving the edit sheet does to a stored entry
// =============================================================================
//
// THE PROBLEM THIS SOLVES
//   A [ConsumptionEntry] is a snapshot: drink name, alcohol content and grams
//   are copied from the drink at log time, so that editing the drink later does
//   not rewrite history (see the KDoc of [ConsumptionEntry]). The edit sheet,
//   however, works with the drink CATALOGUE — its picker lists the current
//   definitions — and the two screens that save an edit used to copy name and
//   alcohol content from whatever definition the picker held. Changing only the
//   note of a three-month-old beer therefore re-stamped it with the beer's
//   current strength, and its grams moved with it.
//
//   The sheet also composes the reading from a date and an hour:minute pair,
//   so an untouched reading came back with its seconds and milliseconds cut
//   off. That alone moved the entry's timestamp, and with it the MERGE
//   duplicate key of [de.godisch.potillus.data.repository.IBackupRepository]:
//   an older backup merged after such an edit brought the entry in twice.
//
// THE RULE
//   An edit changes what the user changed, and nothing else:
//     - same drink as before  → name, alcohol content and (for an unchanged
//                               volume) grams stay as recorded;
//     - another drink chosen  → the entry takes that drink's current snapshot,
//                               exactly as a new entry would;
//     - reading left alone    → the recorded timestamp stays, to the millisecond.
//
// Both platforms carry this function under the same name (`EntryEdit.apply` in
// PotillusKit), so the Today and Calendar screens of each call one definition.
// =============================================================================

object EntryEdit {

    private const val MILLIS_PER_MINUTE = 60_000L

    /**
     * The alcohol content an edit of [entry] works with when [drink] is picked.
     *
     * The entry's own recorded value while the drink is the one it was logged
     * with; the drink's current value once the user picked another. The sheet's
     * gram preview uses this too, so the preview shows what will be saved.
     *
     * @param entry The entry being edited, or `null` for a new entry, which
     *              always takes the drink's value.
     * @param drink The drink the sheet's picker holds.
     */
    fun alcoholPercent(entry: ConsumptionEntry?, drink: DrinkDefinition): Double =
        if (entry != null && entry.drinkId == drink.id) entry.alcoholPercent else drink.alcoholPercent

    /**
     * [entry] as the sheet's save turns it into, following the rule in the file
     * header.
     *
     * @param entry            The stored entry being edited.
     * @param drink            The drink the sheet's picker holds on save.
     * @param volumeMl         The volume field.
     * @param timestampMillis  The instant the sheet composed (minute precision).
     * @param utcOffsetSeconds The frame the sheet composed it in.
     * @param note             The note field, already trimmed by the sheet.
     */
    fun apply(
        entry: ConsumptionEntry,
        drink: DrinkDefinition,
        volumeMl: Int,
        timestampMillis: Long,
        utcOffsetSeconds: Int,
        note: String,
    ): ConsumptionEntry {
        val sameDrink = entry.drinkId == drink.id
        val alcoholPercent = alcoholPercent(entry, drink)
        // The stored grams are kept verbatim where nothing they derive from
        // changed: an entry imported from a backup may carry a value that is
        // within the reader's 0.1 g tolerance of the formula, not equal to it.
        val gramsAlcohol = if (sameDrink && volumeMl == entry.volumeMl) {
            entry.gramsAlcohol
        } else {
            AlcoholCalculator.calculateGrams(volumeMl, alcoholPercent)
        }
        // The sheet shows the recorded reading truncated to the minute and, left
        // alone, composes exactly that truncation in the recorded frame. Seeing
        // it come back means the user did not touch date or time.
        val readingUntouched = utcOffsetSeconds == entry.utcOffsetSeconds &&
            timestampMillis == minuteFloor(entry.timestampMillis, entry.utcOffsetSeconds)
        return entry.copy(
            drinkId = drink.id,
            drinkName = if (sameDrink) entry.drinkName else drink.name,
            volumeMl = volumeMl,
            alcoholPercent = alcoholPercent,
            gramsAlcohol = gramsAlcohol,
            timestampMillis = if (readingUntouched) entry.timestampMillis else timestampMillis,
            utcOffsetSeconds = utcOffsetSeconds,
            note = note,
        )
    }

    /**
     * [timestampMillis] truncated to the start of its minute AS READ in the
     * frame [utcOffsetSeconds] — the instant the sheet composes from the
     * hour:minute it displays.
     *
     * Truncating the wall-clock value rather than the UTC value keeps this right
     * for any offset, including the historical ones that are not whole minutes.
     * [Math.floorMod] keeps it right for instants before 1970 as well.
     */
    private fun minuteFloor(timestampMillis: Long, utcOffsetSeconds: Int): Long {
        val wallClock = timestampMillis + utcOffsetSeconds * 1_000L
        return timestampMillis - Math.floorMod(wallClock, MILLIS_PER_MINUTE)
    }
}
