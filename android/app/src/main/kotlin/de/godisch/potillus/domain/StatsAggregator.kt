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

import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import kotlin.math.floor
import kotlin.math.roundToLong

// =============================================================================
// StatsAggregator.kt – the aggregations the Statistics screen and the report
// share, in one place
// =============================================================================
//
// The Kotlin twin of PotillusKit's `StatsAggregator`: the category breakdown
// and its percentages, the 24-hour histogram and the 3-hour buckets, shared by the
// Statistics screen and `PdfReportData`. Pure functions, pinned to the iOS port by
// `test-vectors/stats-aggregator.json` (`StatsAggregatorVectorTest` on each
// side). `WeekdayProfile` next door is a further aggregation, kept in its own
// file.
//
// THE HOUR IS THE HOUR IT WAS LOGGED AT
//   `hourlyGrams` reads each entry's clock hour in the frame it was logged in
//   (`utcOffsetSeconds`), not in the device's current zone: read in the current
//   frame, a travelled or daylight-saving-crossed history moves every bar by an
//   hour. Entries without a stored offset (schema versions before 3) fall back
//   to the device zone, as `DayResolver.localDateTime` does.
// =============================================================================

object StatsAggregator {

    /** Binary drift a share may carry and still count as the whole number above it. */
    private const val SHARE_EPSILON = 1e-9

    /** Remainders are compared in millionths of a percentage point. */
    private const val REMAINDER_SCALE = 1e6

    /**
     * Grams of pure alcohol per drink category, for the categories that saw
     * any. An entry whose drink is gone from the catalogue counts as
     * [DrinkCategory.OTHER]. Categories at 0 g are absent, not zero: the donut
     * and the legend draw only what there is.
     */
    fun categoryBreakdown(
        entries: List<ConsumptionEntry>,
        drinks: List<DrinkDefinition>,
    ): Map<DrinkCategory, Double> {
        val categoryOf = drinks.associate { it.id to it.category }
        return entries
            .groupBy { categoryOf[it.drinkId] ?: DrinkCategory.OTHER }
            .mapValues { (_, es) -> es.sumOf { it.gramsAlcohol } }
            .filter { it.value > 0.0 }
    }

    /**
     * The shares of [grams] in whole percent, summing to exactly 100.
     *
     * Rounding each share on its own does not add up: three equal categories read
     * 33 + 33 + 33 = 99, and 50.6 + 34.7 + 14.7 reads 101. The largest-remainder method
     * rounds every share DOWN and hands the points still missing to the categories
     * that lost most by it. The price is that three equal categories read 34, 33 and
     * 33, a deviation `docs/ROADMAP.md` lists.
     *
     * Equal remainders go to the larger category, then to the one [DrinkCategory]
     * declares first. The result depends on the grams alone and not on the order of
     * the map, so the Statistics screen and the report show the same shares.
     *
     * @return one entry per key of [grams]; all zero where there are no grams to share.
     */
    fun wholePercents(grams: Map<DrinkCategory, Double>): Map<DrinkCategory, Int> {
        // Added up in one fixed order: a different order may change the last binary
        // digit of the sum.
        val categories = grams.keys.sorted()
        val total = categories.sumOf { grams.getValue(it) }
        if (total <= 0.0) return grams.mapValues { 0 }

        // A share that is a whole number but for binary drift, such as 28.999999999,
        // counts as that number. The remainder is kept in millionths of a point, so two
        // that differ by drift alone compare as equal.
        val shares = categories.associateWith { grams.getValue(it) / total * 100.0 }
        val floors = shares.mapValues { (_, share) -> floor(share + SHARE_EPSILON).toInt() }
        val remainders = shares.mapValues { (category, share) ->
            ((share - floors.getValue(category)) * REMAINDER_SCALE).roundToLong()
        }

        val missing = 100 - floors.values.sum()
        // `categories` is in declaration order and the sort is stable, which settles
        // the last tie.
        val rounded = categories
            .sortedWith(compareByDescending<DrinkCategory> { remainders.getValue(it) }.thenByDescending { grams.getValue(it) })
            .take(missing)
            .toSet()
        return floors.mapValues { (category, floor) -> if (category in rounded) floor + 1 else floor }
    }

    /** Grams of pure alcohol per clock hour of the day, index 0..23. */
    fun hourlyGrams(entries: List<ConsumptionEntry>): List<Double> {
        val hours = DoubleArray(24)
        entries.forEach { e ->
            val hour = DayResolver.localDateTime(e.timestampMillis, e.utcOffsetSeconds).hour
            hours[hour] += e.gramsAlcohol
        }
        return hours.toList()
    }

    /**
     * The 24 clock hours collapsed into eight 3-hour buckets (0–3, 3–6 … 21–24),
     * each as the AVERAGE grams per day of the period — the bucket's sum divided
     * by [effectivePeriodDays] — so the eight bars sum to the period's average
     * grams per day. A divisor below 1 is raised to 1, for the empty period.
     */
    fun hourBucketAverages(entries: List<ConsumptionEntry>, effectivePeriodDays: Int): List<Double> {
        val hours = hourlyGrams(entries)
        val divisor = effectivePeriodDays.coerceAtLeast(1).toDouble()
        return (0 until 8).map { bucket ->
            var sum = 0.0
            for (hour in bucket * 3 until bucket * 3 + 3) sum += hours[hour]
            sum / divisor
        }
    }
}
