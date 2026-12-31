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

/**
 * Direction of a per-day-average trend versus a previous period. Shared by the
 * Statistics screen and the Today card so both render the same arrow for the
 * same situation.
 *
 * The comparison is always made on grams of alcohol PER CALENDAR DAY, never on
 * totals: the current (possibly in-progress) period is divided by its effective
 * days and the previous (complete) period by its full day count, so a partial
 * month compares fairly against a full previous month. Both averages are rounded
 * to 0.1 g — the precision shown to the user — before comparing, so a difference
 * below that reads as "no change".
 *
 * - [UP]   current average is higher than the previous one (more alcohol, the
 *          "worse" direction): rendered as a red ↑.
 * - [DOWN] current average is lower (less alcohol, the "better" direction):
 *          rendered as a green ↓.
 * - [FLAT] equal at 0.1 g precision, OR there is nothing to compare: no
 *          previous period exists (`hasBaseline` false), or the current one has
 *          no day that counts yet (`currentDays` 0). No arrow is shown.
 *
 * The second case is the first day of a month or year until something with
 * alcohol is logged: the running day counts only once it is a drink day (see
 * [DayResolver.effectivePeriodDays]). An average over no days is 0.0 in the
 * state, and read as a figure it would announce a fall to zero.
 *
 * A previous period that EXISTS but was abstinent is a real baseline: rising
 * from it is [UP]. What is not a baseline is the time before the statistics
 * floor — the days before installation or before the date the user chose —
 * which is why the caller must say whether one exists rather than this class
 * inferring it from a zero: going from a dry month to 40 g/day is a rise.
 */
enum class Trend {
    UP,
    DOWN,
    FLAT,
    ;

    companion object {
        /**
         * Rounds grams to 0.1 g, commercially (HALF_UP). The inputs are
         * non-negative, so `Math.round` (ties toward positive infinity) is
         * equivalent to "round half away from zero" here, matching the rounding
         * used for the on-screen value labels.
         */
        private fun round1(grams: Double): Double = Math.round(grams * 10.0) / 10.0

        /**
         * Classifies [currentAvg] grams/day against [prevAvg] grams/day. Returns
         * [FLAT] when no previous period exists ([hasBaseline] false), when the
         * current one has no day that counts ([currentDays] 0), when [prevAvg] is
         * negative (nonsense input), or when the two are equal once rounded to
         * 0.1 g. A zero [prevAvg] with a baseline is a dry period, and a positive
         * current average is [UP] against it.
         *
         * @param currentDays The divisor behind [currentAvg]: the effective days of
         *        the current period.
         * @param hasBaseline Whether the previous period exists at all, i.e. lies
         *        on or after the statistics floor (`StatsWindow.hasBaseline`, or
         *        the Today card's own check).
         */
        fun of(currentAvg: Double, currentDays: Int, prevAvg: Double, hasBaseline: Boolean): Trend {
            if (!hasBaseline || currentDays <= 0 || prevAvg < 0.0) return FLAT
            val c = round1(currentAvg)
            val p = round1(prevAvg)
            return when {
                c > p -> UP
                c < p -> DOWN
                else -> FLAT
            }
        }
    }
}
