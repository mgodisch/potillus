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
package de.godisch.potillus.ui.screen

import de.godisch.potillus.domain.AlcoholCalculator
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.StatsPeriod
import de.godisch.potillus.domain.StatsWindows
import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.fake.FakeAppPreferences
import de.godisch.potillus.fake.FakeDrinkRepository
import de.godisch.potillus.fake.FakeEntryRepository
import de.godisch.potillus.util.PdfReportData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

// =============================================================================
// StatsConsistencyTest – the figures of the screens held against each other
// =============================================================================
//
// The counterpart of ReportConsistencyTest for Today and Statistics. Almost no test
// here states an expected value. Each holds two figures against each other that say
// the same thing in two places: the months of a year against the year, Today
// against Statistics, Statistics against the report.
//
// WHY
//   A figure can be computed exactly as intended and still contradict the one beside
//   it, when the two rest on different days. A test with an expected value does not
//   notice that, because it looks at one figure at a time.
//
// WHERE THE COMPARISON VALUES COME FROM
//   Where a figure is compared with something the screens do not show, the test
//   counts it from its own days ([gramsOn]), never through production code.
//
// The Swift counterpart is StatsConsistencyTests.
// =============================================================================

@OptIn(ExperimentalCoroutinesApi::class)
class StatsConsistencyTest {

