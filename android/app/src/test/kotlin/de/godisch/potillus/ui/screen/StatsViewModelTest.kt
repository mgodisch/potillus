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

// =============================================================================
// StatsViewModelTest.kt – Unit tests for StatsViewModel
// =============================================================================
//
// SCOPE:
//   These tests exercise the statistical computations exposed by StatsViewModel:
//   period selector, totalGrams, average, days-over-limit counts, abstinent days,
//   streaks, and trend percentage.
//
//   All tests use fixed date strings so they do not depend on the wall-clock
//   date. The FakeAppPreferences is initialised with statsFromDate set to a
//   known past date so the ViewModel has a well-defined recording start.
//
// TURBINE:
//   StateFlow.test { } + awaitItem() is used throughout. Because
//   UnconfinedTestDispatcher runs coroutines eagerly, the ViewModel's
//   flatMapLatest pipeline completes synchronously and the first awaitItem()
//   reflects the fully-computed state.
// =============================================================================

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import de.godisch.potillus.domain.ChartGranularity
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.StatsPeriod
import de.godisch.potillus.domain.StatsWindows
import de.godisch.potillus.domain.Trend
import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.domain.model.ConsumptionEntry
import de.godisch.potillus.domain.model.DrinkCategory
import de.godisch.potillus.domain.model.DrinkDefinition
import de.godisch.potillus.fake.FakeAppPreferences
import de.godisch.potillus.fake.FakeDrinkRepository
import de.godisch.potillus.fake.FakeEntryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class StatsViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private lateinit var entryRepo: FakeEntryRepository
    private lateinit var drinkRepo: FakeDrinkRepository
    private lateinit var prefs: FakeAppPreferences

    // StringProvider stub: returns the resource ID as a decimal string. The export
    // status messages are not asserted by value, only that they are set/cleared.
    private val testStrings: StringProvider = StringProvider { id, _ -> id.toString() }

    /** Creates a new ViewModel wired to the current fake dependencies. */
    private fun makeVm() = StatsViewModel(
        entryRepo = entryRepo,
        drinkRepo = drinkRepo,
        prefs = prefs,
        // CSV/PDF export lives in StatsViewModel. A dummy Application
        // context is fine here: the tested paths (empty-range guard) never touch
        // MediaStore. getString only localises status messages.
        appContext = android.app.Application(),
        getString = testStrings,
    )

    /**
     * NOON on [date], not midnight.
     *
     * The seeded `logicalDate` is not stored as handed in: the repository
     * derives it from the timestamp and the recorded frame. Midnight is BEFORE
     * the 04:00 boundary and would file every seeded entry on the day before the
     * one the case names. Noon is on the far side of every plausible boundary.
     */
    private fun dateToMillis(date: String): Long = LocalDate.parse(date)
        .atTime(12, 0)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    /** Convenience function: creates a minimal ConsumptionEntry for a given date and grams. */
    private fun entry(
        id: Long,
        date: String,
        grams: Double,
        drinkId: Long = 1L,
        category: DrinkCategory = DrinkCategory.BEER,
    ) = ConsumptionEntry(
        id = id,
        drinkId = drinkId,
        drinkName = "TestDrink",
        volumeMl = 500,
        alcoholPercent = 5.0,
        gramsAlcohol = grams,
        timestampMillis = dateToMillis(date),
        logicalDate = date,
        // The frame the timestamp was built in, so the derived day is [date] on
        // whatever machine runs the suite.
        utcOffsetSeconds = DayResolver.utcOffsetSeconds(dateToMillis(date)),
    )

    /**
     * Returns the first *computed* [StatsUiState], skipping the seed.
     *
     * `uiState` is a `stateIn(..., SharingStarted.WhileSubscribed, StatsUiState())`,
     * so a fresh collector is first handed the default `StatsUiState()` seed and only
     * afterwards the value the upstream `combine` computes. Depending on coroutine
     * scheduling, Turbine may observe that seed as a distinct first item. Tests that
     * assert on *computed* values must therefore skip any leading seed emission rather
     * than trust that the very first item is already the computed one. This helper
     * loops until it sees a state that differs from the default seed.
     *
     * It is safe for the data-bearing tests here because their computed state always
     * differs from the default (e.g. non-zero `totalGrams`), so the loop terminates.
     */
    private suspend fun ReceiveTurbine<StatsUiState>.awaitComputed(): StatsUiState {
        var state = awaitItem()
        while (state == StatsUiState()) state = awaitItem()
        return state
    }

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        entryRepo = FakeEntryRepository()
        drinkRepo = FakeDrinkRepository()
        // Use a fixed statsFromDate so streak calculations are deterministic.
        // day-change boundary at 04:00; default daily limit = 20 g.
        prefs = FakeAppPreferences(
            AppSettings(
                dayChangeHour = 4,
                dayChangeMinute = 0,
                statsFromDate = "2026-01-01",
            ),
        )
    }

    @After fun tearDown() = Dispatchers.resetMain()

    // ── Initial state ─────────────────────────────────────────────────────────

    /**
     * With no entries in the repository the ViewModel emits an all-zero state
     * and the default MONTH period.
     *
     * This verifies that the flatMapLatest pipeline does not crash on an empty
     * data set and that initial values are sane defaults (not NaN / infinity).
     */
    @Test fun `initial state is all zeros with MONTH period`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            val state = awaitItem()
            assertEquals(StatsPeriod.MONTH, state.period)
            assertEquals(0.0, state.totalGrams, 0.001)
            assertEquals(0.0, state.avgPerDay, 0.001)
            assertEquals(0, state.daysOverDailyLimit)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * `periodFrom` carries the first day the visible period covers, after the
     * configured statistics floor — the value StatsScreen's export dialog offers
     * as its start when no floor is set. The expectation is derived from the
     * same StatsWindows helpers the ViewModel uses, so the assertion holds on
     * every wall-clock day the test may run on.
     */
    @Test fun `periodFrom carries the floored window start for the export dialog`() = runTest {
        val today = DayResolver.today(4, 0)
        entryRepo.add(entry(id = 1, date = today, grams = 5.0), AppSettings())

        val vm = makeVm()
        vm.uiState.test {
            // Settled state, not the seed (see note in the over-limit-day test).
            val state = awaitComputed()
            val expected = StatsWindows.applyingFloor(
                StatsWindows.window(StatsPeriod.MONTH, today)!!,
                "2026-01-01",
            ).from
            assertEquals(expected, state.periodFrom)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Period selector ───────────────────────────────────────────────────────

    /**
     * setPeriod() updates the period field in the emitted state.
     *
     * The ViewModel uses `_period` as one of the combine inputs; changing it
     * must trigger a new flatMapLatest evaluation and a new emission.
     */
    @Test fun `setPeriod switches the active period`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            awaitItem() // initial MONTH

            vm.setPeriod(StatsPeriod.WEEK)
            assertEquals(StatsPeriod.WEEK, awaitItem().period)

            vm.setPeriod(StatsPeriod.YEAR)
            assertEquals(StatsPeriod.YEAR, awaitItem().period)

            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * The on-screen chart granularity is derived from the active period:
     * WEEK and MONTH render one bar per day (DAILY), while YEAR aggregates into
     * one bar per calendar month (MONTHLY, i.e. at most 12 bars).
     *
     * This pins the on-screen behaviour only. The PDF export selects its own
     * granularity from the chosen span via ChartBucketing.granularityForSpan()
     * and is intentionally not coupled to this mapping (a one-year report stays
     * weekly), so a future change to one must not silently change the other.
     */
    @Test fun `chart granularity is DAILY for week and month, MONTHLY for year`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            assertEquals(ChartGranularity.DAILY, awaitItem().chartGranularity) // initial MONTH

            vm.setPeriod(StatsPeriod.WEEK)
            assertEquals(ChartGranularity.DAILY, awaitItem().chartGranularity)

            vm.setPeriod(StatsPeriod.YEAR)
            assertEquals(ChartGranularity.MONTHLY, awaitItem().chartGranularity)

            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── totalGrams and days-over-daily-limit ─────────────────────────────────

    /**
     * When entries are added that exceed the daily limit, daysOverDailyLimit
     * reflects the correct count.
     *
     * Default daily limit = 20 g. An entry with 25 g on a single day should
     * produce daysOverDailyLimit = 1.
     *
     * TEACHING NOTE:
     *   This test is intentionally independent of the wall-clock date. It adds
     *   an entry on a date within the current week's range by using
     *   FakeEntryRepository directly (bypassing the DayResolver path).
     *   The ViewModel's flatMapLatest reacts to the FakeEntryRepository emission
     *   and re-computes the stats.
     */
    @Test fun `single over-limit day is counted correctly`() = runTest {
        // Use today's date as the logical date so it falls in the current WEEK period.
        // Date the entry with the LOGICAL today — the same day-change-shifted date the
        // ViewModel derives its period from (see DayResolver.resolve). Using
        // LocalDate.now() instead puts the entry one calendar day outside the period
        // whenever the build runs between midnight and dayChangeHour (04:00 here), so
        // `current` would be empty and totalGrams 0. The args must match setUp()'s
        // AppSettings(dayChangeHour = 4, dayChangeMinute = 0).
        val today = DayResolver.today(4, 0)
        entryRepo.add(entry(id = 1, date = today, grams = 25.0), AppSettings())

        val vm = makeVm()
        vm.uiState.test {
            // Read the settled state, not the seed: stateIn(WhileSubscribed) seeds
            // collectors with the default StatsUiState() before the upstream produces
            // the computed value. awaitComputed() skips any leading seed emission(s).
            val state = awaitComputed()
            assertEquals(25.0, state.totalGrams, 0.001)
            assertEquals(1, state.daysOverDailyLimit)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A drink logged TODAY makes today a confirmed drink day, so it must join the
     * statistics period immediately: avgPerDay divides totalGrams by the completed
     * days PLUS today (effectivePeriodDays = abstinent days + drink days), not by
     * the completed days alone. The off-by-one would surface only on days where a
     * drink has already been logged.
     *
     * The assertion is wall-clock independent: it checks the invariant
     * avgPerDay == totalGrams / (abstinentDays + drinkDays) rather than an absolute
     * value, so it holds whatever weekday the test runs on.
     */
    @Test fun `drink today extends the effective period for avgPerDay`() = runTest {
        // Logical today, not LocalDate.now() (see the over-limit-day test for why).
        val today = DayResolver.today(4, 0)
        entryRepo.add(entry(id = 1, date = today, grams = 24.0), AppSettings())

        val vm = makeVm()
        vm.uiState.test {
            // Settled state, not the seed (see note in the over-limit-day test).
            val state = awaitComputed()
            // One drink day, read off a field the screen actually renders.
            assertEquals(1, state.chartBuckets.count { !it.isAbstinent })
            // drinkDays == 1, so the effective period is abstinentDays + 1 (today).
            val effectivePeriodDays = state.abstinentDays + 1
            assertEquals(24.0 / effectivePeriodDays, state.avgPerDay, 0.001)
            assertTrue("today must extend the period (no divide-by-zero)", state.avgPerDay > 0.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Category breakdown ────────────────────────────────────────────────────

    /**
     * categoryBreakdown groups entries by DrinkCategory and sums their grams.
     *
     * Two entries from different categories should produce two separate map entries.
     * This verifies the join between the entry repository and the drink repository:
     * DrinkCategory is looked up via the drink map built inside the ViewModel.
     */
    @Test fun `categoryBreakdown sums grams per drink category`() = runTest {
        val beer = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0, category = DrinkCategory.BEER)
        val wine = DrinkDefinition(id = 2, name = "Wein", volumeMl = 150, alcoholPercent = 13.0, category = DrinkCategory.WINE)
        drinkRepo = FakeDrinkRepository(listOf(beer, wine))

        // Logical today, not LocalDate.now() (see the over-limit-day test for why).
        val today = DayResolver.today(4, 0)
        entryRepo.add(entry(id = 1, date = today, grams = 19.73, drinkId = 1, category = DrinkCategory.BEER), AppSettings())
        entryRepo.add(entry(id = 2, date = today, grams = 15.41, drinkId = 2, category = DrinkCategory.WINE), AppSettings())

        val vm = makeVm()
        vm.uiState.test {
            // Settled state, not the seed (see note in the over-limit-day test).
            val state = awaitComputed()
            // Each category must appear with its correct total
            assertEquals(19.73, state.categoryBreakdown[DrinkCategory.BEER] ?: 0.0, 0.01)
            assertEquals(15.41, state.categoryBreakdown[DrinkCategory.WINE] ?: 0.0, 0.01)
            assertTrue("No other categories expected", state.categoryBreakdown.size == 2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Trend calculation ─────────────────────────────────────────────────────

    /**
     * trendPercent is 0.0 when there are no entries at all: from nothing to
     * nothing is no change, and the guard against dividing by zero is active.
     *
     * The day is pinned to the middle of a month. On the first of a month no day
     * counts yet and there is no percentage, so a test on the real clock would fail
     * there; the tests around [firstOfJuneState] cover that day.
     */
    @Test fun `trendPercent is zero when both periods are empty`() = runTest {
        val state = monthStateOn("2026-06-15")
        assertTrue(state.hasCountedDays)
        assertEquals(0.0, checkNotNull(state.trendPercent), 0.001)
    }

    /**
     * The previous-period trend baseline honours the statistics start date.
     *
     * Scenario: the user sets "Statistics From" to TODAY, so the entire previous
     * 7-day window lies before the floor. An old entry inside that window still
     * exists in the database. Before the fix the baseline query ignored the
     * floor, summed that entry and produced a non-FLAT trend — comparing
     * against data the setting's contract says is "ignored in all statistics"
     * (R.string.stats_from_desc). After the fix the clipped baseline range is
     * inverted (floor > prevTo), no rows qualify, and the trend degrades to
     * FLAT / 0 % exactly like the genuine no-history case.
     *
     * Dates are derived from the LOGICAL today (see the over-limit-day test for
     * why LocalDate.now() would be off by one between midnight and 04:00), so
     * the test is wall-clock independent.
     */
    @Test fun `previous-period baseline is clipped by the statistics start date`() = runTest {
        val today = DayResolver.today(4, 0)
        prefs = FakeAppPreferences(
            AppSettings(dayChangeHour = 4, dayChangeMinute = 0, statsFromDate = today),
        )
        // Inside the previous WEEK window (today-13 … today-7) and before the floor.
        val preFloorDay = LocalDate.parse(today).minusDays(10).toString()
        entryRepo.add(entry(id = 1, date = preFloorDay, grams = 50.0), AppSettings())
        // Inside the current (floored) window, so the state differs from the seed.
        entryRepo.add(entry(id = 2, date = today, grams = 10.0), AppSettings())

        val vm = makeVm()
        vm.setPeriod(StatsPeriod.WEEK)
        vm.uiState.test {
            val state = awaitComputed()
            assertEquals(StatsPeriod.WEEK, state.period)
            assertEquals(10.0, state.totalGrams, 0.001) // pre-floor entry excluded
            assertEquals(
                "a fully pre-floor previous window must yield no baseline (FLAT)",
                Trend.FLAT,
                state.trend,
            )
            assertFalse("nothing to compare with, so the row is left out", state.hasBaseline)
            assertNull(state.trendPercent)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A dry previous period is a baseline, but a rise from zero has no percentage:
     * "+0 %" beside an upward arrow would contradict it.
     */
    @Test fun `a rise from a dry period has a direction and no percentage`() = runTest {
        entryRepo.add(entry(id = 1, date = DayResolver.today(4, 0), grams = 10.0), AppSettings())

        val vm = makeVm()
        vm.setPeriod(StatsPeriod.WEEK)
        vm.uiState.test {
            val state = awaitComputed()
            assertTrue(state.hasBaseline)
            assertEquals(Trend.UP, state.trend)
            assertNull(state.trendPercent)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** The month's figures at noon on 1 June: the running day is the only one so far. */
    private suspend fun firstOfJuneState(): StatsUiState = monthStateOn("2026-06-01")

    /** The month's figures at noon on [date], on whatever day and machine the suite runs. */
    private suspend fun monthStateOn(date: String): StatsUiState {
        DayResolver.clockOverride = java.time.Clock.fixed(
            java.time.Instant.ofEpochMilli(dateToMillis(date)),
            ZoneId.systemDefault(),
        )
        try {
            var state = StatsUiState()
            makeVm().uiState.test {
                state = awaitComputed()
                cancelAndIgnoreRemainingEvents()
            }
            return state
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    /**
     * A statistics start still to come: possible between midnight and the day-change
     * time, when the calendar day is one past the logical today. Nothing counts yet,
     * and no figure may pretend otherwise.
     */
    @Test fun `a start still to come leaves the period empty`() = runTest {
        prefs = FakeAppPreferences(AppSettings(statsFromDate = "2026-06-02"))
        entryRepo.add(entry(id = 1, date = "2026-06-01", grams = 31.0), AppSettings())

        val state = firstOfJuneState()
        assertEquals("2026-06-02", state.periodFrom)
        assertEquals("2026-06-01", state.periodTo)
        assertEquals(0.0, state.totalGrams, 0.0)
        assertFalse(state.hasCountedDays)
        assertFalse(state.hasDrinkDays)
        assertFalse(state.hasBaseline)
        assertEquals(0, state.abstinentDays)
        assertTrue(state.chartBuckets.isEmpty())
        assertTrue(state.weekdayAverages.all { it == null })
    }

    /**
     * On the first of the month nothing can be compared until a drink is logged: the
     * running day does not count yet, and the average of 0.0 is no fall to zero.
     */
    @Test fun `the first day of a month shows no trend while it is dry`() = runTest {
        entryRepo.add(entry(id = 1, date = "2026-05-10", grams = 31.0), AppSettings())

        val state = firstOfJuneState()
        assertEquals("2026-06-01", state.today)
        assertTrue(state.hasBaseline)
        assertFalse(state.hasCountedDays)
        assertEquals(Trend.FLAT, state.trend)
        assertNull(state.trendPercent)
    }

    /** A drink makes the running day count: 20 g/day against May's 1 g/day. */
    @Test fun `a drink on the first day of a month starts the trend`() = runTest {
        entryRepo.add(entry(id = 1, date = "2026-05-10", grams = 31.0), AppSettings())
        entryRepo.add(entry(id = 2, date = "2026-06-01", grams = 20.0), AppSettings())

        val state = firstOfJuneState()
        assertTrue(state.hasCountedDays)
        assertEquals(Trend.UP, state.trend)
        assertEquals(1900.0, checkNotNull(state.trendPercent), 0.001)
    }

    // ── Alcohol-free days ────────────────────────────────────────────────────

    /**
     * A day holding only alcohol-free entries is not a drink day, does not end
     * the abstinence streak, and counts among the abstinent days.
     *
     * The database returns a summary row for it — an entry was logged — but the
     * figures go through
     * [de.godisch.potillus.domain.AlcoholCalculator.isDrinkDay]. Dates are
     * derived from the LOGICAL today so the test does not depend on the wall
     * clock.
     */
    @Test fun `a day of alcohol-free entries is not a drink day`() = runTest {
        val today = DayResolver.today(4, 0)
        val todayDate = LocalDate.parse(today)
        // Alcohol five days ago, an alcohol-free drink two days ago, dry since.
        entryRepo.add(entry(id = 1, date = todayDate.minusDays(5).toString(), grams = 30.0), AppSettings())
        entryRepo.add(entry(id = 2, date = todayDate.minusDays(2).toString(), grams = 0.0), AppSettings())

        val vm = makeVm()
        vm.setPeriod(StatsPeriod.WEEK)
        vm.uiState.test {
            val state = awaitComputed()
            // avgPerDrinkDay = totalGrams / drinkDays. Counting the 0.0 g day as a
            // drink day would halve this to 15 g.
            assertEquals("only the day with alcohol is a drink day", 30.0, state.avgPerDrinkDay, 0.001)
            // The completed days between the last drink day and today: 4.
            assertEquals("the 0.0 g day leaves the streak running", 4, state.currentStreak)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Export status (CSV/PDF export) ─────────────

    /**
     * Exporting an empty date range must surface an error status without touching
     * MediaStore (the empty-range guard returns before any I/O), and
     * clearExportStatus() must reset it. entryRepo is empty in setUp, so any range
     * yields no entries.
     */
    @Test fun `exportCsv with empty range sets error then clearExportStatus resets`() = runTest(dispatcher) {
        val vm = makeVm()
        vm.exportStatus.test {
            assertEquals("initial export status is null", null, awaitItem())
            vm.exportCsv("2024-01-01", "2024-01-01") // no entries → ExportStatus.Err
            assertTrue("empty-range export sets an error status", awaitItem() is ExportStatus.Err)
            vm.clearExportStatus()
            assertEquals("clearExportStatus resets to null", null, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A device without a print dialog must not leave the PDF export without an answer.
     * This string stub returns the arguments instead of the resource ID, so the test
     * sees that the cause reaches the message.
     */
    @Test fun `printFailed reports the cause as an export error`() {
        val vm = StatsViewModel(
            entryRepo = entryRepo,
            drinkRepo = drinkRepo,
            prefs = prefs,
            appContext = android.app.Application(),
            getString = StringProvider { _, args -> args.joinToString() },
        )
        vm.printFailed(IllegalStateException("no print service"))
        val status = vm.exportStatus.value
        assertTrue("a failed print sets an error status", status is ExportStatus.Err)
        assertTrue("the message names the cause", status?.message.orEmpty().contains("no print service"))
    }
}
