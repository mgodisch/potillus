/* vim: set et ts=4:
 * =============================================================================
 * Libellus Potionis - Privacy-Friendly Alcohol Tracker
 * Copyright (c) 2026-2027 Martin A. Godisch <martin@godisch.de>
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

// =============================================================================
// LimitGauge.kt – what a progress bar should show, without knowing about UI
// =============================================================================
//
// The Kotlin twin of PotillusKit's `LimitGauge`: the rules `LimitBar` and
// `DrinkDaysBar` in ui/component/Components.kt follow — how full the bar is,
// and whether its limit is exceeded. They are here and not in the two
// composables, where Kover does not measure and no JVM test reaches, and they are
// pinned to the iOS port by `test-vectors/limit-gauge.json`
// (`LimitGaugeVectorTest` on each side). The composables map [Emphasis] onto
// colours and nothing else.
//
// TWO FRACTIONS, NOT ONE
//   The bar's FILL is clamped to 0..1, or a 130 % day would draw past the
//   track. The EMPHASIS is decided from the UNCLAMPED value, so the overflow
//   still shows. Conflating them would either break the layout or hide the
//   violation.
//
// ONE QUESTION FOR ALL THREE BARS: IS THE LIMIT EXCEEDED?
//   A limit is what the user may have, so a full bar is calm and only the one
//   beyond it is red. For grams `AlcoholCalculator.isOverLimit` decides, the
//   epsilon-guarded check the calendar dots, the chart and the report use. Drink
//   days are whole numbers and need no tolerance.
//
//   There is no colour for "nearly there". Amber belongs to the traffic-light dot,
//   where it means that exactly one more serving fits. The dot looks ahead to the
//   next drink, the bars look back at what was drunk: with four of four drink days
//   used and today dry, the bar is blue and the dot is red.
// =============================================================================

/** How a bar reads. The composables map this onto colours. */
enum class Emphasis {
    /** Within the limit, the limit itself included. */
    CALM,

    /** Over the limit. */
    DANGER,
}

object LimitGauge {

    /** The gram bar's fill, clamped to 0..1. An unconfigured limit draws empty. */
    fun fillFraction(totalGrams: Double, limitGrams: Double): Float =
        AlcoholCalculator.limitPercent(totalGrams, limitGrams).coerceIn(0f, 1f)

    /**
     * The gram bar's emphasis. An unconfigured limit is calm: `isOverLimit` would call
     * any amount an excess of zero and turn the empty bar red.
     */
    fun emphasis(totalGrams: Double, limitGrams: Double): Emphasis =
        if (limitGrams > 0.0 && AlcoholCalculator.isOverLimit(totalGrams, limitGrams)) Emphasis.DANGER else Emphasis.CALM

    /** The drink-day bar's fill, clamped to 0..1; a cap below 1 counts as 1. */
    fun drinkDaysFillFraction(drinkDays: Int, maxDrinkDays: Int): Float =
        (drinkDays.toFloat() / maxDrinkDays.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)

    /** The drink-day bar's emphasis. */
    fun drinkDaysEmphasis(drinkDays: Int, maxDrinkDays: Int): Emphasis =
        if (drinkDays > maxDrinkDays) Emphasis.DANGER else Emphasis.CALM
}