    private companion object {
        /** The first day of the diary and the statistics start. Not the first of a month. */
        val START: LocalDate = LocalDate.parse("2025-11-10")

        val SETTINGS = AppSettings(statsFromDate = START.toString())

        const val EPS = 1e-6

        /**
         * The grams of [day], 0.0 for a day of alcohol-free drinks, `null` for a day
         * without an entry.
         *
         * The density changes every 45 days from a drink a day to one in four days, so
         * that windows over and within both 7-day limits occur, also across the first
         * of a month and of a year. The amounts vary around the daily limit.
         */
        fun gramsOn(day: LocalDate): Double? {
            val index = (day.toEpochDay() - START.toEpochDay()).toInt()
            return when {
                index < 0 -> null
                index % (1 + index / 45 % 4) == 0 -> 6.0 + index % 5 * 7
                index % 13 == 0 -> 0.0
                else -> null
            }
        }

        fun days(from: LocalDate, to: LocalDate): List<LocalDate> =
            generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.toList()

        /** Whether [day] counts when today is [today]: an unfinished dry day does not. */
        fun counts(day: LocalDate, today: LocalDate): Boolean = day < today || (gramsOn(day) ?: 0.0) > 0.0
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() {
        DayResolver.clockOverride = null // never leak the pin to other tests
        Dispatchers.resetMain()
    }

    /** The diary as it stands at noon on [today], with the clock pinned to that moment. */
    private class Diary(val today: LocalDate) {
        private val zone = ZoneId.systemDefault()
        val entries = FakeEntryRepository()

        init {
            DayResolver.clockOverride = Clock.fixed(today.atTime(12, 0).atZone(zone).toInstant(), zone)
        }

        suspend fun fill(): Diary = apply {
            days(START, today).forEach { day ->
                val grams = gramsOn(day) ?: return@forEach
                // Hours after the day change and before midnight, spread for the
                // time-of-day chart.
                val millis = day.atTime(12 + day.dayOfMonth % 12, 0).atZone(zone).toInstant().toEpochMilli()
                entries.add(
                    ConsumptionEntry(
                        id = 0,
                        drinkId = 1,
                        drinkName = "x",
                        volumeMl = 500,
                        alcoholPercent = 5.0,
                        gramsAlcohol = grams,
                        timestampMillis = millis,
                        logicalDate = day.toString(),
                        utcOffsetSeconds = DayResolver.utcOffsetSeconds(millis),
                    ),
                    SETTINGS,
                )
            }
        }

        /** The Statistics screen, [offset] periods back. */
        suspend fun stats(period: StatsPeriod, offset: Int = 0): StatsUiState {
            val vm = StatsViewModel(
                entryRepo = entries,
                drinkRepo = FakeDrinkRepository(),
                prefs = FakeAppPreferences(SETTINGS),
                appContext = android.app.Application(),
                getString = StringProvider { id, _ -> id.toString() },
            )
            vm.setPeriod(period)
            vm.shiftPeriod(offset)
            return vm.uiState.first {
                it.today == today.toString() && it.period == period && it.periodOffset == offset
            }
        }

        /** The Today screen. */
        suspend fun todayScreen(): TodayUiState =
            TodayViewModel(entries, FakeDrinkRepository(), FakeAppPreferences(SETTINGS))
                .uiState.first { it.currentMonthLabel.isNotEmpty() }
    }

    private val StatsUiState.countedDays: Int
        get() = days(LocalDate.parse(periodFrom), LocalDate.parse(periodTo)).count { counts(it, LocalDate.parse(today)) }

    private val StatsUiState.drinkDays: Int
        get() = countedDays - abstinentDays

    /**
     * A day over a limit belongs to its month and to its year, whichever of the two is
     * on screen. A month that forgot the six days before it would lose the ones at its
     * beginning, and the twelve would not add up.
     */
    @Test fun `the months of a year add up to the year`() = runTest {
        val diary = Diary(LocalDate.parse("2027-01-20")).fill()
        val year = diary.stats(StatsPeriod.YEAR, offset = 1)
        val months = (1..12).map { diary.stats(StatsPeriod.MONTH, offset = it) }
        assertEquals("2026-01-01", year.periodFrom)
        assertEquals(setOf("2026"), months.map { it.periodFrom.take(4) }.toSet())

        assertEquals(year.daysOverDailyLimit, months.sumOf { it.daysOverDailyLimit })
        assertEquals(year.daysOverWeeklyLimit, months.sumOf { it.daysOverWeeklyLimit })
        assertEquals(year.daysOverDrinkDayLimit, months.sumOf { it.daysOverDrinkDayLimit })
        assertEquals(year.totalGrams, months.sumOf { it.totalGrams }, EPS)
        assertEquals(year.drinkDays, months.sumOf { it.drinkDays })
        assertEquals(365, months.sumOf { it.countedDays })

        // With no day over a limit, or none within it, the sums would prove little.
        assertTrue(year.daysOverWeeklyLimit in 1 until year.drinkDays)
        assertTrue(year.daysOverDrinkDayLimit in 1 until year.drinkDays)
    }

    /**
     * Whoever sees a 7-day bar in red on a day with alcohol finds that day among the
     * days over the limit, in all three periods. The days walk across New Year and
     * across the beginning of a month, where a period is shorter than a window.
     */
    @Test fun `a limit exceeded on Today is counted in every period`() = runTest {
        var weekly = 0
        var drinkDays = 0
        val turnOfTheYear = days(LocalDate.parse("2025-12-28"), LocalDate.parse("2026-01-08"))
        val beginOfAMonth = days(LocalDate.parse("2026-05-28"), LocalDate.parse("2026-06-08"))
        (turnOfTheYear + beginOfAMonth).filter { (gramsOn(it) ?: 0.0) > 0.0 }.forEach { day ->
            val diary = Diary(day).fill()
            val screen = diary.todayScreen()
            val periods = StatsPeriod.entries.map { diary.stats(it) }
            if (AlcoholCalculator.isOverLimit(screen.weeklyTotalGrams, screen.limitInfo.weeklyLimitGrams)) {
                weekly++
                periods.forEach { assertTrue("$day ${it.period}", it.daysOverWeeklyLimit >= 1) }
            }
            if (screen.drinkDaysThisWeek > screen.limitInfo.maxDrinkDaysPerWeek) {
                drinkDays++
                periods.forEach { assertTrue("$day ${it.period}", it.daysOverDrinkDayLimit >= 1) }
            }
        }
        assertTrue("the days must include exceeded limits", weekly > 0 && drinkDays > 0)
    }

    /** The report over the period on screen states what the screen states. */
    @Test fun `Statistics and the report agree`() = runTest {
        // Drink days and dry days, the first of a month and of a year.
        listOf("2026-01-01", "2026-01-15", "2026-03-31", "2026-06-01", "2026-06-02", "2026-12-31").forEach { today ->
            val diary = Diary(LocalDate.parse(today)).fill()
            for (period in StatsPeriod.entries) {
                for (offset in 0..1) {
                    val screen = diary.stats(period, offset)
                    val label = "$today $period -$offset"
                    val (leadIn, entries) = diary.entries
                        .getInRange(StatsWindows.leadInFrom(screen.periodFrom, SETTINGS.statsFromDate), screen.periodTo)
                        .partition { it.logicalDate < screen.periodFrom }
                    if (entries.isEmpty()) continue
                    if (!screen.hasCountedDays) {
                        assertNull(label, PdfReportData.reportingWindow(entries, screen.periodFrom, screen.periodTo, today))
                        continue
                    }
                    val report = PdfReportData.from(
                        entries = entries,
                        drinks = emptyList(),
                        settings = SETTINGS,
                        periodStart = screen.periodFrom,
                        periodEnd = screen.periodTo,
                        leadIn = leadIn,
                    )
                    assertEquals(label, screen.totalGrams, report.totalGrams, EPS)
                    assertEquals(label, screen.avgPerDay, report.avgPerDay, EPS)
                    assertEquals(label, screen.avgPerDrinkDay, report.avgPerDrinkDay, EPS)
                    assertEquals(label, screen.countedDays, report.totalDays)
                    assertEquals(label, screen.drinkDays, report.drinkDays)
                    assertEquals(label, screen.abstinentDays, report.abstinentDays)
                    assertEquals(label, screen.daysOverDailyLimit, report.violations.daysOverDailyLimit)
                    assertEquals(label, screen.daysOverWeeklyLimit, report.violations.daysOverWeeklyLimit)
                    assertEquals(label, screen.daysOverDrinkDayLimit, report.violations.daysOverDrinkDayLimit)
                    // The peak and the days over the limit rest on the same windows.
                    assertEquals(
                        label,
                        report.violations.daysOverWeeklyLimit > 0,
                        AlcoholCalculator.isOverLimit(report.maxPer7Days, report.limitInfo.weeklyLimitGrams),
                    )
                }
            }
        }
    }

    /** Three charts divide the same grams by three different denominators. */
    @Test fun `every chart adds up to the total`() = runTest {
        listOf("2026-02-10", "2026-02-11", "2026-08-09").map { LocalDate.parse(it) }.forEach { today ->
            val diary = Diary(today).fill()
            for (period in StatsPeriod.entries) {
                val screen = diary.stats(period)
                val label = "$today $period"
                val counted = days(LocalDate.parse(screen.periodFrom), LocalDate.parse(screen.periodTo))
                    .filter { counts(it, today) }

                // A bar covers its label's day, or the month its label begins.
                val overTime = screen.chartBuckets.sumOf { bucket ->
                    val covered = if (period == StatsPeriod.YEAR) {
                        counted.count { it.toString().take(7) == bucket.labelDate.take(7) }
                    } else {
                        counted.count { it.toString() == bucket.labelDate }
                    }
                    bucket.avgPerDay * covered
                }
                assertEquals(label, screen.totalGrams, overTime, EPS)

                assertEquals(label, screen.totalGrams, screen.hourBucketAverages.sum() * counted.size, EPS)

                val overTheWeek = screen.weekdayOrder.indices.sumOf { column ->
                    val weekday = DayOfWeek.of(screen.weekdayOrder[column])
                    (screen.weekdayAverages[column] ?: 0.0) * counted.count { it.dayOfWeek == weekday }
                }
                assertEquals(label, screen.totalGrams, overTheWeek, EPS)
            }
        }
    }

    /**
     * Both screens print the month's average. Every day of a leap year, so that each
     * first of a month and 29 February are among them, dry and with alcohol.
     */
    @Test fun `Today and Statistics print the same average of the month`() = runTest {
        days(LocalDate.parse("2028-01-01"), LocalDate.parse("2028-12-31")).forEach { day ->
            val diary = Diary(day).fill()
            val screen = diary.todayScreen()
            val month = diary.stats(StatsPeriod.MONTH)
            assertEquals(day.toString(), month.avgPerDay, screen.monthlyAvgPerDay, EPS)
            assertEquals(day.toString(), month.hasCountedDays, screen.monthHasCountedDays)
        }
    }

    /** The current run is one of the runs the longest is chosen from. */
    @Test fun `the current abstinence is the same on both screens and within the longest`() = runTest {
        days(LocalDate.parse("2026-04-01"), LocalDate.parse("2026-06-30")).forEach { day ->
            val diary = Diary(day).fill()
            val screen = diary.stats(StatsPeriod.WEEK)
            assertEquals(day.toString(), screen.currentStreak, diary.todayScreen().currentAbstinence)
            assertTrue(day.toString(), screen.currentStreak <= screen.longestStreak)
        }
    }
}
