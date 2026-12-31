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
// TodayViewModelTest.kt – Unit tests for TodayViewModel
// =============================================================================
//
// SETUP:
//   viewModelScope uses Dispatchers.Main.immediate. On the JVM there is no
//   Main dispatcher by default, so we install a TestDispatcher in @Before and
//   reset it in @After. UnconfinedTestDispatcher runs coroutines eagerly
//   (inline, without yielding), which means launched coroutines complete
//   before the next line of test code. This simplifies assertions: no need for
//   explicit advanceUntilIdle() after most operations.
//
// TURBINE:
//   StateFlow.test { } collects the flow in a background coroutine for the
//   duration of the block. awaitItem() suspends until the next emission.
//   cancelAndIgnoreRemainingEvents() tears down the collector cleanly.
// =============================================================================

import app.cash.turbine.test
import de.godisch.potillus.domain.AlcoholCalculator
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.Trend
import de.godisch.potillus.domain.model.AppSettings
import de.godisch.potillus.domain.model.ConsumptionEntry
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    // Test helpers – recreated per test for isolation.
    private lateinit var entryRepo: FakeEntryRepository
    private lateinit var drinkRepo: FakeDrinkRepository
    private lateinit var prefs: FakeAppPreferences

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        entryRepo = FakeEntryRepository()
        drinkRepo = FakeDrinkRepository()
        prefs = FakeAppPreferences(AppSettings(dayChangeHour = 4, dayChangeMinute = 0))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    // ── uiState ───────────────────────────────────────────────────────────────

    @Test fun `uiState initial emission has no entries and zero grams`() = runTest(dispatcher) {
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
        vm.uiState.test {
            val state = awaitItem()
            assertTrue("Expected empty entries on first emission", state.entries.isEmpty())
            assertEquals(0.0, state.totalGrams, 0.001)
            assertNull("BAC should be null when weight is not set", state.bacPermille)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `uiState totalGrams reflects added entries`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val now = System.currentTimeMillis()
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

        vm.uiState.test {
            awaitItem() // initial empty state
            vm.addEntry(beer, 500, now, "")
            val state = awaitItem()
            // 500 ml × 5 % × 0.789 g/ml ≈ 19.73 g
            assertTrue("totalGrams should be > 0 after adding entry", state.totalGrams > 0.0)
            assertEquals(1, state.entries.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `uiState BAC is non-null when weight is set and entry exists`() = runTest(dispatcher) {
        prefs = FakeAppPreferences(AppSettings(weightKg = 75.0, dayChangeHour = 4))
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val now = System.currentTimeMillis()
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

        vm.uiState.test {
            awaitItem()
            vm.addEntry(beer, 500, now, "")
            val state = awaitItem()
            assertTrue(
                "BAC should be non-null when weight is set and entry exists",
                state.bacPermille != null,
            )
            assertTrue("BAC should be positive", state.bacPermille!! > 0.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `uiState BAC survives the day boundary`() = runTest(dispatcher) {
        // Fed from the entries of the CURRENT logical day only, the estimate
        // would vanish at the day-change time while the person is still very much
        // over zero. Here today is dry and the drink sits on yesterday's logical
        // day two hours ago; the screen's own figures must stay at zero and the
        // estimate must not.
        prefs = FakeAppPreferences(AppSettings(weightKg = 75.0, dayChangeHour = 4))
        // THE CLOCK IS PINNED, and it has to be. "Two hours ago" and "yesterday"
        // are not independent facts: the logical day is DERIVED from the reading,
        // so the situation only arises in the small hours. So now is 05:00 local
        // and the drink sits at 03:00 — two hours back for the estimate, and
        // before the 04:00 boundary, so it belongs to the day before.
        val zone = java.time.ZoneId.systemDefault()
        val justAfterTheBoundary =
            java.time.LocalDate.of(2026, 6, 10).atTime(5, 0).atZone(zone).toInstant()
        DayResolver.clockOverride = java.time.Clock.fixed(justAfterTheBoundary, zone)
        try {
            val loggedAt = justAfterTheBoundary.toEpochMilli() -
                2 * AlcoholCalculator.MILLIS_PER_HOUR.toLong()
            entryRepo.add(
                ConsumptionEntry(
                    drinkId = 1,
                    drinkName = "Lager",
                    volumeMl = 500,
                    alcoholPercent = 5.0,
                    gramsAlcohol = 19.7,
                    timestampMillis = loggedAt,
                    logicalDate = "",
                    utcOffsetSeconds = DayResolver.utcOffsetSeconds(loggedAt),
                ),
                AppSettings(dayChangeHour = 4),
            )
            val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

            vm.uiState.test {
                val state = awaitItem()
                assertTrue("yesterday's drink must not appear in today's list", state.entries.isEmpty())
                assertEquals("today's total must stay at zero", 0.0, state.totalGrams, 0.0)
                val bac = state.bacPermille
                assertTrue(
                    "the estimate must not vanish at the day boundary",
                    bac != null && bac > 0.0,
                )
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    // ── addEntry ──────────────────────────────────────────────────────────────

    @Test fun `addEntry with valid data persists entry in repository`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val now = System.currentTimeMillis()
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

        vm.addEntry(beer, 500, now, "after work")

        assertEquals(1, entryRepo.allEntries.size)
        assertEquals("after work", entryRepo.allEntries.first().note)
        assertEquals(beer.id, entryRepo.allEntries.first().drinkId)
    }

    /**
     * THE READING IS PASSED THROUGH, NOT PLACED. The sheet composes an instant
     * from its own date and time fields and the view model stores it as given;
     * the day follows from it.
     */
    @Test fun `addEntry stores the instant the sheet composed`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
        val today = DayResolver.today(4, 0)
        // 02:00 on today's CALENDAR date, which counts toward YESTERDAY. That is
        // what the sheet would have said before the user saved.
        val typed = java.time.LocalDate.parse(today).atTime(2, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

        vm.addEntry(beer, 500, typed, "")

        val stored = entryRepo.allEntries.single()
        assertEquals("the instant is stored untouched", typed, stored.timestampMillis)
        assertEquals(
            "and the day follows from it",
            DayResolver.resolve(typed, stored.utcOffsetSeconds, 4, 0),
            stored.logicalDate,
        )
        assertEquals(
            "which for a 02:00 reading is the day before today",
            java.time.LocalDate.parse(today).minusDays(1).toString(),
            stored.logicalDate,
        )
    }

    /**
     * An edit that crosses the boundary MOVES the entry, and that is the point.
     * 05:00 corrected to 02:00 counts toward the day before; the sheet names that
     * day before the save.
     */
    @Test fun `updateEntry lets an edited time move the entry`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
        val today = DayResolver.today(4, 0)
        val fiveAm = java.time.LocalDate.parse(today).atTime(5, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.addEntry(beer, 500, fiveAm, "")
        val stored = entryRepo.allEntries.single()
        assertEquals(today, stored.logicalDate)

        val twoAm = java.time.LocalDate.parse(today).atTime(2, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.updateEntry(stored.copy(timestampMillis = twoAm))

        val edited = entryRepo.allEntries.single()
        assertEquals(twoAm, edited.timestampMillis)
        assertEquals(
            java.time.LocalDate.parse(today).minusDays(1).toString(),
            edited.logicalDate,
        )
        assertEquals(2, DayResolver.localDateTime(edited.timestampMillis, edited.utcOffsetSeconds).hour)
    }

    @Test fun `addEntry with volumeMl=0 is rejected by guard`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

        vm.addEntry(beer, 0, System.currentTimeMillis(), "")

        assertTrue("Guard should reject volumeMl=0", entryRepo.allEntries.isEmpty())
    }

    @Test fun `addEntry with timestampMillis=0 is rejected by guard`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

        vm.addEntry(beer, 500, 0L, "")

        assertTrue("Guard should reject timestampMillis=0", entryRepo.allEntries.isEmpty())
    }

    // ── deleteEntry ───────────────────────────────────────────────────────────

    @Test fun `deleteEntry removes entry from repository`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val now = System.currentTimeMillis()
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)

        vm.addEntry(beer, 500, now, "")
        assertEquals(1, entryRepo.allEntries.size)

        val entry = entryRepo.allEntries.first()
        vm.deleteEntry(entry)
        assertTrue("Entry should be removed after deleteEntry", entryRepo.allEntries.isEmpty())
    }

    // ── Failed writes ─────────────────────────────────────────────────────────

    /**
     * A write the database refuses reaches the screen as [TodayViewModel.writeFailures]
     * instead of escaping `viewModelScope`, which would end the process.
     */
    @Test fun `a failed write is reported, not thrown`() = runTest(dispatcher) {
        val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
        val now = System.currentTimeMillis()
        val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
        vm.addEntry(beer, 500, now, "")
        val stored = entryRepo.allEntries.single()
        entryRepo.failWritesWith = IllegalStateException("database or disk is full")

        vm.writeFailures.test {
            vm.addEntry(beer, 500, now, "")
            assertEquals("database or disk is full", awaitItem())
            vm.updateEntry(stored.copy(note = "x"))
            assertEquals("database or disk is full", awaitItem())
            vm.deleteEntry(stored)
            assertEquals("database or disk is full", awaitItem())
        }
        assertEquals("nothing was written", listOf(stored), entryRepo.allEntries)
    }

    // ── Statistics start date inside the running month ────────────────────────

    /**
     * The Today card's monthly average honours a statistics start date that lies
     * INSIDE the running month.
     *
     * Scenario: the floor is set to two days ago; an old entry from five days ago
     * (same month, before the floor) still exists. Before the fix the card's
     * month anchor stayed at the 1st of the month, so the pre-floor entry's grams
     * entered the sum AND the pre-floor days entered the divisor — contradicting
     * the setting's contract ("Entries before this date are ignored in all
     * statistics", R.string.stats_from_desc) and disagreeing with the Statistics
     * screen's MONTH view, which clips correctly. After the fix the month figures
     * cover exactly [floor … today]: 10 g over the 2 completed days = 5 g/day.
     *
     * The wall clock is pinned mid-June (12:00 UTC, the same safety margin the
     * PdfReportDataTest streak tests use) so today resolves to June 20th or 21st
     * depending on the runner's zone — either way all derived dates (today−5 …
     * today) stay inside one calendar month, keeping the expectation exact
     * without depending on the zone.
     */
    @Test fun `monthly average honours a mid-month statistics start date`() = runTest(dispatcher) {
        DayResolver.clockOverride = java.time.Clock.fixed(
            java.time.Instant.parse("2026-06-20T12:00:00Z"),
            java.time.ZoneOffset.UTC,
        )
        try {
            val today = DayResolver.today(4, 0)
            val todayDate = java.time.LocalDate.parse(today)
            val floor = todayDate.minusDays(2).toString()
            val preFloorDay = todayDate.minusDays(5).toString()
            val inRangeDay = todayDate.minusDays(1).toString()
            prefs = FakeAppPreferences(
                AppSettings(dayChangeHour = 4, dayChangeMinute = 0, statsFromDate = floor),
            )
            // Pre-floor grams that must NOT enter the monthly average …
            entryRepo.add(monthEntry(id = 1, date = preFloorDay, grams = 60.0), AppSettings())
            // … and the in-range grams that alone define it.
            entryRepo.add(monthEntry(id = 2, date = inRangeDay, grams = 10.0), AppSettings())

            val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
            vm.uiState.test {
                // Skip the seed and any intermediate emission until the computed
                // state (non-zero average) arrives.
                var state = awaitItem()
                while (state.monthlyAvgPerDay == 0.0) state = awaitItem()
                // effectivePeriodDays(from = floor, today, todayIsDrinkDay=false)
                // = the 2 completed days [floor, today-1]; 10 g / 2 d = 5 g/day.
                assertEquals(5.0, state.monthlyAvgPerDay, 0.001)
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    /** The trend arrow at noon on 1 June, on whatever machine the suite runs. */
    private suspend fun firstOfJuneTrend(): Trend {
        val zone = java.time.ZoneId.systemDefault()
        DayResolver.clockOverride = java.time.Clock.fixed(
            java.time.LocalDate.of(2026, 6, 1).atTime(12, 0).atZone(zone).toInstant(),
            zone,
        )
        try {
            prefs = FakeAppPreferences(
                AppSettings(dayChangeHour = 4, dayChangeMinute = 0, statsFromDate = "2026-05-01"),
            )
            var state = TodayUiState()
            TodayViewModel(entryRepo, drinkRepo, prefs).uiState.test {
                // The seed state carries an empty label, the computed one never does.
                while (state.currentMonthLabel.isEmpty()) state = awaitItem()
                cancelAndIgnoreRemainingEvents()
            }
            return state.monthTrend
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    /**
     * On the first of the month no day counts until a drink is logged, so there is no
     * average to compare and no arrow. The drink makes the running day count.
     */
    @Test fun `the month trend starts with the first day that counts`() = runTest(dispatcher) {
        entryRepo.add(monthEntry(id = 1, date = "2026-05-10", grams = 31.0), AppSettings())
        assertEquals(Trend.FLAT, firstOfJuneTrend())

        entryRepo.add(monthEntry(id = 2, date = "2026-06-01", grams = 20.0), AppSettings())
        assertEquals(Trend.UP, firstOfJuneTrend())
    }

    // ── Month label while following the system ───────────────────────────────

    /** The month label the screen gets in January with the process default [system] and no language chosen. */
    private suspend fun januaryLabel(system: String): String {
        val originalLocale = java.util.Locale.getDefault()
        DayResolver.clockOverride = java.time.Clock.fixed(
            java.time.Instant.parse("2026-01-20T12:00:00Z"),
            java.time.ZoneOffset.UTC,
        )
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag(system))
        try {
            val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
            var label = ""
            vm.uiState.test {
                // The seed state carries an empty label.
                while (label.isEmpty()) label = awaitItem().currentMonthLabel
                cancelAndIgnoreRemainingEvents()
            }
            return label
        } finally {
            java.util.Locale.setDefault(originalLocale)
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    /**
     * "(System)" takes the phone's locale as it is. Austrian German shows that the
     * region counts: January is "Jänner" there and "Januar" in plain German.
     */
    @Test fun `the month label follows the phone's region`() = runTest(dispatcher) {
        assertEquals("Jänner", januaryLabel("de-AT"))
    }

    /** The app has no Hungarian translation, so its texts are English and the month has to be. */
    @Test fun `the month label is English on a phone set to an untranslated language`() = runTest(dispatcher) {
        assertEquals("January", januaryLabel("hu-HU"))
    }

    // ── Current abstinence on the Today card ─────────────────────────────────

    /**
     * The card's abstinence figure counts the COMPLETED dry days since the last
     * drink, and an alcohol-free entry is not a drink.
     *
     * Scenario: alcohol four days ago, an alcohol-free drink the day before
     * yesterday, nothing today. The completed days between the last DRINK day and
     * today are three; the 0.0 g day is one of them and must not reset the count.
     * The clock is pinned mid-June (see the mid-month test above for the reason)
     * so every derived date stays inside one calendar month.
     */
    @Test fun `an alcohol-free day does not interrupt the current abstinence`() = runTest(dispatcher) {
        DayResolver.clockOverride = java.time.Clock.fixed(
            java.time.Instant.parse("2026-06-20T12:00:00Z"),
            java.time.ZoneOffset.UTC,
        )
        try {
            val today = java.time.LocalDate.parse(DayResolver.today(4, 0))
            entryRepo.add(monthEntry(id = 1, date = today.minusDays(4).toString(), grams = 20.0), AppSettings())
            entryRepo.add(monthEntry(id = 2, date = today.minusDays(2).toString(), grams = 0.0), AppSettings())

            val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
            vm.uiState.test {
                var state = awaitItem()
                while (state.currentAbstinence == 0) state = awaitItem()
                assertEquals(3, state.currentAbstinence)
                // The same 0.0 g day is not a drink day for the 7-day bar either.
                assertEquals(1, state.drinkDaysThisWeek)
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    /**
     * Alcohol today puts the figure at zero, whatever ran before it: the card
     * falls back to the gram total, and the switch on the screen is that single
     * value (see TodayScreen's summary card).
     */
    @Test fun `alcohol today ends the current abstinence`() = runTest(dispatcher) {
        DayResolver.clockOverride = java.time.Clock.fixed(
            java.time.Instant.parse("2026-06-20T12:00:00Z"),
            java.time.ZoneOffset.UTC,
        )
        try {
            val today = java.time.LocalDate.parse(DayResolver.today(4, 0))
            entryRepo.add(monthEntry(id = 1, date = today.minusDays(6).toString(), grams = 20.0), AppSettings())
            entryRepo.add(monthEntry(id = 2, date = today.toString(), grams = 12.0), AppSettings())

            val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
            vm.uiState.test {
                var state = awaitItem()
                while (state.totalGrams == 0.0) state = awaitItem()
                assertEquals(0, state.currentAbstinence)
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    private fun monthEntry(id: Long, date: String, grams: Double) = ConsumptionEntry(
        id = id,
        drinkId = 1L,
        drinkName = "TestDrink",
        volumeMl = 500,
        alcoholPercent = 5.0,
        gramsAlcohol = grams,
        // NOON, not midnight, and read at +00:00. The repository derives the day
        // from the reading, and midnight is before the 04:00 boundary — every
        // seeded entry would land on the day before the one the case names.
        timestampMillis = java.time.LocalDate.parse(date)
            .atTime(12, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli(),
        logicalDate = date,
        utcOffsetSeconds = 0,
    )

    // ── Logical-day rollover while subscribed ─────────────────────────────────

    /**
     * A mutable fixed clock: [DayResolver.clockOverride] accepts any
     * [java.time.Clock]; this one lets the test move the wall clock forward
     * WITHOUT re-pinning (re-assigning clockOverride would not help anyway —
     * the ViewModel pipeline captured the resolver, not the clock instance).
     */
    private class MutableClock(var now: java.time.Instant) : java.time.Clock() {
        override fun getZone(): java.time.ZoneId = java.time.ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId): java.time.Clock = this
        override fun instant(): java.time.Instant = now
    }

    /**
     * With the Today screen continuously subscribed across the configured
     * day-change time (04:00), the pipeline must re-anchor to the NEW logical
     * day on the next ticker beat. Computing "today" once per settings
     * emission would store entries logged after the boundary under the new
     * date and leave them invisible.
     *
     * Virtual time (runTest) drives the once-per-minute ticker: advancing the
     * scheduler by one minute fires the tick that re-derives the day.
     */
    @Test fun `uiState rolls over to the new logical day while subscribed`() = runTest(dispatcher) {
        val clock = MutableClock(java.time.Instant.parse("2026-06-10T20:00:00Z"))
        DayResolver.clockOverride = clock
        try {
            // Logical "today" at 20:00 UTC with an 04:00 day-change is 2026-06-10.
            val beer = DrinkDefinition(id = 1, name = "Lager", volumeMl = 500, alcoholPercent = 5.0)
            val vm = TodayViewModel(entryRepo, drinkRepo, prefs)
            vm.uiState.test {
                awaitItem() // initial empty state for 2026-06-10

                // One beer late in the evening → visible on the 10th.
                vm.addEntry(beer, 500, clock.now.toEpochMilli(), "")
                assertEquals(1, awaitItem().entries.size)

                // The night moves past the 04:00 boundary: 05:00 UTC on the 11th.
                // Nothing may emit yet — the pipeline notices on the next tick.
                clock.now = java.time.Instant.parse("2026-06-11T05:00:00Z")
                testScheduler.advanceTimeBy(61_000)
                testScheduler.runCurrent()

                // The pipeline re-anchored: the new logical day has no entries.
                val rolled = expectMostRecentItem()
                assertTrue(
                    "Yesterday's entry must not be shown after the rollover",
                    rolled.entries.isEmpty(),
                )

                // A drink logged AFTER the boundary lands on 2026-06-11 and must
                // be visible.
                vm.addEntry(beer, 500, clock.now.toEpochMilli(), "")
                assertEquals(1, expectMostRecentItem().entries.size)

                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }
}
