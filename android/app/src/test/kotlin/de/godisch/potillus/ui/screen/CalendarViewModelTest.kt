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
// CalendarViewModelTest.kt – Unit tests for CalendarViewModel
// =============================================================================
//
// SCOPE:
//   These tests exercise the *navigation and selection* layer of CalendarViewModel
//   (month/year navigation, day selection, entry add/update/delete) without
//   touching the Android framework. The reactive DB queries are covered by
//   FakeEntryRepository, which re-emits whenever the in-memory store changes.
//
// SETUP: same dispatcher pattern as TodayViewModelTest.
//   UnconfinedTestDispatcher runs coroutines eagerly, so launched coroutines in
//   addEntry/deleteEntry complete before the next assertion line.
//
// TURBINE:
//   StateFlow.test { } collects emissions in a background coroutine. awaitItem()
//   suspends until the next emission arrives. cancelAndIgnoreRemainingEvents()
//   tears down the collector without failing for unconsumed items.
// =============================================================================

import app.cash.turbine.test
import de.godisch.potillus.domain.DayResolver
import de.godisch.potillus.domain.model.AppSettings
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
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModelTest {

    private companion object {
        /**
         * A day-change minute other than the default 0. A test that must look at a
         * loaded state rather than at the `stateIn` seed stores it and waits for it.
         */
        const val STORED_MINUTE = 30
    }

    private val dispatcher = UnconfinedTestDispatcher()

    private lateinit var entryRepo: FakeEntryRepository
    private lateinit var drinkRepo: FakeDrinkRepository
    private lateinit var prefs: FakeAppPreferences

    /** Creates a new ViewModel wired to the current fake dependencies. */
    private fun makeVm() = CalendarViewModel(entryRepo, drinkRepo, prefs)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        entryRepo = FakeEntryRepository()
        drinkRepo = FakeDrinkRepository()
        prefs = FakeAppPreferences(AppSettings(dayChangeHour = 4, dayChangeMinute = 0))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    // ── Initial state ─────────────────────────────────────────────────────────

    /**
     * The ViewModel starts in MONTH view with no day selected, as iOS does.
     *
     * The seed of `uiState` has no selection either, so the assertion proves
     * something only on a LOADED state. The day-change minute tells the two apart:
     * the seed carries the default, the first real emission the stored value.
     */
    @Test fun `the calendar opens with no day selected`() = runTest {
        prefs = FakeAppPreferences(
            AppSettings(dayChangeHour = 4, dayChangeMinute = STORED_MINUTE),
        )
        val vm = makeVm()
        vm.uiState.test {
            var state = awaitItem()
            while (state.dayChangeMinute != STORED_MINUTE) state = awaitItem()
            assertEquals(CalendarViewMode.MONTH, state.viewMode)
            assertNull(state.selectedDate)
            assertTrue(state.selectedEntries.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── View mode ─────────────────────────────────────────────────────────────

    /**
     * Calling toggleViewMode() flips the state between MONTH and YEAR.
     *
     * Verifies that the `_viewMode` StateFlow is exposed through `uiState`
     * and that the combine pipeline re-emits on every change.
     */
    @Test fun `toggleViewMode switches between MONTH and YEAR`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            assertEquals(CalendarViewMode.MONTH, awaitItem().viewMode)

            vm.toggleViewMode() // MONTH -> YEAR
            // The first real emission can still follow the seed here, so drain
            // until the view mode actually flips.
            var s = awaitItem()
            while (s.viewMode != CalendarViewMode.YEAR) s = awaitItem()
            assertEquals(CalendarViewMode.YEAR, s.viewMode)

            vm.toggleViewMode() // YEAR -> MONTH
            s = awaitItem()
            while (s.viewMode != CalendarViewMode.MONTH) s = awaitItem()
            assertEquals(CalendarViewMode.MONTH, s.viewMode)

            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Statistics start floor ────────────────────────────────────────────────

    /**
     * A configured statistics start date reaches the state as a parsed date.
     *
     * The year heat-map draws nothing before this day, so the value has to
     * survive the combine block rather than staying in the settings snapshot.
     */
    @Test fun `configured statistics start reaches the state as a date`() = runTest {
        prefs = FakeAppPreferences(
            AppSettings(dayChangeHour = 4, dayChangeMinute = 0, statsFromDate = "2026-03-01"),
        )
        val vm = makeVm()
        vm.uiState.test {
            var s = awaitItem()
            while (s.statsFrom == null) s = awaitItem()
            assertEquals(DayResolver.parseDate("2026-03-01"), s.statsFrom)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * The empty-string sentinel means "no floor configured" and stays null, so
     * the heat-map draws every day up to today.
     */
    @Test fun `empty statistics start leaves the floor unset`() = runTest {
        prefs = FakeAppPreferences(
            AppSettings(dayChangeHour = 4, dayChangeMinute = STORED_MINUTE, statsFromDate = ""),
        )
        val vm = makeVm()
        vm.uiState.test {
            var s = awaitItem()
            while (s.dayChangeMinute != STORED_MINUTE) s = awaitItem()
            assertNull(s.statsFrom)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A stored floor that is not a canonical date is treated as no floor.
     *
     * DayResolver.parseDate throws on such input, and the combine block runs on
     * every settings emission and every ticker tick: an exception there would
     * take the Calendar screen down for as long as the value stays stored.
     */
    @Test fun `unparseable statistics start is treated as no floor`() = runTest {
        prefs = FakeAppPreferences(
            AppSettings(dayChangeHour = 4, dayChangeMinute = STORED_MINUTE, statsFromDate = "2026-02-30"),
        )
        val vm = makeVm()
        vm.uiState.test {
            var s = awaitItem()
            while (s.dayChangeMinute != STORED_MINUTE) s = awaitItem()
            assertNull(s.statsFrom)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Month navigation ──────────────────────────────────────────────────────

    /**
     * prevPeriod() in MONTH mode moves the displayed month back by one.
     *
     * Verifies that the navigation state is reflected in the emitted uiState
     * and that the ViewModel uses `YearMonth` arithmetic correctly.
     */
    @Test fun `prevPeriod moves month back by one`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            val initial = awaitItem().currentMonth

            vm.prevPeriod()
            val after = awaitItem().currentMonth

            assertEquals(initial.minusMonths(1), after)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * nextPeriod() in MONTH mode advances the displayed month by one.
     */
    @Test fun `nextPeriod moves month forward by one`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            val initial = awaitItem().currentMonth

            vm.nextPeriod()
            val after = awaitItem().currentMonth

            assertEquals(initial.plusMonths(1), after)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * At one in the morning of 1 January the running day is still 31 December, so the
     * calendar opens on December, in both views, and pages from there.
     */
    @Test fun `the calendar opens on the month of the logical today`() = runTest {
        val zone = ZoneId.systemDefault()
        DayResolver.clockOverride = Clock.fixed(LocalDateTime.parse("2027-01-01T01:00").atZone(zone).toInstant(), zone)
        try {
            prefs = FakeAppPreferences(AppSettings(dayChangeHour = 4, dayChangeMinute = STORED_MINUTE))
            val vm = makeVm()
            vm.uiState.test {
                var state = awaitItem()
                while (state.dayChangeMinute != STORED_MINUTE) state = awaitItem()
                assertEquals(LocalDate.of(2026, 12, 31), state.today)
                assertEquals(YearMonth.of(2026, 12), state.currentMonth)
                assertEquals(2026, state.currentYear)

                vm.prevPeriod()
                while (state.currentMonth == YearMonth.of(2026, 12)) state = awaitItem()
                assertEquals(YearMonth.of(2026, 11), state.currentMonth)

                vm.resetToCurrentMonth()
                while (state.currentMonth == YearMonth.of(2026, 11)) state = awaitItem()
                assertEquals(YearMonth.of(2026, 12), state.currentMonth)
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            DayResolver.clockOverride = null // never leak the pin to other tests
        }
    }

    /**
     * In YEAR mode, nextPeriod() advances by 12 months (= 1 year).
     * The ViewModel advances `_month` by 12 months rather than maintaining a
     * separate `_year` StateFlow to avoid a momentary inconsistency between the two.
     */
    @Test fun `nextPeriod in YEAR mode advances by one year`() = runTest {
        val vm = makeVm()
        vm.toggleViewMode() // MONTH -> YEAR (applied before collection)
        vm.uiState.test {
            // uiState is a conflated StateFlow; currentYear is identical in every
            // pre-navigation emission (it defaults to the real current year), so
            // capture it from the first item regardless of how the mode change is
            // collapsed.
            val yearBefore = awaitItem().currentYear

            vm.nextPeriod()
            // Await until the year actually advances, tolerating any extra
            // conflated emission from the mode change settling.
            var yearAfter = awaitItem().currentYear
            while (yearAfter == yearBefore) yearAfter = awaitItem().currentYear

            assertEquals(yearBefore + 1, yearAfter)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Adding to a day ───────────────────────────────────────────────────────

    /**
     * The "+" is offered up to and including today, and never without a selection.
     * It decides on the LOGICAL today, the one the grid rings.
     */
    @Test fun `an entry can be added to today and to the past, not to a day still to come`() {
        val state = CalendarUiState(today = LocalDate.of(2026, 1, 15))
        assertFalse(state.canAddEntry)
        assertTrue(state.copy(selectedDate = "2025-12-31").canAddEntry)
        assertTrue(state.copy(selectedDate = "2026-01-15").canAddEntry)
        assertFalse(state.copy(selectedDate = "2026-01-16").canAddEntry)
    }

    // ── Date selection ────────────────────────────────────────────────────────

    /**
     * selectDate() updates the selectedDate in uiState.
     *
     * This is important for AddEditEntryDialog: the dialog uses the selected date
     * as the logicalDate for new entries. If selectDate() were broken, entries would
     * be assigned to today instead of the chosen calendar day.
     */
    @Test fun `selectDate updates selectedDate in uiState`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            awaitItem() // initial (selectedDate = null)

            vm.selectDate("2026-03-15")
            assertEquals("2026-03-15", awaitItem().selectedDate)

            vm.selectDate(null)
            assertNull(awaitItem().selectedDate)

            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * Paging away from a month drops the selection, as toggling the view mode
     * and jumping to a month do (and as on iOS): a selected day the grid no
     * longer shows would leave the entries list pointing at nothing.
     */
    @Test fun `paging to another month clears the selection`() = runTest {
        val vm = makeVm()
        vm.uiState.test {
            awaitItem()
            vm.selectDate("2026-03-15")
            assertEquals("2026-03-15", awaitItem().selectedDate)

            vm.nextPeriod()
            // The month and the cleared selection can arrive as two frames.
            var afterNext = awaitItem()
            while (afterNext.selectedDate != null) afterNext = awaitItem()

            vm.selectDate("2026-04-15")
            assertEquals("2026-04-15", awaitItem().selectedDate)

            vm.prevPeriod()
            var afterPrev = awaitItem()
            while (afterPrev.selectedDate != null) afterPrev = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    // ── Entry mutations ───────────────────────────────────────────────────────

    /**
     * addEntry() with a valid drink and a pre-selected date persists the entry to
     * the repository and the new entry appears in selectedEntries.
     *
     * TEACHING NOTE:
     *   The calendar-specific contract lives in the SHEET — its date field
     *   follows the tapped day — and the view model stores the reading it is
     *   given. What this test states is therefore the outcome, not the mechanism:
     *   a drink booked onto 10 January sits on 10 January.
     */
    @Test fun `addEntry stores the entry on the day the sheet composed`() = runTest {
        val drink = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0)
        drinkRepo = FakeDrinkRepository(listOf(drink))
        val vm = makeVm()

        vm.selectDate("2026-01-10")
        vm.uiState.test {
            awaitItem() // initial state with selected date

            // What the sheet composes for the tapped day at its default hour.
            val evening = java.time.LocalDate.parse("2026-01-10").atTime(20, 0)
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            vm.addEntry(drink, 500, evening, note = "")

            val state = awaitItem()
            assertEquals(1, state.selectedEntries.size)
            assertEquals("2026-01-10", state.selectedEntries.first().logicalDate)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A night-hour reading on the FOLLOWING calendar day still counts toward the
     * tapped one — which is what the sheet's date field arranges when the user
     * turns the time wheel back past the boundary.
     */
    @Test fun `addEntry keeps a night-hour reading on the tapped day`() = runTest {
        val drink = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0)
        drinkRepo = FakeDrinkRepository(listOf(drink))
        val vm = makeVm()
        vm.selectDate("2026-01-10")

        val oneAmNextDay = java.time.LocalDate.parse("2026-01-11").atTime(1, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.addEntry(drink, 500, oneAmNextDay, note = "")

        val stored = entryRepo.allEntries.single()
        assertEquals(oneAmNextDay, stored.timestampMillis)
        assertEquals("2026-01-10", stored.logicalDate)
    }

    /**
     * An edit that crosses the boundary MOVES the entry out of the cell it was
     * opened from, and the sheet names the day it is going to.
     */
    @Test fun `updateEntry lets an edited time move the entry`() = runTest {
        val drink = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0)
        drinkRepo = FakeDrinkRepository(listOf(drink))
        val vm = makeVm()
        vm.selectDate("2026-01-10")
        val evening = java.time.LocalDate.parse("2026-01-10").atTime(20, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.addEntry(drink, 500, evening, note = "")
        val stored = entryRepo.allEntries.single()
        assertEquals("2026-01-10", stored.logicalDate)

        val twoAm = java.time.LocalDate.parse("2026-01-10").atTime(2, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.updateEntry(stored.copy(timestampMillis = twoAm))

        val edited = entryRepo.allEntries.single()
        assertEquals(twoAm, edited.timestampMillis)
        assertEquals("the reading is before the boundary, so it counts toward the 9th", "2026-01-09", edited.logicalDate)
    }

    /**
     * addEntry() with invalid volumeMl (≤ 0) is silently rejected and does NOT
     * add an entry to the repository. This mirrors the guard in TodayViewModel.
     */
    @Test fun `addEntry with invalid volumeMl is rejected`() = runTest {
        val drink = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0)
        drinkRepo = FakeDrinkRepository(listOf(drink))
        val vm = makeVm()

        vm.selectDate("2026-01-10")
        vm.addEntry(drink, volumeMl = 0, timestampMillis = System.currentTimeMillis(), note = "")

        assertTrue("Entry with volumeMl=0 must be rejected", entryRepo.allEntries.isEmpty())
    }

    /**
     * deleteEntry() removes the entry from the repository and it no longer
     * appears in selectedEntries.
     */
    @Test fun `deleteEntry removes entry from repository`() = runTest {
        val drink = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0)
        drinkRepo = FakeDrinkRepository(listOf(drink))
        val vm = makeVm()

        vm.selectDate("2026-01-10")
        // The instant the sheet composes for the tapped day. `now` would land on
        // today: the view model stores the reading it is handed and does not
        // override the day with the selection.
        val evening = java.time.LocalDate.parse("2026-01-10").atTime(20, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.addEntry(drink, 500, evening, note = "")

        vm.uiState.test {
            val stateWithEntry = awaitItem()
            assertEquals(1, stateWithEntry.selectedEntries.size)

            val entry = stateWithEntry.selectedEntries.first()
            vm.deleteEntry(entry)

            val stateEmpty = awaitItem()
            assertTrue(stateEmpty.selectedEntries.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A write the database refuses reaches the screen as
     * [CalendarViewModel.writeFailures] instead of escaping `viewModelScope`,
     * which would end the process.
     */
    @Test fun `a failed write is reported, not thrown`() = runTest {
        val drink = DrinkDefinition(id = 1, name = "Pils", volumeMl = 500, alcoholPercent = 5.0)
        drinkRepo = FakeDrinkRepository(listOf(drink))
        val vm = makeVm()
        val evening = java.time.LocalDate.parse("2026-01-10").atTime(20, 0)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        vm.addEntry(drink, 500, evening, note = "")
        val stored = entryRepo.allEntries.single()
        entryRepo.failWritesWith = IllegalStateException("database or disk is full")

        vm.writeFailures.test {
            vm.addEntry(drink, 500, evening, note = "")
            assertEquals("database or disk is full", awaitItem())
            vm.updateEntry(stored.copy(note = "x"))
            assertEquals("database or disk is full", awaitItem())
            vm.deleteEntry(stored)
            assertEquals("database or disk is full", awaitItem())
        }
        assertEquals("nothing was written", listOf(stored), entryRepo.allEntries)
    }
}
