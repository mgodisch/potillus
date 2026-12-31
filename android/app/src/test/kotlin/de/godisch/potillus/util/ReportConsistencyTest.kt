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
package de.godisch.potillus.util

import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.domain.model.ConsumptionEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

// =============================================================================
// ReportConsistencyTest – the report's figures checked against each other
// =============================================================================
//
// The shared vectors state the expected value of a figure for one chosen set of
// entries. These tests state no expected values. They hold the figures of one
// report against each other, for periods from a few days to more than two years:
// the drinking days per month, times the months covered, have to give the drinking
// days.
//
// WHY BOTH
//   A vector finds an error only in the situation someone thought of. A relation
//   between two figures has to hold in every situation, so it also covers the
//   lengths at which the report changes its form, such as the one from which
//   MonthRollup folds the older months into one row.
//
// WHERE THE COMPARISON VALUES COME FROM
//   The months, their days and the drinking days in each are counted here, from the dates the
//   test itself produced. Taking them from PdfReportData would compare the report
//   with itself, and an error in its month list would cancel out.
//
// The Swift counterpart is ReportConsistencyTests.
// =============================================================================

class ReportConsistencyTest {

    private companion object {
        /** Not the first of a month, so the first month of every period is a partial one. */
        val START: LocalDate = LocalDate.parse("2024-01-10")

        /**
         * Period lengths in days. They reach 27 calendar months in steps shorter than
         * a month, so no number of months in between is left out.
         */
        val LENGTHS = 10..790 step 30

        const val EPS = 1e-6
    }

    /** One calendar month as the test counted it while producing the entries. */
    private class Month(val length: Int) {
        var days = 0
        var drinkDays = 0

        /** The part of the month the period covers. */
        val share get() = days.toDouble() / length

        /** The drinking days projected onto the full month. */
        val projected get() = drinkDays / share
    }

    /** A report and the calendar months its entries were built from. */
    private class Sample(
        val label: String,
        val totalDays: Int,
        val months: List<Month>,
        val data: PdfReportData,
    )

    /**
     * Builds the report over the first [length] days from [START].
     *
     * The gap between two drinking days grows from two days to eight along the
     * period. Old and recent months therefore differ, and a figure that weighs them
     * wrongly cannot come out right by coincidence. The grams vary for the same
     * reason. Months without an entry would be counted as well: the map is filled
     * from every day of the period, not from the drinking days.
     *
     * With [everyDay] each day of the period is a drinking day.
     */
    private fun sample(length: Int, everyDay: Boolean = false): Sample {
        val months = linkedMapOf<String, Month>()
        val entries = mutableListOf<ConsumptionEntry>()
        for (day in 0 until length) {
            val localDate = START.plusDays(day.toLong())
            val date = localDate.toString()
            val isDrinkDay = everyDay || day % (2 + day / 120) == 0
            val month = months.getOrPut(date.take(7)) { Month(localDate.lengthOfMonth()) }
            month.days += 1
            if (isDrinkDay) month.drinkDays += 1
            if (isDrinkDay) {
                entries += ConsumptionEntry(
                    id = day.toLong() + 1,
                    drinkId = 1,
                    drinkName = "x",
                    volumeMl = 500,
                    alcoholPercent = 5.0,
                    gramsAlcohol = 5.0 + day % 4 * 10,
                    timestampMillis = 0L,
                    logicalDate = date,
                    utcOffsetSeconds = 0,
                )
            }
        }
        return Sample(
            label = "$length days, ${months.size} months",
            totalDays = length,
            months = months.values.toList(),
            data = PdfReportData.from(
                entries = entries,
                drinks = emptyList(),
                settings = AppSettings(),
                periodStart = START.toString(),
                periodEnd = START.plusDays(length - 1L).toString(),
            ),
        )
    }

    /** Without a period long enough to be folded, the tests below would prove little. */
    @Test
    fun `the samples include reports with a summary row`() {
        assertTrue(LENGTHS.map { sample(it) }.any { it.data.months.first().rollupFromKey != null })
    }

    @Test
    fun `the mean drinking days per month add up to the drinking days`() {
        LENGTHS.map { sample(it) }.forEach { s ->
            assertEquals(
                s.label,
                s.data.drinkDays.toDouble(),
                s.data.avgDrinkDaysPerMonth * s.months.sumOf { it.share },
                EPS,
            )
        }
    }

    /**
     * Checked against the definition rather than against a second computation: at
     * least half of the time covered lies in months at or below the median, and at
     * least half in months at or above it.
     */
    @Test
    fun `the median drinking days per month split the months in half`() {
        LENGTHS.map { sample(it) }.forEach { s ->
            val median = s.data.medianDrinkDaysPerMonth
            val half = s.months.sumOf { it.share } / 2
            assertTrue(s.label, s.months.filter { it.projected <= median + EPS }.sumOf { it.share } >= half - EPS)
            assertTrue(s.label, s.months.filter { it.projected >= median - EPS }.sumOf { it.share } >= half - EPS)
        }
    }

    @Test
    fun `no figure per month exceeds the days of a month`() {
        LENGTHS.map { sample(it) }.forEach { s ->
            assertTrue(s.label, s.data.avgDrinkDaysPerMonth <= 31.0 + EPS)
            assertTrue(s.label, s.data.medianDrinkDaysPerMonth <= 31.0 + EPS)
        }
    }

    /**
     * A month the period covers only in part must not pull the figures down. Whoever
     * drinks every day drinks on as many days as a month has, whatever part of the
     * first and the last month the report covers.
     */
    @Test
    fun `drinking every day gives the days of a month`() {
        LENGTHS.map { sample(it, everyDay = true) }.forEach { s ->
            val shortest = s.months.minOf { it.length } - EPS
            val longest = s.months.maxOf { it.length } + EPS
            assertTrue(s.label, s.data.avgDrinkDaysPerMonth in shortest..longest)
            assertTrue(s.label, s.data.medianDrinkDaysPerMonth in shortest..longest)
        }
    }

    /** Holds with and without a summary row: folding months must not lose anything. */
    @Test
    fun `the rows of the monthly table add up to the totals of the report`() {
        LENGTHS.map { sample(it) }.forEach { s ->
            val rows = s.data.months
            assertEquals(s.label, s.data.drinkDays, rows.sumOf { it.drinkDays })
            assertEquals(s.label, s.data.totalGrams, rows.sumOf { it.totalGrams }, EPS)
            assertEquals(s.label, s.totalDays, rows.sumOf { it.effectiveDays })
            assertEquals(
                s.label,
                s.data.violations.daysOverDailyLimit,
                rows.sumOf { it.daysOverDailyLimit },
            )
        }
    }
}
